package com.figueiroa.caixapreta;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.InetAddress;
import android.util.Log;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Roda comando no aparelho: `sh -c` sempre, `su -c` quando há root. O mesmo código serve
 * para a tela, para o terminal do app e para o shell HTTP na porta 2222.
 */
public final class Shell {

    /** Recebe cada linha de saída (stdout e stderr juntos). */
    public interface Out {
        void line(String line);
    }

    /** Teto de saída para uma tela não crescer sem limite. */
    private static final int MAX_CHARS = 400_000;

    private static final String[] SU_PROBES = {"su 0 id", "su -c id", "su id",
            "su 0 sh -c id", "su -c 'id'", "su 0 /system/bin/id"};

    private static volatile Boolean root;

    private Shell() {
    }

    /** O `sh` do sistema: no Android é /system/bin/sh (mksh ou toybox). */
    public static String sh() {
        for (String p : new String[]{"/system/bin/sh", "/sbin/sh", "/system/xbin/sh"}) {
            if (new File(p).canExecute()) {
                return p;
    }
        }
        return "sh";
    }

    /** PATH do sistema: o app não herda o PATH completo do shell. */
    private static String pathEnv() {
        String cur = System.getenv("PATH");
        String base = "/system/bin:/system/xbin:/vendor/bin:/vendor/xbin:/sbin:/usr/sbin:/usr/bin";
        return (cur == null || cur.isEmpty()) ? base : base + ":" + cur;
    }

    /** `su` existe no aparelho? (Amlogic sem root tem o binário e ele falha.) */
    public static boolean suExists() {
        for (String p : new String[]{"/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su"}) {
            if (new File(p).exists()) {
                return true;
            }
        }
        return exec("command -v su", null) != null;
    }

    /** Root confirmado? Testa uma vez e guarda: `su 0 id`, `su -c id`, `su id`. */
    public static boolean isRoot() {
        Boolean r = root;
        if (r != null) {
            return r;
        }
        boolean ok = false;
        for (String probe : SU_PROBES) {
            String out = exec(probe, null);
            Log.i("caixa", "root probe: " + probe + " -> " + (out == null ? "null" : out.trim().replaceAll("\\s+", " ")));
            if (out != null && out.contains("uid=0")) {
                ok = true;
                break;
            }
        }
        Log.i("caixa", "root: " + (ok ? "sim" : "nao"));
        root = ok;
        return ok;
    }

    /** Esquece o resultado do teste de root (o dono pode dar root depois). */
    public static void forgetRoot() {
        root = null;
    }

    /** `sh -c <cmd>`; devolve a saída (stdout+stderr) ou null se não deu para iniciar. */
    public static String exec(String cmd, Out out) {
        return run(new String[]{sh(), "-c", cmd}, out);
    }

    /** Roda com root quando há: `su -c <cmd>`; sem root, `sh -c <cmd>`. */
    public static String run(String cmd, Out out) {
        String[] argv = isRoot() ? new String[]{"su", "-c", cmd} : new String[]{sh(), "-c", cmd};
        return run(argv, out);
    }

    /** Como {@link #run(String, Out)}, mas com o argv pronto (o `su -c` já vem montado). */
    public static String run(String[] argv, Out out) {
        Log.i("caixa", "run: " + argv[0] + " " + (argv.length > 2 ? argv[2] : ""));
        StringBuilder sb = new StringBuilder();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.redirectErrorStream(true);
            pb.environment().put("PATH", pathEnv());
            pb.environment().put("HOME", System.getProperty("user.home", "/data"));
            pb.environment().put("TMPDIR", System.getProperty("java.io.tmpdir", "/data/local/tmp"));
            p = pb.start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                if (sb.length() < MAX_CHARS) {
                    sb.append(line).append('\n');
                }
                if (out != null) {
                    out.line(line);
                }
            }
            int rc = p.waitFor();
            if (rc != 0 && out != null) {
                out.line("(rc=" + rc + ")");
            }
            return sb.toString();
        } catch (Exception e) {
            String msg = "falta: " + argv[0] + " (" + e + ")";
            sb.append(msg).append('\n');
            if (out != null) {
                out.line(msg);
            }
            return sb.toString();
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }

    /** Abre o app com o `monkey` do sistema (o mesmo que o `--app` do kit usa). */
    public static String openApp(String pkg, Out out) {
        String cmd = "monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1";
        String out0 = exec(cmd, out);
        if (out0 == null || out0.contains("No activities found") || out0.contains("NOT FOUND")) {
            return exec("am start -n " + pkg + "/" + pkg + ".MainActivity", out);
        }
        return out0;
    }

    /** IP do aparelho na rede local (o shell HTTP é anunciado com ele). */
    public static String ip() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            List<String> fallback = new ArrayList<>();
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
                        return s;
                    }
                    fallback.add(s);
                }
            }
            Collections.sort(fallback);
            return fallback.isEmpty() ? "127.0.0.1" : fallback.get(0);
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }
}