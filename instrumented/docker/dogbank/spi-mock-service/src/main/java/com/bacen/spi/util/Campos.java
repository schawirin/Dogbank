package com.bacen.spi.util;

/** Leitura tolerante de campos vindos em JSON (Map) nas mensagens simuladas. */
public final class Campos {

    private Campos() {
    }

    public static String texto(Object valor, String padrao) {
        if (valor == null) {
            return padrao;
        }
        String texto = String.valueOf(valor).trim();
        return texto.isEmpty() ? padrao : texto;
    }

    public static double numero(Object valor) {
        if (valor instanceof Number) {
            return ((Number) valor).doubleValue();
        }
        if (valor != null) {
            try {
                return Double.parseDouble(String.valueOf(valor).trim());
            } catch (NumberFormatException ignorado) {
                return 0.0;
            }
        }
        return 0.0;
    }
}
