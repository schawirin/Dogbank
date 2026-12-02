package com.dogbank.transaction.pix;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** ISPBs fictícios dos participantes da demo (prefixo 999 para não coincidir com instituições reais). */
public final class Ispbs {

    public static final String DOGBANK = "99900001";
    public static final String DESCONHECIDO = "99999999";

    private static final Map<String, String> POR_PARTICIPANTE = new HashMap<>();

    static {
        POR_PARTICIPANTE.put("DOG BANK", "99900001");
        POR_PARTICIPANTE.put("DOGBANK", "99900001");
        POR_PARTICIPANTE.put("BEARBANK", "99900002");
        POR_PARTICIPANTE.put("CATBANK", "99900003");
        POR_PARTICIPANTE.put("BATBANK", "99900004");
        POR_PARTICIPANTE.put("FOXBANK", "99900005");
        POR_PARTICIPANTE.put("WOLFBANK", "99900006");
    }

    private Ispbs() {
    }

    public static String de(String participante) {
        if (participante == null) {
            return DESCONHECIDO;
        }
        String ispb = POR_PARTICIPANTE.get(participante.trim().toUpperCase(Locale.ROOT));
        return ispb != null ? ispb : DESCONHECIDO;
    }
}
