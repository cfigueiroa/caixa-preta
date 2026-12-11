package com.figueiroa.caixapreta;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Auto-update do app: baixa o APK novo do habeas (senão do GitHub), compara o
 * versionCode com o instalado e instala por cima (mesma keystore = dados
 * mantidos). Com root: `su -c pm install -r -g <apk>` e relança o app, sem
 * toque. Sem root: abre o instalador (um toque) e deixa a notificação "Caixa
 * preta vX disponível" na barra para o dono tocar de lá. O que foi feito (modo
 * su/instalador, versionCode, versão, sha256 e hora) fica nas preferências
 * (`update_*`) e no beacon. O dono nunca precisa de adb nem de pendrive para o
 * app: só o link.
 */
public final class AppUpdate {

    private static final String[] FONTES = {
            Upload.HC_BASE + "/api/box/caixa-preta.apk",
            "https://github.com/" + Kit.REPO + "/releases/latest/download/caixa-preta.apk"};
    private static final int TETO = 64 * 1024 * 1024;

    private AppUpdate() {
    }

    public interface Log {
        void line(String s);
    }

    private static final Log NADA = new Log() {
        @Override
        public void line(String s) {
        }
    };

    /**
     * Rodada de auto-update (a cada hora): baixa, compara e, se maior, instala.
     * true se baixou e mandou instalar. log pode ser NADA (modo silencioso).
     */
    public static boolean check(Activity a, Log log) {
        File dst = new File(a.getCacheDir(), "caixa-preta.apk");
        int remoto = download(a, dst, log);
        int atual = versionCode(a);
        if (remoto < 0) {
            log.line("app-update: falta: APK novo (habeas e github)");
            return false;
        }
        if (remoto <= atual) {
            log.line("app-update: app ja esta na v" + versionName(a) + " (code " + atual + ")");
            return false;
        }
        String nomeNovo = versionNameDoRepo();
        log.line("app-update: " + rotulo(remoto, nomeNovo) + " (code " + remoto + ") > instalada v"
                + versionName(a) + " (code " + atual + ")");
        String sha = verificarSha(dst, log);
        return instalar(a, dst, remoto, nomeNovo, sha, log);
    }

