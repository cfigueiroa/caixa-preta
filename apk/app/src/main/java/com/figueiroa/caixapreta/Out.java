package com.figueiroa.caixapreta;

import android.content.Context;
import android.os.StatFs;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Onde a coleta escreve (v1.6) e de onde vem o token do habeas.
 *
 * Na caixa real o /data está com 99% cheio e o FUSE de /storage/emulated dá
 * "no space left" — e o tar saía com 0 bytes; o cartão tem GB livres mas é
 * root:everybody 755 (o app sem root não escreve; com root escreve). A
 * escolha, por espaço livre (StatFs) e gravabilidade:
 *   1. todos os candidatos com MAIS espaço livre primeiro:
 *      /storage/<vol>/CAIXA (cada volume montado em /storage),
 *      /storage/emulated/0/CAIXA, /data/local/tmp, filesDir/CAIXA;
 *   2. gravável: o probe Java (EACCES vira false); sem root, o probe `su -c`
 *      quando há root (o cartão 755 root entra aqui);
 *   3. filesDir é o último recurso (sempre funciona).
 * Quem chama (MainActivity.coletar) loga cada candidato com o espaço livre e,
 * se o tar sair vazio, cai para o próximo.
 *
 * Token do habeas: caixa-token.txt na raiz gravável (/storage/emulated/0) ->
 * env CAIXA_TOKEN -> default novo (o campus aceita os dois; o token antigo
 * c556…7b460 segue valendo).
 */
public final class Out {

    /** Espaço livre desejável (200 MB); abaixo disso o candidato vai por último. */
    public static final long MIN_LIVRE = 200L * 1024 * 1024;

    /** Token novo do habeas (default; o campus aceita também o antigo). */
    public static final String HC_TOKEN = "0a0282c24e7607b4228fd839358734b9";

    private Out() {
    }

    /**
     * Candidatos de saída, mais espaço livre primeiro (StatFs do volume; sem
     * existir, do ancestral). Sem mkdirs — isso é do {@link #pick}.
     */
    public static List<File> candidatos(Context ctx) {
        List<File> out = new ArrayList<>();
        add(out, new File("/storage/emulated/0/CAIXA"));
        File[] ls = new File("/storage").listFiles();
        if (ls != null) {
            for (File f : ls) {
                if (!f.isDirectory() || f.getName().startsWith("emulated")) {
                    continue;
                }
                add(out, new File(f, "CAIXA"));
                add(out, f);
            }
        }
        add(out, new File("/data/local/tmp"));
        add(out, new File(ctx.getFilesDir(), "CAIXA"));
        out.sort((a, b) -> Long.compare(livre(b), livre(a)));
        return out;
    }

    private static void add(List<File> out, File f) {
        if (!out.contains(f)) {
            out.add(f);
        }
    }

    /** Livre do volume do dir (do ancestral que existir); 0 se não deu. */
    public static long livre(File d) {
        File x = d;
        while (x != null && !x.exists()) {
            x = x.getParentFile();
        }
        return x == null ? 0 : stat(x)[0];
    }

    /** O 1º candidato gravável (com mkdirs); filesDir é o último recurso. */
    public static File pick(Context ctx) {
        List<File> c = candidatos(ctx);
        for (File f : c) {
            if ((f.isDirectory() || f.mkdirs()) && escrevivel(f)) {
                return f;
            }
        }
        File mine = ctx.getFilesDir();
        mine.mkdirs();
        return mine;
    }

    /** {livre, total} em bytes via StatFs; {0, 0} se não deu. */
    public static long[] stat(File d) {
        try {
            StatFs sf = new StatFs(d.getAbsolutePath());
            long bs = sf.getBlockSizeLong();
            return new long[]{sf.getAvailableBlocksLong() * bs, sf.getBlockCountLong() * bs};
        } catch (Throwable t) {
            return new long[]{0, 0};
        }
    }

    /** "livre=XMB total=YMB" para o log. */
    public static String statTxt(File d) {
        long[] st = stat(d);
        return "livre=" + mb(st[0]) + " total=" + mb(st[1]);
    }

    private static String mb(long b) {
        return (b / (1024 * 1024)) + "MB";
    }

    /**
     * Dá para criar arquivo neste dir? Probe Java primeiro (EACCES vira
     * false); com root, o probe `su -c touch` — é assim que o cartão
     * root:everybody 755 entra como destino.
     */
    public static boolean escrevivel(File d) {
        if (d == null || (!d.isDirectory() && !d.exists())) {
            return false;
        }
        File probe = new File(d, ".caixa-write-test");
        try {
            boolean ok = probe.createNewFile();
            probe.delete();
            if (ok) {
                return true;
            }
        } catch (Exception e) {
            // tenta com root
        }
        if (!Shell.isRoot()) {
            return false;
        }
        String r = Shell.run("touch '" + d.getAbsolutePath() + "/.caixa-write-test'"
                + " && rm -f '" + d.getAbsolutePath() + "/.caixa-write-test'"
                + " && echo OK", null);
        return r != null && r.contains("OK");
    }

    /**
     * Token do habeas (ordem da casa): caixa-token.txt na raiz gravável
     * (/storage/emulated/0) -> env CAIXA_TOKEN -> default.
     */
    public static String token(Context ctx) {
        String t = le(new File(Beacon.raiz(), "caixa-token.txt"));
        if (t != null) {
            Log.i("caixa", "token: " + Beacon.raiz() + "/caixa-token.txt");
            return t;
        }
        String env = System.getenv("CAIXA_TOKEN");
        if (env != null && !env.trim().isEmpty()) {
            Log.i("caixa", "token: env CAIXA_TOKEN");
            return env.trim();
        }
        return HC_TOKEN;
    }

    private static String le(File f) {
        try {
            if (!f.isFile()) {
                return null;
            }
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[256];
            int n = in.read(buf);
            in.close();
            if (n > 0) {
                String s = new String(buf, 0, n).trim();
                return s.isEmpty() ? null : s;
            }
        } catch (Exception e) {
            // tenta o próximo
        }
        return null;
    }
}
