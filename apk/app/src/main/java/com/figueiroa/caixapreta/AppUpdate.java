package com.figueiroa.caixapreta;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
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
 * toque. Sem root: abre o instalador (um toque). O dono nunca precisa de adb
 * nem de pendrive para o app: só o link.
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
        return instalar(a, dst, remoto, nomeNovo, log);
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
    public static boolean instalar(Activity a, File apk, int novoCode, String nomeNovo, Log log) {
        String pkg = a.getPackageName();
        if (Shell.isRoot()) {
            String caminho = apk.getAbsolutePath();
            String r = Shell.run("pm install -r -g \"" + caminho + "\"", null);
            String r2 = r == null ? "" : r.trim();
            log.line("app-update: pm install (su): " + (r2.isEmpty() ? "(sem saida)" : r2));
            if (r != null && (r.contains("Success") || r.contains("success"))) {
                log.line("app-update: instalado v" + rotulo(novoCode, nomeNovo) + "; relancando");
                String rel = Shell.run("am start -n " + pkg + "/" + pkg + ".MainActivity", null);
                log.line("app-update: relancar: " + (rel == null ? "?" : rel.trim()));
                Beacon.send(a, null);
                return true;
            }
            log.line("app-update: pm install falhou — abrindo o instalador (um toque)");
        } else {
            log.line("app-update: sem root — abrindo o instalador (um toque)");
        }
        abrirInstalador(a, apk, log);
        return true;
    }

    /** Abre o instalador: FileProvider no API ≥24, Uri.fromFile abaixo. */
    private static void abrirInstalador(Activity a, File apk, Log log) {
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
            log.line("app-update: instalador aberto (mesma assinatura: atualiza por cima)");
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