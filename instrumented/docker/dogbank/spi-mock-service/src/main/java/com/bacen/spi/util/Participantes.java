package com.bacen.spi.util;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * ISPBs fictícios dos participantes da demo (prefixo 999 para não coincidir com
 * instituições reais).
 */
public final class Participantes {

    public static final String ISPB_DOGBANK = "99900001";
    public static final String ISPB_DESCONHECIDO = "99999999";

    private static final Map<String, String> ISPB = new HashMap<>();

    static {
        ISPB.put("DOG BANK", "99900001");
        ISPB.put("BEARBANK", "99900002");
        ISPB.put("CATBANK", "99900003");
        ISPB.put("BATBANK", "99900004");
        ISPB.put("FOXBANK", "99900005");
        ISPB.put("WOLFBANK", "99900006");
    }

    private Participantes() {
    }

    /** Nome do participante a partir do ISPB (para o encaminhamento ao recebedor). */
    public static String nome(String ispb) {
        for (Map.Entry<String, String> e : ISPB.entrySet()) {
            if (e.getValue().equals(ispb)) {
                return e.getKey();
            }
        }
        return "PSP-EXTERNO";
    }

    public static String ispb(String participante) {
        if (participante == null) {
            return ISPB_DESCONHECIDO;
        }
        String ispb = ISPB.get(participante.trim().toUpperCase(Locale.ROOT));
        return ispb != null ? ispb : ISPB_DESCONHECIDO;
    }
}
