package com.figueiroa.caixapreta;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Locale;

/**
 * Canal do fio remoto (v1.7): cada aparelho lê o próprio CAIXA-CMD.
 *
 * A TVBox real (Htv-6H) é a fonte autoritativa e continua em CAIXA-CMD.txt /
 * CAIXA-OUT-<ts>.txt, sem mudança nenhuma. O emulador da casa (AVD, qemu) lia
 * o mesmo CAIXA-CMD.txt e respondia pela caixa: corrida e timeline suja. Agora
 * ele vai para CAIXA-CMD-emu.txt / CAIXA-OUT-emu-<ts>.txt.
 *
 * Preferência "canal" (SharedPreferences "caixa") força outro canal; "" ou
 * "caixa" = canal principal.
 */
public final class Canal {

    public static final String PRINCIPAL = "caixa";
    public static final String EMULADOR = "emu";

    private Canal() {
    }

    /** "caixa" (TVBox real) ou "emu" (AVD); a preferência "canal" manda. */
    public static String nome(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("caixa", Context.MODE_PRIVATE);
            String forcado = sp.getString("canal", "").trim().toLowerCase(Locale.ROOT);
            if (forcado.matches("[a-z0-9]{1,16}")) {
                return forcado;
            }
        } catch (Exception e) {
            // segue para a detecção
        }
        return emulador() ? EMULADOR : PRINCIPAL;
    }

    /** CAIXA-CMD.txt no canal principal; CAIXA-CMD-<canal>.txt nos outros. */
    public static String cmd(Context ctx) {
        String c = nome(ctx);
        return PRINCIPAL.equals(c) ? "CAIXA-CMD.txt" : "CAIXA-CMD-" + c + ".txt";
    }

    /** Prefixo da saída: CAIXA-OUT- (principal) ou CAIXA-OUT-<canal>-. */
    public static String outPrefixo(Context ctx) {
        String c = nome(ctx);
        return PRINCIPAL.equals(c) ? "CAIXA-OUT-" : "CAIXA-OUT-" + c + "-";
    }

    private static volatile Boolean emu;

    /** AVD/qemu (resultado guardado: o poll roda a cada 2 s). */
    public static boolean emulador() {
        Boolean e = emu;
        if (e == null) {
            e = detecta();
            emu = e;
        }
        return e;
    }

    /** ro.kernel.qemu=1 ou hardware goldfish/ranchu ou produto sdk_*. */
    private static boolean detecta() {
        if ("1".equals(prop("ro.kernel.qemu")) || "1".equals(prop("ro.boot.qemu"))) {
            return true;
        }
        String hw = low(Build.HARDWARE);
        String prod = low(Build.PRODUCT);
        String fp = low(Build.FINGERPRINT);
        return hw.contains("goldfish") || hw.contains("ranchu")
                || prod.startsWith("sdk_") || prod.contains("emulator")
                || fp.startsWith("generic") || fp.contains("/sdk_gphone");
    }

    private static String low(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }

    private static String prop(String nome) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[] {"getprop", nome});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String v = r.readLine();
            r.close();
            return v == null ? "" : v.trim();
        } catch (Exception e) {
            return "";
        } finally {
            if (p != null) {
                p.destroy();
            }
        }
    }
}
