package com.figueiroa.caixapreta;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.os.Process;
import android.text.ClipboardManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.NetworkInterface;
import java.net.InetAddress;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;

/**
 * Sinal de vida: ao abrir e a cada 5 min, POST do status para
 * https://habeas.courses/api/box/upload como CAIXA-STATUS-<hostname ou ip>.json
 * (corpo JSON único, <8 KB). Assim a casa vê a caixa mesmo fora da LAN dela.
 * Falha do POST vira linha no log da tela (sem crash).
 */
public final class Beacon {

    public static final long INTERVAL_MS = 5 * 60 * 1000L;
    private static final String TAG = "CAIXA-STATUS";

    private Beacon() {
    }

    /** JSON do status (o mesmo que o "Copiar status" copia e o POST manda). */
    public static String json(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("caixa", Activity.MODE_PRIVATE);
        String kit = Kit.version(Kit.dir(ctx));
        String shellFile = ShellService.shellFilePath(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        sb.append("\"ts\":\"").append(new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ")
                .format(new Date())).append("\",");
        sb.append("\"nome\":\"").append(esc(name(ctx))).append("\",");
        sb.append("\"modelo\":\"").append(esc(Build.MANUFACTURER)).append(" ")
                .append(esc(Build.MODEL)).append("\",");
        sb.append("\"fingerprint\":\"").append(esc(Build.FINGERPRINT)).append("\",");
        sb.append("\"android\":\"").append(esc(Build.VERSION.RELEASE)).append("\",");
        sb.append("\"sdk\":").append(Build.VERSION.SDK_INT).append(',');
        sb.append("\"su\":").append(Shell.isRoot()).append(',');
        sb.append("\"su_existe\":").append(Shell.suExists()).append(',');
        sb.append("\"ws\":").append(WsShell.conectado()).append(',');
        sb.append("\"update\":\"").append(esc(sp.getString("update_code", "") + "/"
                + sp.getString("update_resultado", ""))).append("\",");
        sb.append("\"ips\":[");
        for (String ip : ips()) {
            sb.append('"').append(esc(ip)).append("\",");
        }
        if (sb.charAt(sb.length() - 1) == ',') {
            sb.setLength(sb.length() - 1);
        }
        sb.append("],");
        sb.append("\"pid_app\":").append(Process.myPid()).append(',');
        sb.append("\"kit\":\"").append(esc(kit)).append("\",");
        sb.append("\"app\":\"").append(esc(AppUpdate.versionName(ctx))).append("\",");
        sb.append("\"ultima_coleta\":\"").append(esc(sp.getString("ultima_coleta", ""))).append("\",");
        sb.append("\"shell_file\":\"").append(esc(shellFile)).append("\",");
        sb.append("\"permissoes\":{");
        sb.append("\"leitura\":").append(perm(ctx, "android.permission.READ_EXTERNAL_STORAGE"))
                .append(',');
        sb.append("\"escrita\":").append(perm(ctx, "android.permission.WRITE_EXTERNAL_STORAGE"))
                .append(',');
        sb.append("\"todos_arquivos\":").append(allFiles(ctx)).append(',');
        sb.append("\"raiz_visivel\":").append(raizVisivel()).append(',');
        sb.append("\"estado\":\"").append(esc(permEstado(ctx))).append("\"");
        sb.append("},");
        sb.append("\"coleta_rods\":").append(flag(sp, "coleta_rods")).append(',');
        sb.append("\"ultimo_envio\":\"").append(esc(sp.getString("upload_nome", ""))).append("\"");
        sb.append('}');
        return sb.toString();
    }

    /** Nome do arquivo no habeas: CAIXA-STATUS-<hostname ou ip>.json. */
    public static String name(Context ctx) {
        // IP sanitizado é estável (o hostname do emulador é "localhost" em todo
        // aparelho igual); o hostname entra só se não houver IP.
        String host = safe(Shell.ip().replace(':', '_').replace('.', '_'));
        if (host.isEmpty()) {
            try {
                host = safe(java.net.InetAddress.getLocalHost().getHostName());
            } catch (Exception e) {
                // sem hostname
            }
        }
        if (host.isEmpty()) {
            host = "caixa";
        }
        return TAG + "-" + host + ".json";
    }

    public interface Result {
        void line(String s);
    }

    /** Um POST. true se o habeas respondeu ok. */
    public static boolean send(Context ctx, Result r) {
        String name = name(ctx);
        String token = Upload.token(ctx);
        String body;
        Log.i("caixa", "beacon: POST " + name + " -> " + Upload.HC_BASE + "/api/box/upload");
        try {
            body = json(ctx);
            Log.i("caixa", "beacon: json pronto (" + body.length() + " bytes)");
        } catch (Exception e) {
            if (r != null) {
                r.line("beacon: falhou ao montar o status (" + e + ")");
            }
            return false;
        }
        try {
            HttpURLConnection c = (HttpURLConnection) new java.net.URL(
                    Upload.HC_BASE + "/api/box/upload").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setRequestProperty("x-caixa-token", token);
            c.setRequestProperty("x-caixa-name", name);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] data = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(data.length);
            OutputStream o = c.getOutputStream();
            o.write(data);
            o.close();
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            String resp = read(in);
            c.disconnect();
            Log.i("caixa", "beacon: HTTP " + code + " " + trim(resp));
            if (code >= 200 && code < 300) {
                if (r != null) {
                    r.line("beacon: ok " + name + " (" + data.length + " bytes)");
                }
                return true;
            }
            if (viaShell(ctx, name, body, token)) {
                return true;
            }
            if (r != null) {
                r.line("beacon: falta " + name + " (HTTP " + code + " " + trim(resp) + ")");
            }
            return false;
        } catch (Exception e) {
            Log.e("caixa", "beacon: excecao " + name, e);
            if (r != null) {
                r.line("beacon: falta " + name + " (" + e + ")");
            }
            return false;
        }
    }

