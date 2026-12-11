package com.figueiroa.caixapreta;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Kit (coleta.sh, auto.sh, ssl-hook.js, VERSION): vem embutido no APK em
 * assets/kit, vive no dir do app e se atualiza pelo repo (raw -> habeas).
 */
public final class Kit {

    public static final String REPO = "cfigueiroa/caixa-preta";
    public static final String RAW_BASE = "https://raw.githubusercontent.com/" + REPO + "/main/";
    public static final String HC_BASE = "https://habeas.courses";
    private static final String[] FILES = {"coleta.sh", "auto.sh", "root.sh", "ssl-hook.js", "dirtyc0w-aarch64", "VERSION"};
    /** Só texto: update() baixa do repo como texto; o binário vem nos assets. */
    private static final String[] TEXT_FILES = {"coleta.sh", "auto.sh", "root.sh", "ssl-hook.js", "VERSION"};

    private Kit() {
    }

    /** Onde o kit vive no aparelho. */
    public static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "kit");
    }

    /**
     * Extrai assets/kit para o dir do kit (só o que faltar). Se o app mudou de
     * versão desde a última extração, o kit embutido é mais novo que o
     * instalado: re-extrai tudo (o "Atualizar kit" do repo é outra coisa).
     */
    public static void ensure(Context ctx) {
        File d = dir(ctx);
        d.mkdirs();
        String appVer = appVersion(ctx);
        String last = ctx.getSharedPreferences("caixa", Context.MODE_PRIVATE)
                .getString("kit_app_version", "");
        boolean reextrair = !appVer.isEmpty() && !appVer.equals(last);
        for (String name : FILES) {
            File f = new File(d, name);
            if (!reextrair && f.exists() && f.length() > 0) {
                continue;
            }
            InputStream in = null;
            FileOutputStream out = null;
            try {
                in = ctx.getAssets().open("kit/" + name);
                out = new FileOutputStream(f);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } catch (IOException e) {
                // segue com os outros
            } finally {
                close(in);
                close(out);
            }
        }
        if (reextrair) {
            ctx.getSharedPreferences("caixa", Context.MODE_PRIVATE).edit()
                    .putString("kit_app_version", appVer).apply();
        }
    }

    private static String appVersion(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    /** Versão do kit instalado (VERSION local) ou "". */
    public static String version(File kitDir) {
        try {
            FileInputStream in = new FileInputStream(new File(kitDir, "VERSION"));
            byte[] buf = new byte[64];
            int n = in.read(buf);
            in.close();
            if (n > 0) {
                return new String(buf, 0, n).trim();
            }
        } catch (Exception e) {
            // sem VERSION
        }
        return "";
    }

    /** remote > local? Compara números separados por ponto. */
    public static boolean isNewer(String remote, String local) {
        String[] a = remote.split("\\.");
        String[] b = local.split("\\.");
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = num(a, i);
            int y = num(b, i);
            if (x != y) {
                return x > y;
            }
        }
        return false;
    }

    private static int num(String[] p, int i) {
        if (i >= p.length) {
            return 0;
        }
        try {
            return Integer.parseInt(p[i].replaceAll("[^0-9].*$", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    /** Baixa um arquivo do kit: raw do repo, senão habeas. Corpo ou null. */
    public static String fetch(String name) {
        String body = httpGet(RAW_BASE + name);
        if (body == null) {
            body = httpGet(HC_BASE + "/api/box/" + name);
        }
        return body;
    }

    /** GET com timeout; corpo se 2xx, senão null. */
    public static String httpGet(String url) {
        Log.i("caixa", "httpGet: " + url);
        try {
            java.net.HttpURLConnection c =
                    (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "caixa-preta-app");
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            if (in == null) {
                return null;
            }
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            in.close();
            c.disconnect();
            return code >= 200 && code < 300 ? new String(bos.toByteArray(), "UTF-8") : null;
        } catch (Exception e) {
            Log.i("caixa", "httpGet: falhou " + url + " (" + e + ")");
            return null;
        }
    }

    public interface KitLog {
        void line(String s);
    }

    /**
     * "Atualizar kit": compara VERSION e, se a do repo for maior, baixa os
     * scripts e substitui os locais. Devolve linhas de resumo.
     */
    public static List<String> update(Context ctx, KitLog log) {
        List<String> out = new ArrayList<>();
        File d = dir(ctx);
        ensure(ctx);
        String local = version(d);
        String remote = fetch("VERSION");
        if (remote == null) {
            out.add("falta: VERSION do repo (raw e habeas)");
            return out;
        }
        remote = remote.trim();
        if (remote.isEmpty()) {
            out.add("falta: VERSION vazia no repo");
            return out;
        }
        if (!isNewer(remote, local)) {
            out.add("kit ja esta atualizado: v" + (local.isEmpty() ? "?" : local));
            return out;
        }
        out.add("kit v" + (local.isEmpty() ? "?" : local) + " -> v" + remote + ": baixando...");
        int ok = 0;
        for (String name : TEXT_FILES) {
            String body = fetch(name);
            if (body == null) {
                out.add("  falta: " + name);
                continue;
            }
            FileOutputStream fo = null;
            try {
                fo = new FileOutputStream(new File(d, name));
                fo.write(body.getBytes("UTF-8"));
                ok++;
            } catch (IOException e) {
                out.add("  falta: " + name + " (" + e + ")");
            } finally {
                close(fo);
            }
        }
        out.add(ok == TEXT_FILES.length
                ? "kit v" + remote + " instalado"
                : "kit v" + remote + " parcial (" + ok + "/" + TEXT_FILES.length + ")");
        return out;
    }

    private static void close(java.io.Closeable c) {
        try {
            if (c != null) {
                c.close();
            }
        } catch (IOException e) {
            // ignora
        }
    }
}