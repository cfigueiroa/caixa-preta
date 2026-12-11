package com.figueiroa.caixapreta;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * Acesso remoto: servidor HTTP na porta 2222, viva junto com o app.
 *   GET /exec?cmd=<urlencoded>  roda sh -c (su -c quando há root) e devolve a saída
 *   GET /status                 JSON com su, IP, modelo, Android, versão do kit, permissões
 *   GET /upload-link            nome e link do último envio
 *   GET /beacon                 o JSON do sinal de vida (o que vai para o habeas)
 * Ao subir grava CAIXA-SHELL.txt em /storage/emulated/0 (e na pasta do app como
 * reserva) com data, ip:porta e PID; o /status é salvo em CAIXA-STATUS.json junto.
 */
public class ShellService extends Service {

    public static final int PORT = 2222;
    public static volatile boolean running = false;

    private volatile boolean stop = false;
    private volatile ServerSocket ss;
    private Thread t;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        foreground();
        if (t == null) {
            t = new Thread(new Runnable() {
                @Override
                public void run() {
                    serve();
                }
            }, "caixa-shell");
            t.setDaemon(true);
            t.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stop = true;
        try {
            if (ss != null) {
                ss.close();
            }
        } catch (Exception e) {
            // já era
        }
        super.onDestroy();
    }