    /** Copia o JSON do status para a área de transferência. Devolve o texto. */
    public static String copy(Activity a) {
        String s = json(a);
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setText(s);
        } catch (Exception e) {
            // sem clipboard
        }
        return s;
    }

    /** Reserva: o aparelho tem curl? Sobe o mesmo corpo por shell. */
    private static boolean viaShell(Context ctx, String name, String body, String token) {
        File tmp = new File(ctx.getCacheDir(), name);
        try {
            java.io.FileOutputStream o = new java.io.FileOutputStream(tmp);
            o.write(body.getBytes("UTF-8"));
            o.close();
        } catch (Exception e) {
            return false;
        }
        String[] cmds = {
                "curl -s -X POST -H \"x-caixa-token: " + token + "\" -H \"x-caixa-name: "
                        + name + "\" --data-binary @" + tmp.getAbsolutePath() + " "
                        + Upload.HC_BASE + "/api/box/upload",
                "wget -q -O - --post-file=" + tmp.getAbsolutePath()
                        + " --header=\"x-caixa-token: " + token + "\" --header=\"x-caixa-name: "
                        + name + "\" " + Upload.HC_BASE + "/api/box/upload"};
        for (String cmd : cmds) {
            String out = Shell.exec(cmd, null);
            if (out != null && out.contains("\"ok\":true")) {
                Log.i("caixa", "beacon: ok via shell (" + name + ")");
                return true;
            }
        }
        return false;
    }

    // ---------- estado das permissões ----------

    private static boolean perm(Context ctx, String p) {
        try {
            return ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Exception e) {
            return true; // API <23: concedida na instalação
        }
    }

    public static boolean allFiles(Context ctx) {
        if (Build.VERSION.SDK_INT < 30) {
            return true;
        }
        try {
            return Environment.isExternalStorageManager();
        } catch (Exception e) {
            return false;
        }
    }

    /** A raiz real (/storage/emulated/0) está visível para o app? */
    public static boolean raizVisivel() {
        File root = raiz();
        File[] ls = root.listFiles();
        if (ls != null && ls.length > 0) {
            return true;
        }
        // listFiles vazio pode ser só permissão de leitura: cria um arquivo
        // (EACCES vira false sem lançar) — escrever também vale.
        File probe = new File(root, ".caixa-leitura-test");
        boolean criado = false;
        try {
            criado = probe.createNewFile();
        } catch (Exception e) {
            criado = false;
        }
        if (criado) {
            probe.delete();
            return true;
        }
        return root.canWrite();
    }

    public static File raiz() {
        return Environment.getExternalStorageDirectory();
    }

    /** Linha curta do estado: "leitura:ok escrita:ok raiz:ok" etc. */
    public static String permEstado(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("leitura:").append(perm(ctx, "android.permission.READ_EXTERNAL_STORAGE") ? "ok" : "nao");
        sb.append(" escrita:").append(perm(ctx, "android.permission.WRITE_EXTERNAL_STORAGE") ? "ok" : "nao");
        sb.append(" todos_arquivos:").append(allFiles(ctx) ? "ok" : "nao");
        sb.append(" raiz:").append(raizVisivel() ? "ok" : "nao");
        return sb.toString();
    }

    // ---------- util ----------

    /** IPs IPv4 do aparelho (os de rede local primeiro). */
    public static List<String> ips() {
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            for (Enumeration<NetworkInterface> i = ifs; i != null && i.hasMoreElements();) {
                NetworkInterface ni = i.nextElement();
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                for (Enumeration<InetAddress> a = ni.getInetAddresses(); a.hasMoreElements();) {
                    InetAddress ad = a.nextElement();
                    if (ad.isLoopbackAddress() || ad instanceof java.net.Inet6Address) {
                        continue;
                    }
                    String s = ad.getHostAddress();
                    if (s.startsWith("127.")) {
                        continue;
                    }
                    if (s.startsWith("10.") || s.startsWith("192.168.") || s.startsWith("172.")) {
                        out.add(0, s);
                    } else {
                        out.add(s);
                    }
                }
            }
            if (out.isEmpty()) {
                out.add(Shell.ip());
            }
        } catch (Exception e) {
            out.add(Shell.ip());
        }
        Collections.sort(out);
        return out;
    }

    /** Só letras, números, ponto e hífen (nome de arquivo no habeas). */
    private static String safe(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (char c : s.toLowerCase().toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '-') {
                sb.append(c);
            }
        }
        return sb.toString();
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

    /** Preferência como 0/1 (boa como String ou Boolean). */
    static int flag(SharedPreferences sp, String k) {
        try {
            Object o = sp.getAll().get(k);
            if (o instanceof Boolean) {
                return (Boolean) o ? 1 : 0;
            }
            return "1".equals(o) ? 1 : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String trim(String s) {
        if (s == null) {
            return "";
        }
        s = s.trim().replace("\n", " ");
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ").replace("\t", " ");
    }
}