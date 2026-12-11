package com.figueiroa.caixapreta;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Reverse shell por WebSocket (v1.6): o app conecta
 *   wss://habeas.courses/api/box/shell?role=box&token=…
 * (Pages Function -> Durable Object "caixa") e fica vivo: envia um hello com o
 * status, manda a saída de cada comando que a página /shell digitar
 * ({"t":"cmd","d":…} -> {"t":"out","d":…}) e bate ping a cada 20 s. Se cair,
 * tenta de novo a cada 15 s. Zero dependências: RFC 6455 na mão (frame de
 * texto, máscara, ping/pong, close) e org.json (vem no Android).
 *
 * Protocolo (text frames, JSON):
 *   app -> {t:"hello", role:"box", app, ip, modelo, android, sdk, su, pid}
 *   app -> {t:"out", d:<saída>}          {t:"ping"}
 *   campus -> {t:"cmd", d:<linha>}       {t:"pong"}  {t:"info", d:<texto>}
 *   campus -> {t:"log", d:[<linhas>]}    {t:"error", d:<motivo>}
 */
public final class WsShell {

    public static final String HOST = "habeas.courses";
    public static final int PORT = 443;
    public static final String CAMINHO = "/api/box/shell";
    public static final String SUBPROTOCOLO = "caixa.v1";
    public static final long PING_MS = 20_000L;
    public static final long RETENTATIVA_MS = 15_000L;
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    private static volatile boolean conectado = false;
    private static volatile String desde = "";
    private static final AtomicBoolean RODANDO = new AtomicBoolean(false);

    private WsShell() {
    }

    public static boolean conectado() {
        return conectado;
    }

    /** Uma sessão de reconexão por vez; chama do ShellService (thread própria). */
    public static void rodar(Context ctx) {
        if (!RODANDO.compareAndSet(false, true)) {
            return;
        }
        new Thread(() -> laco(ctx), "caixa-ws").start();
    }

