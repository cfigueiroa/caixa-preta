package com.figueiroa.caixapreta;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

/**
 * Tela do kit: Coletar e enviar, Atualizar kit, Terminal e status.
 * O servidor HTTP (porta 2222) mora no ShellService e sobe junto.
 */
public class MainActivity extends Activity {

    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private TextView statusView;
    private TextView logView;
    private TextView termView;
    private EditText cmdEdit;
    private Button btnColeta;
    private Button btnUpdate;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> hist = new ArrayList<>();
    private int histIdx = -1;
    private volatile boolean busy = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        buildUi();
        Kit.ensure(this);
        startShell();
        checkKit(false);
    }

    @Override
    protected void onResume() {
        super.onResume();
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

        btnUpdate = button("Atualizar kit");
        btnUpdate.setOnClickListener(v -> checkKit(true));
        root.addView(btnUpdate, lp(MATCH, WRAP));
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
            sb.append("su: ").append(su);
            sb.append(" | IP: ").append(ip);
            if (!iface.isEmpty()) {
                sb.append(" (").append(iface).append(")");
            }
            sb.append("\n").append(Build.MANUFACTURER).append(" ").append(Build.MODEL);
            sb.append(" | Android ").append(Build.VERSION.RELEASE)
                    .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")");
            sb.append("\nkit: v").append(kit.isEmpty() ? "?" : kit);
            sb.append(" | ultima coleta: ").append(last.isEmpty() ? "-" : last);
            if (!upUrl.isEmpty()) {
                sb.append("\nultimo envio: ").append(upUrl);
            }
            sb.append("\nshell: http://").append(ip).append(":").append(ShellService.PORT)
                    .append(" | CAIXA-SHELL.txt");
            final String s = sb.toString();
            ui.post(() -> statusView.setText(s));
        }).start();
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
        });
    }

    // ---------- coletar e enviar ----------

    private void coleta() {
        setBusy(true, "Coletar e enviar");
        new Thread(() -> {
            try {
                File kitDir = Kit.dir(this);
                File out = outDir();
                out.mkdirs();
                log("== coleta ==");
                log("kit: " + kitDir.getAbsolutePath());
                log("saida: " + out.getAbsolutePath());
                String cmd = "sh " + kitDir.getAbsolutePath() + "/coleta.sh "
                        + out.getAbsolutePath() + " --app --no-push";
                String all = Shell.exec(cmd, this::log);
                String outDir = lastLine(all);
                log("== destino ==");
                File tgz = latestTgz(out);
                String[] res = null;
                String name = null;
                if (tgz != null) {
                    name = tgz.getName();
                    res = Upload.toHabeas(tgz, name, this::log);
                    if (res == null) {
                        res = githubTry(tgz, out);
                    }
                } else {
                    log("falta: nenhum CAIXA_*.tar.gz em " + out);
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
                                    + (tgz == null ? "sem tar.gz\n" : tgz.getAbsolutePath() + "\n"));
                    log("falta: nenhum destino funcionou — gravei CAIXA_NOPUSH.txt");
                }
                ed.apply();
                refreshStatus();
            } finally {
                setBusy(false, "Coletar e enviar");
            }
        }).start();
    }

    /** /sdcard/CAIXA se der escrever; senão no dir do app. */
    private File outDir() {
        File sd = Environment.getExternalStorageDirectory();
        File probe = new File(sd, ".caixa-write-test");
        try {
            FileOutputStream t = new FileOutputStream(probe);
            t.write("x".getBytes("UTF-8"));
            t.close();
            probe.delete();
            return new File(sd, "CAIXA");
        } catch (Exception e) {
            return new File(getFilesDir(), "CAIXA");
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