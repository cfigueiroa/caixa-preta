package com.figueiroa.caixapreta;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Shell remoto pela caixa de entrada do habeas (sem LAN):
 *   GET  https://habeas.courses/api/box/CAIXA-CMD.txt   (a casa escreve o comando)
 *   executa cada linha (sh -c; su -c quando root)
 *   POST CAIXA-OUT-<ts>.txt                             (saída junta, stdout+stderr)
 *   POST CAIXA-CMD.txt  = "done:<ts>:<sha256[0..8]>"    (accuse; o box-store substitui)
 * O último comando visto fica nas preferências: reboot não repete.
 */
public final class CmdPoll {

    public static final long INTERVAL_MS = 30 * 1000L;
    public static final String CMD_NAME = "CAIXA-CMD.txt";

    private CmdPoll() {
    }

    public interface Log {
        void line(String s);
    }

    /** POST de texto para o box (x-caixa-name). true se ok. */
    public static boolean put(String name, String body, Log log) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new java.net.URL(Upload.HC_BASE + "/api/box/upload").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("x-caixa-token", Upload.HC_TOKEN);
            c.setRequestProperty("x-caixa-name", name);
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            byte[] data = body.getBytes("UTF-8");
            OutputStream o = c.getOutputStream();
            o.write(data);
            o.close();
            int code = c.getResponseCode();
            String resp = read(code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
            c.disconnect();
            if (code >= 200 && code < 300) {
                return true;
            }
            if (log != null) {
                log.line("poll: falta POST " + name + " (HTTP " + code + " " + trim(resp) + ")");
            }
            return false;
        } catch (Exception e) {
            if (log != null) {
                log.line("poll: falta POST " + name + " (" + e + ")");
            }
            return false;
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

    /** GET do box (público). Corpo ou null. */
    public static String get(String name) {
        return Kit.httpGet(Upload.HC_BASE + "/api/box/" + name);
    }

    /**
     * Uma rodada do poller. Devolve true se rodou um comando novo.
     */
    public static boolean poll(Activity a, Log log) {
        SharedPreferences sp = a.getSharedPreferences("caixa", Activity.MODE_PRIVATE);
        String seen = sp.getString("cmd_seen", "");
        android.util.Log.i("caixa", "poll: GET " + Upload.HC_BASE + "/api/box/" + CMD_NAME);
        String body;
        try {
            body = get(CMD_NAME);
        } catch (Exception e) {
            body = null;
        }
        android.util.Log.i("caixa", "poll: corpo=" + (body == null ? "null" : body.trim().replaceAll("\\s+", " ").substring(0, Math.min(80, body.trim().length()))));
        if (body == null) {
            return false;
        }
        body = body.replace("\r", "");
        String cmd = body.trim();
        if (cmd.isEmpty() || cmd.startsWith("done:")) {
            return false;
        }
        if (cmd.equals(seen)) {
            return false;
        }
        log.line("== comando da casa ==");
        log.line("  GET " + CMD_NAME + " -> " + cmd);
        long ts = System.currentTimeMillis();
        StringBuilder out = new StringBuilder();
        out.append("# caixa-preta ").append(appName(a)).append(" pid ").append(Process.myPid()).append('\n');
        out.append("# cmd: ").append(cmd).append('\n');
        for (String line : cmd.split("\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#")) {
                continue;
            }
            out.append("$ ").append(l).append('\n');
            String r = Shell.run(l, null);
            out.append(r == null ? "" : r);
            if (r == null || !r.endsWith("\n")) {
                out.append('\n');
            }
        }
        String sha = sha8(out.toString());
        String when = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ").format(new Date(ts));
        String name = "CAIXA-OUT-" + new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date(ts)) + ".txt";
        out.insert(0, "# ts: " + when + "\n# sha256[0..8]: " + sha + "\n");
        boolean ok = put(name, out.toString(), log);
        log.line(ok ? "  ok: " + name + " (" + out.length() + " bytes, sha " + sha + ")"
                : "  falta: POST " + name);
        put(CMD_NAME, "done:" + when + ":" + sha, log);
        sp.edit().putString("cmd_seen", cmd).putString("cmd_last_out", name).apply();
        return true;
    }

    private static String sha8(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02x", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }

    private static String appName(Context a) {
        try {
            return "v" + a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private static String read(InputStream in) {
        if (in == null) {
            return "";
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static String trim(String s) {
        if (s == null) {
            return "";
        }
        s = s.trim().replace("\n", " ");
        return s.length() > 120 ? s.substring(0, 120) : s;
    }
}