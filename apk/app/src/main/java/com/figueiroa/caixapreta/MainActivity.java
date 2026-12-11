package com.figueiroa.caixapreta;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

/**
 * Tela do kit: Coletar e enviar, Atualizar kit, Copiar status, Terminal e status.
 * O servidor HTTP (porta 2222) mora no ShellService e sobe junto. Na abertura
 * pede as permissões de armazenamento e manda o sinal de vida (Beacon) ao
 * habeas a cada 5 min, para a casa ver a caixa mesmo fora da LAN dela.
 */
public class MainActivity extends Activity {

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int REQ_STORAGE = 10;
    private static final int REQ_ALL_FILES = 11;
    private static final long AUTOUPDATE_MS = 60 * 60 * 1000L;

    private TextView statusView;
    private TextView logView;
    private TextView termView;
    private EditText cmdEdit;
    private Button btnColeta;
    private Button btnUpdate;
    private Button btnCopy;
    private Button btnPerm;
    private Button btnApp;
    private Button btnTudo;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable beaconTask = new Runnable() {
        @Override
        public void run() {
            new Thread(() -> {
                try {
                    sendBeacon();
                } catch (Exception e) {
                    Log.e("caixa", "beacon falhou", e);
                }
            }, "caixa-beacon").start();
        }
    };
    /** Shell remoto pela caixa de entrada: GET CAIXA-CMD.txt a cada 2 s (v1.6). */
    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            new Thread(() -> {
                try {
                    if (CmdPoll.poll(MainActivity.this, MainActivity.this::log)) {
                        sendBeacon();
                    }
                } catch (Exception e) {
                    log("poll: " + e);
                    Log.e("caixa", "poll falhou", e);
                } finally {
                    ui.postDelayed(this, CmdPoll.INTERVAL_MS);
                }
            }).start();
        }
    };
    /** Auto-update do app a cada hora: versionCode do APK no habeas > instalado? */
    private final Runnable autoUpdateTask = new Runnable() {
        @Override
        public void run() {
            new Thread(() -> {
                try {
                    boolean mudou = AppUpdate.check(MainActivity.this, l -> log(l));
                    if (mudou) {
                        sendBeacon();
                    }
                } catch (Exception e) {
                    log("auto-update: " + e);
                    Log.e("caixa", "auto-update falhou", e);
                } finally {
                    ui.postDelayed(this, AUTOUPDATE_MS);
                }
            }).start();
        }
    };
    private final List<String> hist = new ArrayList<>();
    private int histIdx = -1;
    private volatile boolean busy = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        Kit.ensure(this);
        pedirPermissoes();
        startShell();
        checkKit(false);
        SharedPreferences sp = getSharedPreferences("caixa", MODE_PRIVATE);
        if (!sp.getBoolean("aberto_antes", false)) {
            sp.edit().putBoolean("aberto_antes", true).apply();
            Log.i("caixa", "ciclo: primeira abertura, agendado em 6 s");
            ui.postDelayed(() -> ciclo("primeira abertura"), 6000);
        } else if (getIntent() != null && getIntent().getBooleanExtra("tudo", false)) {
            ui.postDelayed(() -> ciclo("intent --ez tudo true"), 1500);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("tudo", false)) {
            ui.postDelayed(() -> ciclo("intent --ez tudo true"), 1500);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        ui.removeCallbacks(beaconTask);
        ui.postDelayed(beaconTask, 2000);
        ui.removeCallbacks(pollTask);
        ui.postDelayed(pollTask, 5000);
        ui.removeCallbacks(autoUpdateTask);
        ui.postDelayed(autoUpdateTask, AUTOUPDATE_MS);
    }

    // As tarefas (beacon 5 min, poll 30 s, auto-update 1 h) seguem rodando com
    // o app em segundo plano: a caixa trabalha mesmo com a tela de permissão na frente.

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        boolean ok = true;
        for (int r : results) {
            ok &= r == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        log("permissoes: " + Beacon.permEstado(this));
        if (ok && Beacon.raizVisivel()) {
            log("permissao ok: raiz /storage/emulated/0 visivel — toque em Coletar e enviar");
        } else if (Build.VERSION.SDK_INT >= 30) {
            log("falta: acesso a todos os arquivos — toque em \"Todos os arquivos\" e ligue");
        } else {
            Toast.makeText(this, "Permissão negada: toque em \"Todos os arquivos\" (ou nas Configurações)",
                    Toast.LENGTH_LONG).show();
            log("falta: permissão de armazenamento negada (Configurações > App > Permissões)");
        }
        refreshStatus();
    }

    // ---------- UI ----------

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, pad, pad, pad);

        statusView = new TextView(this);
        statusView.setTextSize(14);
        statusView.setText("carregando...");
        root.addView(statusView, lp(MATCH, WRAP));
        root.addView(space(10));

        btnColeta = button("Coletar e enviar");
        btnColeta.setOnClickListener(v -> coleta());
        root.addView(btnColeta, lp(MATCH, WRAP));
        root.addView(space(6));

        // Atualizar kit | Copiar status
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        btnUpdate = button("Atualizar kit");
        btnUpdate.setOnClickListener(v -> checkKit(true));
        row.addView(btnUpdate, new LinearLayout.LayoutParams(0, WRAP, 1f));
        btnCopy = button("Copiar status");
        btnCopy.setOnClickListener(v -> {
            String s = Beacon.copy(this);
            log("== status copiado ==");
            log(s);
            Toast.makeText(this, "Status copiado (" + s.length() + " bytes)", Toast.LENGTH_SHORT).show();
        });
        row.addView(btnCopy, new LinearLayout.LayoutParams(WRAP, WRAP));
        root.addView(row, lp(MATCH, WRAP));
        root.addView(space(6));

        // Atualizar app | Rodar tudo agora
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        btnApp = button("Atualizar app");
        btnApp.setOnClickListener(v -> checkApp());
        row2.addView(btnApp, new LinearLayout.LayoutParams(0, WRAP, 1f));
        btnTudo = button("Rodar tudo agora");
        btnTudo.setOnClickListener(v -> ciclo("manual"));
        row2.addView(btnTudo, new LinearLayout.LayoutParams(0, WRAP, 1f));
        root.addView(row2, lp(MATCH, WRAP));
        root.addView(space(6));

        // Todos os arquivos (API 30+): aparece só quando faltar
        btnPerm = button("Todos os arquivos");
        btnPerm.setOnClickListener(v -> pedirPermissoes());
        btnPerm.setVisibility(View.GONE);
        root.addView(btnPerm, lp(MATCH, WRAP));
        root.addView(space(10));

        termView = new TextView(this);
        termView.setTextSize(12);
        termView.setTypeface(Typeface.MONOSPACE);
        termView.setMinLines(5);
        termView.setMaxLines(10);
        termView.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        root.addView(scrollOf(termView), lp(MATCH, WRAP));
        root.addView(space(6));

        LinearLayout termRow = new LinearLayout(this);
        termRow.setOrientation(LinearLayout.HORIZONTAL);
        cmdEdit = new EditText(this);
        cmdEdit.setHint("comando (ex.: id, df -h, getprop ro.product.model)");
        cmdEdit.setSingleLine(true);
        cmdEdit.setOnEditorActionListener((v, actionId, event) -> {
            runCmd();
            return true;
        });
        cmdEdit.setOnKeyListener((v, kc, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN) {
                if (kc == KeyEvent.KEYCODE_DPAD_UP) {
                    histMove(1);
                    return true;
                }
                if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    histMove(-1);
                    return true;
                }
            }
            return false;
        });
        Button bRun = button("Rodar");
        bRun.setOnClickListener(v -> runCmd());
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        termRow.addView(cmdEdit, rowLp);
        termRow.addView(bRun, new LinearLayout.LayoutParams(WRAP, WRAP));
        root.addView(termRow, lp(MATCH, WRAP));
        root.addView(space(10));

        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        root.addView(scrollOf(logView), new LinearLayout.LayoutParams(MATCH, 0, 1f));

        setContentView(root);
    }

    private TextView newMonospace() {
        TextView t = new TextView(this);
        t.setTextSize(12);
        t.setTypeface(Typeface.MONOSPACE);
        return t;
    }

    private Button button(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        return b;
    }

    private ScrollView scrollOf(TextView t) {
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        return sv;
    }

    private View space(int h) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(MATCH, dp(h)));
        return v;
    }

    private int dp(int d) {
        return Math.round(d * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    private void log(final String s) {
        Log.i("caixa", s);
        ui.post(() -> {
            if (logView.length() > 200_000) {
                logView.setText("");
            }
            logView.append(s + "\n");
        });
    }

    private void term(final String s) {
        ui.post(() -> {
            if (termView.length() > 100_000) {
                termView.setText("");
            }
            termView.append(s + "\n");
        });
    }

    // ---------- acesso remoto ----------

    private void startShell() {
        Intent i = new Intent(this, ShellService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(i);
        } else {
            startService(i);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
            } catch (Exception e) {
                // sem permissão, só some a notificação
            }
        }
    }

    // ---------- status ----------

    private void refreshStatus() {
        new Thread(() -> {
            String kit = Kit.version(Kit.dir(this));
            SharedPreferences sp = getSharedPreferences("caixa", MODE_PRIVATE);
            String last = sp.getString("ultima_coleta", "");
            String upUrl = sp.getString("upload_url", "");
            String ip = Shell.ip();
            String iface = ShellService.mainIface();
            String su = Shell.isRoot() ? "sim" : (Shell.suExists() ? "binario, sem root" : "nao");
            StringBuilder sb = new StringBuilder();
            sb.append("shell: http://").append(ip).append(":").append(ShellService.PORT);
            if (!iface.isEmpty()) {
                sb.append(" (").append(iface).append(")");
            }
            sb.append(" | CAIXA-SHELL.txt");
            sb.append("\nsu: ").append(su);
            sb.append(" | IP: ").append(ip);
            sb.append("\n").append(Build.MANUFACTURER).append(" ").append(Build.MODEL);
            sb.append(" | Android ").append(Build.VERSION.RELEASE)
                    .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")");
            sb.append("\nkit: v").append(kit.isEmpty() ? "?" : kit);
            sb.append(" | ultima coleta: ").append(last.isEmpty() ? "-" : last);
            if (!upUrl.isEmpty()) {
                sb.append("\nultimo envio: ").append(upUrl);
            }
            sb.append("\npermissoes: ").append(Beacon.permEstado(this));
            final String s = sb.toString();
            final boolean faltaPerm = Build.VERSION.SDK_INT >= 30 && !Beacon.allFiles(this);
            ui.post(() -> {
                statusView.setText(s);
                btnPerm.setVisibility(faltaPerm ? View.VISIBLE : View.GONE);
            });
        }).start();
    }

    // ---------- permissões ----------

    /**
     * API ≤28: pede READ/WRITE_EXTERNAL_STORAGE em tempo de execução (no
     * Android 6-8 é o que abre o /sdcard; no 9 já vem na instalação).
     * API ≥30: scoped storage — pede MANAGE_EXTERNAL_STORAGE pela tela do
     * sistema (botão "Todos os arquivos"); sem ela a raiz fica vazia.
     */
    private void pedirPermissoes() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) {
                log("permissao: todos os arquivos ok");
                refreshStatus();
                return;
            }
            if (Beacon.raizVisivel()) {
                // targetSdk 25 + legacy storage: a raiz já está visível sem
                // "todos os arquivos"; o botão fica para o caso de precisar.
                log("permissao: raiz visivel sem todos os arquivos (" + Beacon.permEstado(this) + ")");
                refreshStatus();
                return;
            }
            log("permissao: API " + Build.VERSION.SDK_INT + " precisa de \"todos os arquivos\" — toque no botao");
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Exception e2) {
                    log("falta: tela de todos os arquivos (" + e2 + ")");
                }
            }
            return;
        }
        List<String> falta = new ArrayList<>();
        for (String p : new String[]{"android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE"}) {
            try {
                if (checkSelfPermission(p) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    falta.add(p);
                }
            } catch (Exception e) {
                // API <23: concedidas na instalação
            }
        }
        if (falta.isEmpty()) {
            log("permissao: armazenamento ok (" + Beacon.permEstado(this) + ")");
            refreshStatus();
            return;
        }
        log("permissoes: pedindo " + falta);
        try {
            requestPermissions(falta.toArray(new String[0]), REQ_STORAGE);
        } catch (Exception e) {
            log("falta: requestPermissions (" + e + ")");
        }
    }

    /** API ≥30 e ainda sem \"todos os arquivos\"? */
    private boolean precisaTodosArquivos() {
        return Build.VERSION.SDK_INT >= 30 && !Beacon.allFiles(this);
    }

    // ---------- sinal de vida (beacon) ----------

    private void sendBeacon() {
        Log.i("caixa", "beacon: iniciando");
        String name = Beacon.name(this);
        boolean ok = Beacon.send(this, l -> log(l));
        String line = ok
                ? "beacon: ok " + name + " -> " + Upload.HC_BASE + "/api/box/" + name
                : "beacon: falta " + name + " (veja GET /beacon na porta " + ShellService.PORT + ")";
        log(line);
        getSharedPreferences("caixa", MODE_PRIVATE).edit()
                .putString("beacon_quando",
                        new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()))
                .putString("beacon_ok", ok ? "1" : "0")
                .apply();
    }

    // ---------- atualizar kit ----------

    private void checkKit(final boolean manual) {
        setBusy(manual, "Atualizar kit");
        new Thread(() -> {
            try {
                if (manual) {
                    for (String l : Kit.update(this, this::log)) {
                        log(l);
                    }
                } else {
                    String local = Kit.version(Kit.dir(this));
                    String remote = Kit.fetch("VERSION");
                    if (remote != null) {
                        remote = remote.trim();
                    }
                    if (remote != null && !remote.isEmpty() && Kit.isNewer(remote, local)) {
                        log("kit v" + local + " -> v" + remote + " disponivel: toque em Atualizar kit");
                    }
                }
            } finally {
                setBusy(false, "Atualizar kit");
                refreshStatus();
            }
        }).start();
    }

    private void setBusy(final boolean on, final String label) {
        busy = on;
        ui.post(() -> {
            btnColeta.setEnabled(!on);
            btnUpdate.setEnabled(!on);
            btnCopy.setEnabled(!on);
            btnApp.setEnabled(!on);
            btnTudo.setEnabled(!on);
        });
    }

    // ---------- autopiloto: abriu, faz tudo ----------

    /**
     * O ciclo inteiro, sozinho: permissões -> root.sh -> shell :2222 +
     * CAIXA-SHELL.txt -> coleta.sh (com push para o habeas) -> beacon.
     * Roda na primeira abertura e no botão "Rodar tudo agora".
     */
    private void ciclo(final String porqu) {
        Log.i("caixa", "ciclo: entrou (" + porqu + ") busy=" + busy);
        if (busy) {
            log("ciclo (" + porqu + "): ja tem trabalho em andamento");
            return;
        }
        setBusy(true, "Rodar tudo agora");
        log("==== autopiloto (" + porqu + ") " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss")
                .format(new Date()) + " ====");
        new Thread(() -> {
            try {
                log("-- 1. permissoes: " + Beacon.permEstado(this));
                if (Build.VERSION.SDK_INT >= 30 && !Beacon.allFiles(this)) {
                    log("-- 1. permissoes: falta \"todos os arquivos\" (botao na tela)");
                }
                log("-- 2. root.sh");
                File kitDir = Kit.dir(this);
                String rootSh = kitDir.getAbsolutePath() + "/root.sh";
                String rootTxt = new File(getFilesDir(), "root.txt").getAbsolutePath();
                String rr = Shell.exec("sh " + rootSh + " " + getFilesDir(), null);
                log(rr == null ? "root.sh: sem saida" : rr.trim());
                log("root.txt: " + rootTxt);
                // v1.6: root.txt e CAIXA-SHELL.txt sempre na raiz gravável
                // escolhida (cópia fica no filesDir); a coleta os inclui no tar.
                File raizGrav = Out.pick(this);
                copiarArquivo(new File(getFilesDir(), "root.txt"),
                        new File(raizGrav, "root.txt"));
                log("-- 3. shell :2222 + CAIXA-SHELL.txt");
                log("shell: http://" + Shell.ip() + ":" + ShellService.PORT + " | "
                        + ShellService.shellFilePath(this));
                log("-- 4. coleta (com push para o habeas)");
                coletar(true);
                log("-- 5. beacon");
                sendBeacon();
                log("==== autopiloto fim ====");
            } catch (Exception e) {
                log("ciclo: " + e);
            } finally {
                setBusy(false, "Rodar tudo agora");
                refreshStatus();
            }
        }).start();
    }

    // ---------- atualizar app ----------

    /** Baixa o APK novo (habeas -> github), compara versionCode e abre o instalador. */
    private void checkApp() {
        setBusy(true, "Atualizar app");
        log("== atualizar app ==");
        log("instalado: v" + AppUpdate.versionName(this) + " (code " + AppUpdate.versionCode(this) + ")");
        new Thread(() -> {
            try {
                AppUpdate.check(this, l -> log(l));
            } finally {
                setBusy(false, "Atualizar app");
                refreshStatus();
            }
        }).start();
    }

    // ---------- coletar e enviar ----------

    private void coleta() {
        if (precisaTodosArquivos()) {
            log("== coleta ==");
            log("falta: permissao — \"todos os arquivos\" ainda nao ligado (" + Beacon.permEstado(this) + ")");
            pedirPermissoes();
            refreshStatus();
            return;
        }
        if (!Beacon.raizVisivel()) {
            log("== coleta ==");
            log("falta: raiz do armazenamento invisivel (" + Beacon.permEstado(this) + ") — toque no botao de permissao");
            pedirPermissoes();
            refreshStatus();
            return;
        }
        setBusy(true, "Coletar e enviar");
        new Thread(() -> {
            try {
                coletar(false);
            } finally {
                setBusy(false, "Coletar e enviar");
            }
        }).start();
    }

    /**
     * O trabalho da coleta, sem busy (o botão e o autopiloto chamam cada um).
     * push=true: coleta.sh também tenta subir (habeas -> github -> scp) dentro
     * do aparelho; o Java sobe de qualquer forma no fim.
     * v1.6: o dir de saída é escolhido por espaço livre (Out.candidatos:
     * volumes em /storage e /storage/emulated/0/CAIXA mais espaço livre
     * primeiro; gravável com root quando o probe Java falha) e, se o tar sair
     * vazio (rc!=0 ou 0 bytes — o /data da caixa em 99% e o FUSE sem espaço
     * faziam isso), cai para o próximo dir com "falta:" no log. Com root a
     * coleta roda com `su -c` (o cartão 755 root e o /data/data ficam legíveis).
     */
    private void coletar(boolean push) {
        File kitDir = Kit.dir(this);
        log("== coleta ==");
        log("kit: " + kitDir.getAbsolutePath());
        log("raiz: " + Beacon.raiz().getAbsolutePath() + " visivel=" + Beacon.raizVisivel());
        log("permissoes: " + Beacon.permEstado(this));
        File shellTxt = new File("/storage/emulated/0/CAIXA-SHELL.txt");
        log("CAIXA-SHELL.txt: " + (shellTxt.isFile() ? shellTxt.getAbsolutePath()
                : "ausente na raiz (reserva: " + getFilesDir() + "/CAIXA-SHELL.txt)"));
        File ultimo = null;
        List<File> cands = Out.candidatos(this);
        log("saida: candidatos (mais espaço livre primeiro):");
        for (File f : cands) {
            log("  - " + f.getAbsolutePath() + " (" + Out.statTxt(f)
                    + (Out.escrevivel(f) ? ", gravável" : ", NÃO gravável") + ")");
        }
        boolean root = Shell.isRoot();
        for (File out : cands) {
            ultimo = out;
            out.mkdirs();
            log("saida: " + out.getAbsolutePath() + " (" + Out.statTxt(out) + ")");
            if (!Out.escrevivel(out)) {
                log("falta: " + out + " não é gravável — próximo candidato");
                continue;
            }
            copiarRaiz(Beacon.raiz(), out);
            String cmd = "sh " + kitDir.getAbsolutePath() + "/coleta.sh --out="
                    + out.getAbsolutePath() + " --app" + (push ? "" : " --no-push");
            // Com root, su -c: o cartão root:everybody 755 e o /data/data
            // (dalvik-cache, base.apk instalado) ficam dentro do tar.
            String all = root ? Shell.run(cmd, this::log) : Shell.exec(cmd, this::log);
            log("coleta.sh: " + (root ? "su -c" : "sh -c"));
            String outDir = lastLine(all);
            File tgz = latestTgz(out);
            if (tgz == null || tgz.length() == 0) {
                log("falta: tar vazio (rc=" + rcDe(all) + ", tamanho="
                        + (tgz == null ? "ausente" : tgz.length()) + " em " + out
                        + ") — tentando o próximo dir");
                continue;
            }
            log("== destino ==");
            sp0().edit().putBoolean("coleta_rods", true).apply();
            String name = tgz.getName();
            String[] res = Upload.toHabeas(tgz, name, this, this::log);
            if (res == null) {
                res = githubTry(tgz, out);
            }
            SharedPreferences sp = getSharedPreferences("caixa", MODE_PRIVATE);
            String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
            SharedPreferences.Editor ed = sp.edit();
            if (outDir != null && !outDir.isEmpty()) {
                ed.putString("ultima_coleta", new File(outDir).getName());
            }
            if (res != null) {
                ed.putString("upload_nome", name);
                ed.putString("upload_url", res[1]);
                ed.putString("upload_destino", res[0]);
                ed.putString("upload_quando", when);
                log("== enviado ==");
                log("nome: " + name);
                log("link: " + res[1]);
            } else {
                write(new File(out, "CAIXA_NOPUSH.txt"),
                        "coleta em " + when + "\n" + (outDir == null ? "" : outDir) + "\n"
                                + tgz.getAbsolutePath() + "\n");
                log("falta: nenhum destino funcionou — gravei CAIXA_NOPUSH.txt");
            }
            ed.apply();
            refreshStatus();
            return;
        }
        log("falta: nenhum CAIXA_*.tar.gz > 0 em nenhum dir de saída");
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        write(new File(ultimo, "CAIXA_NOPUSH.txt"), "coleta em " + when + "\nsem tar.gz\n");
        sp0().edit().putBoolean("coleta_rods", false).apply();
        refreshStatus();
    }

    /** O último "(rc=N)" da saída do coleta.sh (para a linha "tar vazio"). */
    private static String rcDe(String all) {
        if (all == null) {
            return "?";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("tar[^\\n]*?\\(rc=(-?\\d+)\\)").matcher(all);
        String rc = "?";
        while (m.find()) {
            rc = m.group(1);
        }
        return rc;
    }

    private SharedPreferences sp0() {
        return getSharedPreferences("caixa", MODE_PRIVATE);
    }

    /** Copia um arquivo (se existir) para o destino; loga ok/falta. */
    private void copiarArquivo(File de, File para) {
        if (!de.isFile()) {
            log("falta: " + de.getName() + " ausente (" + de.getParent() + ")");
            return;
        }
        try {
            para.getParentFile().mkdirs();
            FileInputStream in = new FileInputStream(de);
            FileOutputStream out = new FileOutputStream(para);
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) > 0) {
                out.write(buf, 0, r);
            }
            in.close();
            out.close();
            log("copiado: " + de.getName() + " -> " + para.getAbsolutePath());
        } catch (Exception e) {
            log("falta: copiar " + de.getName() + " (" + e + ")");
        }
    }

    /** CAIXA-SHELL.txt, .properties, github/caixa tokens da raiz para a coleta. */
    private void copiarRaiz(File raiz, File destino) {
        destino.mkdirs();
        String[] nomes = {"CAIXA-SHELL.txt", ".properties", "github-token.txt", "caixa-token.txt"};
        for (String n : nomes) {
            File f = new File(raiz, n);
            if (!f.isFile()) {
                continue;
            }
            File g = new File(destino, n);
            if (g.exists()) {
                continue;
            }
            try {
                FileInputStream in = new FileInputStream(f);
                FileOutputStream out = new FileOutputStream(g);
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) > 0) {
                    out.write(buf, 0, r);
                }
                in.close();
                out.close();
                log("copiado: " + f.getName() + " -> " + destino.getName() + "/");
            } catch (Exception e) {
                log("falta: copiar " + n + " (" + e + ")");
            }
        }
    }

    /** Último CAIXA_*.tar.gz do dir de coleta. */
    private File latestTgz(File out) {
        File[] fs = out.listFiles();
        if (fs == null) {
            return null;
        }
        List<File> tgz = new ArrayList<>();
        for (File f : fs) {
            if (f.isFile() && f.getName().startsWith("CAIXA_") && f.getName().endsWith(".tar.gz")) {
                tgz.add(f);
            }
        }
        if (tgz.isEmpty()) {
            return null;
        }
        File[] arr = tgz.toArray(new File[0]);
        Arrays.sort(arr, (a, b) -> a.getName().compareTo(b.getName()));
        return arr[arr.length - 1];
    }

    /** GitHub com token salvo (github-token.txt); precisa de git no aparelho. */
    private String[] githubTry(File tgz, File out) {
        String token = readFirst(new File[]{
                new File(Environment.getExternalStorageDirectory(), "github-token.txt"),
                new File(getFilesDir(), "github-token.txt")});
        if (token == null) {
            log("falta: token do github (github-token.txt)");
            return null;
        }
        if (Shell.exec("command -v git", null) == null) {
            log("falta: git no aparelho");
            return null;
        }
        File work = new File(getCacheDir(), "push");
        Shell.exec("rm -rf " + work.getAbsolutePath(), null);
        String url = "https://x-access-token:" + token + "@github.com/" + Kit.REPO + ".git";
        log("github: clonando " + Kit.REPO);
        String cl = Shell.exec("git clone -q --depth 1 " + url + " " + work.getAbsolutePath(),
                this::log);
        if (cl == null || !work.isDirectory()) {
            log("falta: github clone falhou");
            return null;
        }
        Shell.exec("rm -rf " + work.getAbsolutePath() + "/CAIXA_*", null);
        Shell.exec("cp -R " + out.getAbsolutePath() + "/CAIXA_* " + work.getAbsolutePath() + "/",
                this::log);
        String push = Shell.exec(
                "cd " + work.getAbsolutePath()
                        + " && git add -A"
                        + " && git -c user.email=kit@caixa-preta -c user.name=caixa"
                        + " commit -qm caixa && git push -q " + url + " HEAD",
                this::log);
        if (push == null) {
            log("falta: github push falhou");
            return null;
        }
        String web = "https://github.com/" + Kit.REPO + "/tree/main/";
        log("github ok: " + web);
        return new String[]{"github", web};
    }

    // ---------- terminal ----------

    private void runCmd() {
        String cmd = cmdEdit.getText().toString().trim();
        if (cmd.isEmpty()) {
            return;
        }
        hist.add(0, cmd);
        histIdx = -1;
        term("$ " + cmd);
        new Thread(() -> {
            Shell.exec(cmd, l -> term(l));
        }).start();
    }

    private void histMove(int dir) {
        if (hist.isEmpty()) {
            return;
        }
        histIdx = Math.max(-1, Math.min(hist.size() - 1, histIdx + dir));
        cmdEdit.setText(histIdx < 0 ? "" : hist.get(histIdx));
        cmdEdit.setSelection(cmdEdit.getText().length());
    }

    // ---------- util ----------

    private static String lastLine(String all) {
        if (all == null) {
            return null;
        }
        String[] lines = all.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String s = lines[i].trim();
            if (!s.isEmpty()) {
                return s;
            }
        }
        return null;
    }

    private static String readFirst(File[] files) {
        for (File f : files) {
            try {
                if (f.isFile()) {
                    FileInputStream in = new FileInputStream(f);
                    byte[] buf = new byte[4096];
                    int n = in.read(buf);
                    in.close();
                    if (n > 0) {
                        return new String(buf, 0, n).trim();
                    }
                }
            } catch (Exception e) {
                // tenta o próximo
            }
        }
        return null;
    }

    private static void write(File f, String txt) {
        try {
            f.getParentFile().mkdirs();
            FileOutputStream o = new FileOutputStream(f);
            o.write(txt.getBytes("UTF-8"));
            o.close();
        } catch (Exception e) {
            // melhor esforço
        }
    }
}