    private static void laco(Context ctx) {
        long espera = RETENTATIVA_MS;
        while (true) {
            try {
                sessao(ctx);
                espera = RETENTATIVA_MS;
            } catch (Exception e) {
                Log.i("caixa", "ws: falhou (" + e + ")");
            }
            conectado = false;
            gravarPrefs(ctx, false);
            try {
                Thread.sleep(espera);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void sessao(Context ctx) throws Exception {
        String token = Upload.token(ctx);
        SSLSocket s = conectar();
        String key = chave();
        String req = "GET " + CAMINHO + "?role=box&token=" + Upload.enc(token) + " HTTP/1.1\r\n"
                + "Host: " + HOST + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "Sec-WebSocket-Protocol: " + SUBPROTOCOLO + "\r\n"
                + "User-Agent: caixa-preta-app\r\n"
                + "X-Caixa-App: " + AppUpdate.versionName(ctx) + "\r\n"
                + "\r\n";
        OutputStream raw = s.getOutputStream();
        raw.write(req.getBytes("UTF-8"));
        raw.flush();
        String head = lerHead(s.getInputStream());
        if (!head.startsWith("HTTP/1.1 101") && !head.startsWith("HTTP/2 101")) {
            s.close();
            throw new IOException("handshake: " + head.split("\r\n")[0]);
        }
        String esperado = aceito(key);
        for (String l : head.split("\r\n")) {
            if (l.toLowerCase().startsWith("sec-websocket-accept:")
                    && !l.substring(l.indexOf(':') + 1).trim().equals(esperado)) {
                s.close();
                throw new IOException("handshake: accept difere");
            }
        }
        Log.i("caixa", "ws: conectado a wss://" + HOST + CAMINHO + " (role=box)");
        conectado = true;
        desde = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        gravarPrefs(ctx, true);

        final InputStream in = s.getInputStream();
        final OutputStream out = s.getOutputStream();
        // Ping a cada 20 s: a borda derruba socket mudo.
        Thread ping = new Thread(() -> {
            while (conectado) {
                try {
                    synchronized (out) {
                        enviar(out, "{\"t\":\"ping\"}");
                    }
                    Thread.sleep(PING_MS);
                } catch (Exception e) {
                    return;
                }
            }
        }, "caixa-ws-ping");
        ping.setDaemon(true);
        ping.start();

        // Hello com o status.
        enviar(out, hello(ctx));
        while (conectado) {
            Frame f = lerFrame(in);
            if (f == null) {
                break;
            }
            if (f.op == 8) {
                Log.i("caixa", "ws: close do servidor");
                break;
            }
            if (f.op == 9) {
                synchronized (out) {
                    frame(out, 0xA, f.data);
                }
                continue;
            }
            if (f.op != 1 && f.op != 2) {
                continue;
            }
            String txt = new String(f.data, "UTF-8");
            tratar(ctx, out, txt);
        }
        conectado = false;
        try {
            s.close();
        } catch (Exception e) {
            // já era
        }
    }

    private static void tratar(Context ctx, OutputStream out, String txt) {
        try {
            JSONObject m = new JSONObject(txt);
            String t = m.optString("t", "");
            String d = m.optString("d", "");
            if ("cmd".equals(t)) {
                Log.i("caixa", "ws: cmd " + d);
                new Thread(() -> {
                    String r = Shell.run(d, null);
                    String body = r == null ? "" : r;
                    if (!body.endsWith("\n")) {
                        body += "\n";
                    }
                    synchronized (out) {
                        try {
                            enviar(out, json("t", "out", "d", body, "rc_cmd", d));
                        } catch (Exception e) {
                            Log.i("caixa", "ws: falta enviar out (" + e + ")");
                        }
                    }
                }, "caixa-ws-cmd").start();
            } else if ("ping".equals(t)) {
                synchronized (out) {
                    enviar(out, "{\"t\":\"pong\"}");
                }
            } else if ("info".equals(t) || "log".equals(t)) {
                Log.i("caixa", "ws: " + (d.isEmpty() ? txt : d));
            } else if ("error".equals(t)) {
                Log.i("caixa", "ws: error " + d);
            } else {
                Log.i("caixa", "ws: msg " + txt.substring(0, Math.min(120, txt.length())));
            }
        } catch (Exception e) {
            Log.i("caixa", "ws: json ruim (" + txt.substring(0, Math.min(120, txt.length())) + ")");
        }
    }

    // ---------- handshake e frames ----------

    private static SSLSocket conectar() throws Exception {
        SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket s = (SSLSocket) f.createSocket();
        s.connect(new InetSocketAddress(HOST, PORT), 20000);
        try {
            SSLParameters p = s.getSSLParameters();
            List<javax.net.ssl.SNIServerName> sni = new ArrayList<>();
            sni.add(new javax.net.ssl.SNIHostName(HOST));
            p.setServerNames(sni);
            s.setSSLParameters(p);
        } catch (Throwable t) {
            // SNI é API 24+; sem ele a borda ainda responde com o cert padrão.
        }
        s.startHandshake();
        return s;
    }

    private static String chave() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        return android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
    }

    private static String aceito(String key) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest((key + GUID).getBytes("UTF-8"));
            return android.util.Base64.encodeToString(d, android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    /** Lê até a linha vazia do handshake. */
    private static String lerHead(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int b;
        int fim = 0;
        while ((b = in.read()) >= 0) {
            sb.append((char) b);
            if (b == '\n') {
                if (fim >= 1 && sb.charAt(sb.length() - 2) == '\r') {
                    fim++;
                } else {
                    fim = 0;
                }
                if (fim >= 4) {
                    break;
                }
            }
            if (sb.length() > 16384) {
                break;
            }
        }
        return sb.toString();
    }

    static final class Frame {
        final int op;
        final byte[] data;

        Frame(int op, byte[] data) {
            this.op = op;
            this.data = data;
        }
    }

    /** Um frame (server -> client, sem máscara). null no fim. */
    static Frame lerFrame(InputStream in) throws IOException {
        int b0 = in.read();
        int b1 = in.read();
        if (b0 < 0 || b1 < 0) {
            return null;
        }
        int op = b0 & 0x0F;
        boolean masc = (b1 & 0x80) != 0;
        long len = b1 & 0x7F;
        if (len == 126) {
            len = ((long) in.read() << 8) | in.read();
        } else if (len == 127) {
            len = 0;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | in.read();
            }
        }
        byte[] mask = new byte[4];
        if (masc) {
            readFully(in, mask, 4);
        }
        byte[] data = new byte[(int) len];
        readFully(in, data, data.length);
        if (masc) {
            for (int i = 0; i < data.length; i++) {
                data[i] ^= mask[i % 4];
            }
        }
        return new Frame(op, data);
    }

    private static void readFully(InputStream in, byte[] buf, int n) throws IOException {
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) {
                throw new IOException("fim do socket");
            }
            off += r;
        }
    }