    /** Baixa o APK novo para `dst` e devolve o versionCode dele (-1 se falhou tudo). */
    public static int download(Activity a, File dst, Log log) {
        dst.delete();
        long total = -1;
        HttpURLConnection c = null;
        try {
            for (String url : FONTES) {
                c = open(url);
                int code = c.getResponseCode();
                if (code < 200 || code >= 300) {
                    log.line("app-update: " + code + " em " + url);
                    c.disconnect();
                    c = null;
                    continue;
                }
                total = c.getContentLengthLong();
                if (total > TETO) {
                    log.line("app-update: arquivo grande demais (" + total + " bytes) — pulando " + url);
                    c.disconnect();
                    c = null;
                    continue;
                }
                log.line("app-update: baixando " + url + " (" + total + " bytes)");
                InputStream in = c.getInputStream();
                OutputStream out = new FileOutputStream(dst);
                byte[] buf = new byte[64 * 1024];
                long lido = 0;
                int pct = -1;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    lido += n;
                    if (total > 0) {
                        int p = (int) (lido * 100 / total);
                        if (p / 10 != pct / 10) {
                            pct = p;
                            log.line("  " + p + "% (" + lido + "/" + total + ")");
                        }
                    }
                }
                in.close();
                out.close();
                c.disconnect();
                c = null;
                break;
            }
            if (c != null) {
                c.disconnect();
            }
            if (!dst.isFile() || dst.length() == 0) {
                return -1;
            }
            log.line("app-update: ok " + dst.length() + " bytes em cache");
            return versionCode(dst);
        } catch (Exception e) {
            log.line("app-update: falta baixar (" + e + ")");
            return -1;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Exception e) {
                    // ignora
                }
            }
        }
    }

    /**
     * Instala por cima. Com root: `su -c pm install -r -g <apk>` e relança o
     * app (mesma assinatura = atualização). Sem root (ou se o pm falhar):
     * abre o instalador com um toque.
     */
    public static boolean instalar(Activity a, File apk, int novoCode, String nomeNovo, String sha,
                                   Log log) {
        String pkg = a.getPackageName();
        String rotulo = rotulo(novoCode, nomeNovo);
        if (Shell.isRoot()) {
            String caminho = apk.getAbsolutePath();
            String r = Shell.run("pm install -r -g \"" + caminho + "\"", null);
            String r2 = r == null ? "" : r.trim();
            log.line("app-update: pm install (su): " + (r2.isEmpty() ? "(sem saida)" : r2));
            if (r != null && (r.contains("Success") || r.contains("success"))) {
                log.line("app-update: instalado " + rotulo + "; relancando");
                gravarPrefs(a, novoCode, nomeNovo, "su", sha, "ok");
                String rel = Shell.run("am start -n " + pkg + "/" + pkg + ".MainActivity", null);
                log.line("app-update: relancar: " + (rel == null ? "?" : rel.trim()));
                Beacon.send(a, null);
                return true;
            }
            log.line("app-update: pm install falhou — abrindo o instalador (um toque)");
        } else {
            log.line("app-update: sem root — abrindo o instalador (um toque)");
        }
        abrirInstalador(a, apk, rotulo, log);
        gravarPrefs(a, novoCode, nomeNovo, "instalador", sha, "instalador-aberto");
        notificarInstalador(a, rotulo);
        return true;
    }

    /** O que foi feito fica nas preferências (update_*) e sai no beacon. */
    public static void gravarPrefs(Context ctx, int code, String nome, String modo, String sha,
                                   String resultado) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("caixa", Context.MODE_PRIVATE);
            sp.edit()
                    .putString("update_code", String.valueOf(code))
                    .putString("update_nome", nome == null ? "" : nome)
                    .putString("update_modo", modo)
                    .putString("update_sha", sha == null ? "" : sha)
                    .putString("update_resultado", resultado)
                    .putString("update_quando",
                            new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date()))
                    .apply();
        } catch (Exception e) {
            // melhor esforço
        }
    }

    /**
     * Notificação na barra (API <33 também): o instalador abre na hora, mas a
     * TV Box fica na home do Brasil TV — a notificação é o caminho de volta
     * para o toque em "Instalar" sem abrir o app pelo launcher.
     */
    public static void notificarInstalador(Activity a, String rotulo) {
        try {
            NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            String id = "update";
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(id, "Atualização do app",
                        NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent abrir = new Intent(a, MainActivity.class);
            abrir.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_UPDATE_CURRENT
                    | PendingIntent.FLAG_IMMUTABLE : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(a, 2, abrir, flags);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(a, id) : new Notification.Builder(a);
            Notification n = b.setContentTitle("Caixa preta " + rotulo + " disponível")
                    .setContentText("Toque para instalar (ou abra o app e toque em Atualizar app)")
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build();
            nm.notify(2, n);
            Log2("caixa", "app-update: notificação gravada (id 2)");
        } catch (Exception e) {
            Log2("caixa", "app-update: falta notificar (" + e + ")");
        }
    }

    private static void Log2(String tag, String msg) {
        android.util.Log.i(tag, msg);
    }

    /**
     * Confere o sha256 do APK baixado contra caixa-preta.apk.sha256 (habeas,
     * senão github). Download incompleto/alterado vira linha "falta:".
     * Devolve o sha256 real (para as preferências e o beacon).
     */
    private static String verificarSha(File dst, Log log) {
        String esperado = null;
        for (String url : new String[]{
                Upload.HC_BASE + "/api/box/caixa-preta.apk.sha256",
                "https://github.com/" + Kit.REPO + "/releases/latest/download/caixa-preta.apk.sha256"}) {
            String body = Kit.httpGet(url);
            if (body == null) {
                continue;
            }
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("[0-9a-f]{64}").matcher(body.toLowerCase());
            if (m.find()) {
                esperado = m.group();
                break;
            }
        }
        String real = sha256(dst);
        if (esperado == null) {
            log.line("app-update: sha256: sem caixa-preta.apk.sha256 — pulando a conferência");
            return real;
        }
        log.line(esperado.equals(real)
                ? "app-update: sha256 ok (" + real.substring(0, 12) + "...)"
                : "app-update: falta: sha256 difere (esperado " + esperado.substring(0, 12)
                        + "..., real " + (real == null ? "?" : real.substring(0, 12)) + "...)");
        return real;
    }

    /** sha256 hex do arquivo ou null. */
    private static String sha256(File f) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            in.close();
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Abre o instalador: FileProvider no API ≥24, Uri.fromFile abaixo. */
    private static void abrirInstalador(Activity a, File apk, String rotulo, Log log) {
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(uriDe(a, apk), "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            // ignora
        }
        if (Build.VERSION.SDK_INT >= 26 && !a.getPackageManager().canRequestPackageInstalls()) {
            try {
                Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:" + a.getPackageName()));
                a.startActivity(s);
                log.line("app-update: ligue \"instalar apps desconhecidos\" para este app e toque de novo");
                return;
            } catch (Exception e) {
                log.line("falta: tela de apps desconhecidos (" + e + ")");
            }
        }
        try {
            a.startActivity(i);
            log.line("app-update: toque em Instalar para ir para a " + rotulo
                    + " (mesma assinatura: atualiza por cima)");
        } catch (Exception e) {
            log.line("falta: abrir instalador (" + e + ")");
        }
    }

    private static android.net.Uri uriDe(Activity a, File apk) {
        if (Build.VERSION.SDK_INT >= 24) {
            return android.net.Uri.parse("content://" + a.getPackageName()
                    + ".fileprovider/apk/" + apk.getName());
        }
        return android.net.Uri.fromFile(apk);
    }

    /** versionCode do app instalado. */
    public static int versionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    public static String versionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** Lê o versionCode do AndroidManifest.xml dentro do APK (Zip + pull parser). */
    public static int versionCode(File apk) {
        ZipFile z = null;
        try {
            z = new ZipFile(apk);
            ZipEntry e = z.getEntry("AndroidManifest.xml");
            if (e == null) {
                return -1;
            }
            InputStream in = z.getInputStream(e);
            org.xmlpull.v1.XmlPullParserFactory f = org.xmlpull.v1.XmlPullParserFactory.newInstance();
            org.xmlpull.v1.XmlPullParser p = f.newPullParser();
            p.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
            p.setInput(in, "UTF-8");
            int ev = p.getEventType();
            while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (ev == org.xmlpull.v1.XmlPullParser.START_TAG
                        && "application".equals(p.getName())
                        && "versionCode".equals(p.getAttributeValue("http://schemas.android.com/apk/res/android", "versionCode"))) {
                    String v = p.getAttributeValue(null, "versionCode");
                    try {
                        return Integer.parseInt(v);
                    } catch (Exception ex) {
                        return -1;
                    }
                }
                ev = p.next();
            }
            return -1;
        } catch (Exception ex) {
            return -1;
        } finally {
            try {
                if (z != null) {
                    z.close();
                }
            } catch (Exception ex) {
                // ignora
            }
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(120000);
        c.setRequestProperty("User-Agent", "caixa-preta-app");
        return c;
    }

    /** "v1.3 (code 3)": o versionName vem do VERSION do repo; senão só o code. */
    private static String rotulo(int code, String nome) {
        return (nome == null || nome.isEmpty() ? "v" + code : "v" + nome) + " (code " + code + ")";
    }

    /** VERSION do kit no repo (raw, senão habeas) ou null. */
    private static String versionNameDoRepo() {
        try {
            String v = Kit.fetch("VERSION");
            return v == null ? null : v.trim();
        } catch (Exception e) {
            return null;
        }
    }
}