package com.bacen.spi.util;

/** Valores mágicos que disparam cenários na rede PIX simulada. */
public final class Cenarios {

    /**
     * R$ 150: o PSP recebedor demora para validar a conta. O conector do PSP pagador
     * desiste antes (espera 4 s), mas o SPI liquida mesmo assim e devolve a pacs.002
     * pela fila de retorno, depois que o cliente já viu erro. É o tail span da demo.
     */
    public static final double RECEBEDOR_LENTO = 150.00;

    private Cenarios() {
    }

    public static boolean ehRecebedorLento(double valor) {
        return Math.abs(valor - RECEBEDOR_LENTO) < 0.001;
    }
}