    private void foreground() {
        String id = "shell";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    id, "Caixa preta shell", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, id)
                : new Notification.Builder(this);
        Notification n = b.setContentTitle("Caixa preta")
                .setContentText("Shell HTTP na porta " + PORT)
                .setSmallIcon(R.drawable.ic_launcher)
                .build();
        startForeground(1, n);
    }

    private void serve() {
        running = true;
        Log.i("caixa", "shell: subindo na porta " + PORT);
        ServerSocket server = null;
        try {
            server = new ServerSocket(PORT);
            ss = server;
            writeShellFile();
            Log.i("caixa", "shell: CAIXA-SHELL.txt gravado em " + shellFilePath(this));
            while (!stop) {
                Socket s = server.accept();
                handle(s);
            }
        } catch (Exception e) {
            Log.e("caixa", "shell: falhou", e);
        } finally {
            Log.i("caixa", "shell: thread terminou");
            running = false;
            try {
                if (server != null) {
                    server.close();
                }
            } catch (Exception e) {
                // ignora
            }
        }
    }

    private void handle(Socket s) {
        String type = "text/plain; charset=utf-8";
        String body;
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(s.getInputStream(), "UTF-8"));
            String line = r.readLine();
            String path = "";
            String query = "";
            if (line != null) {
                String[] parts = line.split(" ");
                if (parts.length >= 2) {
                    int q = parts[1].indexOf('?');
                    if (q >= 0) {
                        path = parts[1].substring(0, q);
                        query = parts[1].substring(q + 1);
                    } else {
                        path = parts[1];
                    }
                }
            }
            String h;
            while ((h = r.readLine()) != null && !h.isEmpty()) {
                // drena cabeçalhos
            }
            if (path.equals("/exec")) {
                String cmd = param(query, "cmd");
                body = Shell.run(cmd == null || cmd.isEmpty() ? "id" : cmd, null);
            } else if (path.equals("/status")) {
                type = "application/json; charset=utf-8";
                body = statusJson();
            } else if (path.equals("/upload-link")) {
                type = "application/json; charset=utf-8";
                body = uploadLinkJson();
            } else if (path.equals("/beacon")) {
                type = "application/json; charset=utf-8";
                body = Beacon.json(this);
            } else {
                body = "caixa-preta shell (porta " + PORT + ")\n"
                        + "GET /exec?cmd=<cmd>\n"
                        + "GET /status\n"
                        + "GET /upload-link\n"
                        + "GET /beacon\n";
            }
            byte[] bb = body == null ? new byte[0] : body.getBytes("UTF-8");
            String head = "HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nContent-Length: "
                    + bb.length + "\r\nConnection: close\r\n\r\n";
            OutputStream o = s.getOutputStream();
            o.write(head.getBytes("UTF-8"));
            o.write(bb);
            o.flush();
        } catch (Exception e) {
            // conexão morreu no meio
        } finally {
            try {
                s.close();
            } catch (Exception e) {
                // ignora
            }
        }
    }

    private String statusJson() {
        return statusJson(this);
    }

    /** O mesmo JSON do /status, para qualquer código (o Beacon reaproveita os campos). */
    static String statusJson(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("caixa", MODE_PRIVATE);
        String kit = Kit.version(Kit.dir(ctx));
        String last = sp.getString("ultima_coleta", "");
        String upName = sp.getString("upload_nome", "");
        String upUrl = sp.getString("upload_url", "");
        String upDest = sp.getString("upload_destino", "");
        String ip = Shell.ip();
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        sb.append("\"su\":").append(Shell.isRoot()).append(',');
        sb.append("\"su_existe\":").append(Shell.suExists()).append(',');
        sb.append("\"ip\":\"").append(esc(ip)).append("\",");
        sb.append("\"iface\":\"").append(esc(mainIface())).append("\",");
        sb.append("\"modelo\":\"").append(esc(Build.MODEL)).append("\",");
        sb.append("\"android\":\"").append(esc(Build.VERSION.RELEASE)).append("\",");
        sb.append("\"sdk\":").append(Build.VERSION.SDK_INT).append(',');
        sb.append("\"kit\":\"").append(esc(kit)).append("\",");
        sb.append("\"ultima_coleta\":\"").append(esc(last)).append("\",");
        sb.append("\"ultimo_envio\":{");
        sb.append("\"nome\":\"").append(esc(upName)).append("\",");
        sb.append("\"url\":\"").append(esc(upUrl)).append("\",");
        sb.append("\"destino\":\"").append(esc(upDest)).append("\"");
        sb.append("},");
        sb.append("\"shell\":\"").append(esc(ip)).append(':').append(PORT).append("\",");
        sb.append("\"shell_file\":\"").append(esc(shellFilePath(ctx))).append("\",");
        sb.append("\"pid\":").append(Process.myPid()).append(',');
        sb.append("\"permissoes\":\"").append(esc(Beacon.permEstado(ctx))).append("\",");
        sb.append("\"coleta_rods\":").append(Beacon.flag(sp, "coleta_rods"));
        sb.append('}');
        return sb.toString();
    }

    private String uploadLinkJson() {
        SharedPreferences sp = getSharedPreferences("caixa", MODE_PRIVATE);
        String now = sp.getString("upload_quando", "");
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        sb.append("\"nome\":\"").append(esc(sp.getString("upload_nome", ""))).append("\",");
        sb.append("\"url\":\"").append(esc(sp.getString("upload_url", ""))).append("\",");
        sb.append("\"destino\":\"").append(esc(sp.getString("upload_destino", ""))).append("\",");
        sb.append("\"quando\":\"").append(esc(now)).append("\"");
        sb.append('}');
        return sb.toString();
    }

    /** eth0 se existir, senão wlan0, senão "". */
    static String mainIface() {
        for (String i : new String[]{"eth0", "wlan0", "swlan0"}) {
            if (new File("/sys/class/net/" + i).exists()) {
                return i;
            }
        }
        return "";
    }

    /**
     * CAIXA-SHELL.txt sempre: /storage/emulated/0 primeiro; se a pasta não der
     * escrever (API 30+ sem permissão), a pasta do app (reserva). Só escolhe o
     * caminho — quem escreve é writeShellFile(), para não sobrescrever o
     * arquivo com o "probe" a cada chamada.
     */
    public static String shellFilePath(Context ctx) {
        String cached = shellFile;
        if (cached != null) {
            return cached;
        }
        File[] alvos = new File[]{
                new File("/storage/emulated/0"),
                Environment.getExternalStorageDirectory(),
                ctx.getFilesDir()};
        File ok = alvos[alvos.length - 1];
        for (File d : alvos) {
            if (d.isDirectory() && d.canWrite()) {
                ok = d;
                break;
            }
        }
        shellFile = new File(ok, "CAIXA-SHELL.txt").getAbsolutePath();
        return shellFile;
    }

    private static volatile String shellFile;

    /** Grava CAIXA-SHELL.txt e CAIXA-STATUS.json na raiz e na pasta do app. */
    private void writeShellFile() {
        Log.i("caixa", "shell: writeShellFile");
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
        String txt = "Caixa preta — shell HTTP\n"
                + "data: " + when + "\n"
                + "endereco: " + Shell.ip() + ":" + PORT + "\n"
                + "pid: " + Process.myPid() + "\n"
                + "kit: v" + Kit.version(Kit.dir(this)) + "\n"
                + "permissoes: " + Beacon.permEstado(this) + "\n"
                + "status: " + Beacon.json(this) + "\n";
        // Raiz primeiro; se a escrita não pegar (FUSE demora a propagar), reserva.
        File raizTxt = new File("/storage/emulated/0/CAIXA-SHELL.txt");
        File reservaTxt = new File(getFilesDir(), "CAIXA-SHELL.txt");
        put(raizTxt, txt);
        if (!completo(raizTxt, txt.length())) {
            put(reservaTxt, txt);
        }
        File raizJson = new File("/storage/emulated/0/CAIXA-STATUS.json");
        String json = statusJson();
        put(raizJson, json);
        if (!completo(raizJson, json.length())) {
            put(new File(getFilesDir(), "CAIXA-STATUS.json"), json);
        }
        Log.i("caixa", "shell: writeShellFile fim: raiz=" + raizTxt.length()
                + " reserva=" + reservaTxt.length());
    }

    /** O arquivo tem o tamanho esperado? */
    private static boolean completo(File f, int len) {
        return f.isFile() && f.length() >= len;
    }

    private static void put(File f, String txt) {
        put(f.getAbsolutePath(), txt);
    }

    private static void put(String caminho, String txt) {
        File f = new File(caminho);
        try {
            f.getParentFile().mkdirs();
            FileOutputStream o = new FileOutputStream(f);
            o.write(txt.getBytes("UTF-8"));
            o.flush();
            o.getFD().sync();
            o.close();
            Log.i("caixa", "put: " + caminho + " " + txt.length() + " -> " + f.length());
        } catch (Exception e) {
            Log.e("caixa", "put: falhou " + caminho + " (" + e + ") len=" + txt.length());
        }
    }

    private static String param(String query, String key) {
        if (query == null) {
            return null;
        }
        for (String kv : query.split("&")) {
            int e = kv.indexOf('=');
            if (e > 0 && kv.substring(0, e).equals(key)) {
                try {
                    return URLDecoder.decode(kv.substring(e + 1), "UTF-8");
                } catch (Exception ex) {
                    return kv.substring(e + 1);
                }
            }
        }
        return null;
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", " ").replace("\r", " ");
    }
}