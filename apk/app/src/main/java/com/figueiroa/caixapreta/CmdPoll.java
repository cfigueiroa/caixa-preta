package com.figueiroa.caixapreta;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shell remoto pela caixa de entrada do habeas (sem LAN):
 *   GET  https://habeas.courses/api/box/CAIXA-CMD.txt   (a casa escreve o comando;
 *        emulador: CAIXA-CMD-emu.txt, ver Canal, v1.7)
 *   executa cada linha (sh -c; su -c quando root)
 *   POST CAIXA-OUT-<ts>.txt                             (saída junta, stdout+stderr)
 *   POST CAIXA-CMD.txt  = "done:<ts>:<sha256[0..8]>"    (accuse; o box-store substitui)
 * O último comando visto fica nas preferências: reboot não repete.
 *
 * v1.6:
 *  - poll a cada 2 s (antes 30 s) e com trava: dois pollers ao mesmo tempo
 *    (onResume reagenda) não rodam o mesmo comando duas vezes;
 *  - "done:" não é mais pulado às cegas: o sha8 do ack é comparado com o sha
 *    da última saída nossa; ack de outra coisa vira linha no log;
 *  - diretiva de linha "upload:<caminho absoluto>": sobe o arquivo pelo
 *   Upload.toHabeas (x-caixa-name = basename) e loga o resultado no CAIXA-OUT.
 */
public final class CmdPoll {

    public static final long INTERVAL_MS = 2 * 1000L;
    /** Canal principal (TVBox real). O emulador usa Canal.cmd(ctx) (v1.7). */
    public static final String CMD_NAME = "CAIXA-CMD.txt";

    /** Um poller por vez: o GET de 2 s nunca empilha com o anterior. */
    private static final AtomicBoolean RODANDO = new AtomicBoolean(false);

    private CmdPoll() {
    }

    public interface Log {
        void line(String s);
    }

    /** POST de texto para o box (x-caixa-name). true se ok. */
    public static boolean put(String name, String body, Context ctx, Log log) {
        String token = Upload.token(ctx);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new java.net.URL(Upload.HC_BASE + "/api/box/upload").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("x-caixa-token", token);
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
     * Trava: se outro poller já está rodando, sai na hora.
     */
    public static boolean poll(Activity a, Log log) {
        if (!RODANDO.compareAndSet(false, true)) {
            return false;
        }
        try {
            return pollAgora(a, log);
        } finally {
            RODANDO.set(false);
        }
    }

    private static boolean pollAgora(Activity a, Log log) {
        SharedPreferences sp = a.getSharedPreferences("caixa", Activity.MODE_PRIVATE);
        String seen = sp.getString("cmd_seen", "");
        String lastSha = sp.getString("cmd_last_sha", "");
        String cmdName = Canal.cmd(a);
        android.util.Log.i("caixa", "poll: GET " + Upload.HC_BASE + "/api/box/" + cmdName);
        String body;
        try {
            body = get(cmdName);
        } catch (Exception e) {
            body = null;
        }
        if (body == null) {
            return false;
        }
        body = body.replace("\r", "");
        String cmd = body.trim();
        android.util.Log.i("caixa", "poll: corpo=" + (cmd.isEmpty() ? "<vazio>"
                : cmd.replaceAll("\\s+", " ").substring(0, Math.min(80, cmd.length()))));
        if (cmd.isEmpty() || cmd.equals(seen)) {
            return false;
        }
        if (cmd.startsWith("done:")) {
            // Ack, não comando: só o nosso (sha da última saída) é silencioso.
            String sha = ackSha(cmd);
            if (sha.equals(lastSha)) {
                return false;
            }
            log.line("poll: ack desconhecido (" + cmd + "; última saída sha "
                    + (lastSha.isEmpty() ? "?" : lastSha) + ") — ignorando");
            return false;
        }
        log.line("== comando da casa ==");
        log.line("  GET " + cmdName + " -> " + first(cmd));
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
            if (l.startsWith("upload:")) {
                out.append(upload(l.substring("upload:".length()).trim(), a, log));
                continue;
            }
            String r = Shell.run(l, null);
            out.append(r == null ? "" : r);
            if (r == null || !r.endsWith("\n")) {
                out.append('\n');
            }
        }
        String sha = sha8(out.toString());
        String when = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ").format(new Date(ts));
        String name = Canal.outPrefixo(a) + new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date(ts)) + ".txt";
        out.insert(0, "# ts: " + when + "\n# sha256[0..8]: " + sha + "\n");
        boolean ok = put(name, out.toString(), a, log);
        log.line(ok ? "  ok: " + name + " (" + out.length() + " bytes, sha " + sha + ")"
                : "  falta: POST " + name);
        put(cmdName, "done:" + when + ":" + sha, a, log);
        sp.edit().putString("cmd_seen", cmd).putString("cmd_last_out", name)
                .putString("cmd_last_sha", sha).apply();
        return true;
    }

    /**
     * "upload:<caminho>" — sobe o arquivo pelo mesmo POST do tar (partes de
     * 8 MB, commit) com x-caixa-name = basename. Linha para o CAIXA-OUT.
     */
    private static String upload(String caminho, Activity a, Log log) {
        if (caminho.isEmpty()) {
            return "  falta: upload: sem caminho\n";
        }
        File f = new File(caminho);
        if (!f.isFile()) {
            return "  falta: upload " + caminho + " (não é arquivo)\n";
        }
        String name = f.getName();
        android.util.Log.i("caixa", "poll: upload " + caminho + " -> " + name + " (" + f.length() + " bytes)");
        String[] res = Upload.toHabeas(f, name, a, s -> {
            log.line("  " + s);
            android.util.Log.i("caixa", "upload: " + s);
        });
        if (res == null) {
            return "  falta: upload " + name + " (" + f.length() + " bytes)\n";
        }
        return "  ok: " + name + " (" + f.length() + " bytes) -> " + res[1] + "\n";
    }

    /** "done:<ts>:<sha>" -> sha; "" se não é ack com sha. */
    static String ackSha(String cmd) {
        int i = cmd.lastIndexOf(':');
        return i >= 0 && i + 1 < cmd.length() ? cmd.substring(i + 1) : "";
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

    private static String first(String s) {
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i) + " …";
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
