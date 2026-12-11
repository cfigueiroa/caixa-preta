package com.figueiroa.caixapreta;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;

/**
 * Envio ao habeas.courses em partes de até 8MB: tar.gz -> partes -> commit.
 * POST /api/box/upload com x-caixa-token e x-caixa-name; partes com
 * ?name=&part=&total=; fechar com ?name=&commit=.
 */
public final class Upload {

    public static final String HC_BASE = "https://habeas.courses";
    private static final int PART = 8 * 1024 * 1024;

    private Upload() {
    }

    /**
     * Token do habeas (v1.6): caixa-token.txt na raiz gravável escolhida ->
     * env CAIXA_TOKEN -> default novo. O campus aceita também o token antigo
     * (c556…7b460), que segue valendo.
     */
    public static String token(Context ctx) {
        return Out.token(ctx);
    }

    public interface Progress {
        void line(String s);
    }

    /** Sobe o tar.gz. Resultado: {destino, url} ou null se falhou tudo. */
    public static String[] toHabeas(File tgz, String name, Context ctx, Progress p) {
        String token = token(ctx);
        FileInputStream in = null;
        try {
            long size = tgz.length();
            if (size <= PART) {
                p.line("habeas: enviando " + size + " bytes");
                in = new FileInputStream(tgz);
                byte[] data = readAll(in);
                String body = post(HC_BASE + "/api/box/upload", name, token, data, data.length);
                if (body == null) {
                    p.line("falta: habeas (POST inteiro falhou)");
                    return null;
                }
                return done(body, name, p);
            }
            int total = (int) ((size + PART - 1) / PART);
            p.line("habeas: " + size + " bytes em " + total + " partes de 8MB");
            in = new FileInputStream(tgz);
            byte[] buf = new byte[PART];
            for (int i = 1; i <= total; i++) {
                int n = readFully(in, buf);
                String url = HC_BASE + "/api/box/upload?name=" + enc(name)
                        + "&part=" + i + "&total=" + total;
                String body = post(url, name, token, buf, n);
                if (body == null || !body.contains("\"ok\":true")) {
                    p.line("falta: habeas parte " + i + "/" + total);
                    return null;
                }
                p.line("  parte " + i + "/" + total + " ok");
            }
            String body = post(HC_BASE + "/api/box/upload?name=" + enc(name) + "&commit=" + total,
                    name, token, new byte[0], 0);
            if (body == null) {
                p.line("falta: habeas commit");
                return null;
            }
            return done(body, name, p);
        } catch (Exception e) {
            p.line("falta: habeas (" + e + ")");
            return null;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception e) {
                // ignora
            }
        }
    }

    private static String[] done(String body, String name, Progress p) {
        String url = jsonStr(body, "url");
        if (url == null) {
            url = HC_BASE + "/api/box/" + name;
        }
        p.line("habeas ok: " + url);
        return new String[]{"habeas", url};
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static int readFully(InputStream in, byte[] buf) throws Exception {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) {
                break;
            }
            off += n;
        }
        return off;
    }

    private static String post(String url, String name, String token, byte[] data, int len) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new java.net.URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(120000);
            c.setRequestProperty("x-caixa-token", token);
            c.setRequestProperty("x-caixa-name", name);
            c.setRequestProperty("Content-Type", "application/octet-stream");
            OutputStream o = c.getOutputStream();
            o.write(data, 0, len);
            o.close();
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            String body = "";
            if (in != null) {
                body = new String(readAll(in), "UTF-8");
                in.close();
            }
            return code >= 200 && code < 300 ? body : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    /** Valor de "chave":"valor" no corpo; null se não tem. */
    static String jsonStr(String body, String key) {
        int i = body.indexOf("\"" + key + "\":\"");
        if (i < 0) {
            return null;
        }
        int a = i + key.length() + 4;
        int b = body.indexOf('"', a);
        return b < 0 ? null : body.substring(a, b);
    }
}