    /** Envia um frame de texto (client -> server, mascarado). */
    static void enviar(OutputStream out, String txt) throws IOException {
        frame(out, 0x1, txt.getBytes("UTF-8"));
    }

    static void frame(OutputStream out, int op, byte[] data) throws IOException {
        int n = data.length;
        frameMascarado(out, op, data, n);
    }

    private static void frameMascarado(OutputStream out, int op, byte[] data, int n)
            throws IOException {
        out.write(0x80 | op);
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        if (n < 126) {
            out.write(0x80 | n);
        } else if (n < 65536) {
            out.write(0x80 | 126);
            out.write((n >> 8) & 0xFF);
            out.write(n & 0xFF);
        } else {
            out.write(0x80 | 127);
            for (int i = 3; i >= 0; i--) {
                out.write((n >>> (i * 8)) & 0xFF);
            }
        }
        out.write(mask);
        byte[] m = new byte[n];
        for (int i = 0; i < n; i++) {
            m[i] = (byte) (data[i] ^ mask[i % 4]);
        }
        out.write(m);
        out.flush();
    }

    // ---------- payload ----------

    private static String hello(Context ctx) {
        return json("t", "hello", "role", "box", "app", AppUpdate.versionName(ctx),
                "code", AppUpdate.versionCode(ctx), "ip", Shell.ip(), "modelo", Build.MODEL,
                "android", Build.VERSION.RELEASE, "sdk", Build.VERSION.SDK_INT,
                "su", Shell.isRoot(), "pid", Process.myPid(), "kit", Kit.version(Kit.dir(ctx)));
    }

    /** {"k":"v",…} com String/int/bool. */
    static String json(Object... pares) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i + 1 < pares.length; i += 2) {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append('"').append(pares[i]).append("\":");
            Object v = pares[i + 1];
            if (v instanceof Number || v instanceof Boolean) {
                sb.append(v);
            } else {
                sb.append('"').append(esc(String.valueOf(v))).append('"');
            }
        }
        return sb.append('}').toString();
    }

    private static String esc(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    // ---------- estado ----------

    private static void gravarPrefs(Context ctx, boolean ok) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("caixa", Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = sp.edit()
                    .putString("ws_ok", ok ? "1" : "0")
                    .putString("ws_quando", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()));
            if (ok) {
                ed.putString("ws_conectado_em", desde);
            }
            ed.apply();
        } catch (Exception e) {
            // melhor esforço
        }
    }

    /** Linha para o CAIXA-SHELL.txt e o /status. */
    public static String resumo(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("caixa", Context.MODE_PRIVATE);
        boolean ok = conectado;
        return "ws: wss://" + HOST + CAMINHO + " role=box -> " + (ok ? "conectado" : "desconectado")
                + (ok && !desde.isEmpty() ? " desde " + desde : "")
                + " | quando: " + sp.getString("ws_quando", "-")
                + " | página: https://" + HOST + "/shell";
    }
}
