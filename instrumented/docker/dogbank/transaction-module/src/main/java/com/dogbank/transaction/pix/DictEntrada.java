package com.dogbank.transaction.pix;

/** Resultado da resolução da chave do recebedor no DICT (via dict-service). */
public class DictEntrada {

    private final String participante;
    private final String ispb;
    private final String fonte;
    private final String endToEndId;
    private final String titular;

    public DictEntrada(String participante, String ispb, String fonte, String endToEndId, String titular) {
        this.participante = participante;
        this.ispb = ispb;
        this.fonte = fonte;
        this.endToEndId = endToEndId;
        this.titular = titular;
    }

    public String getParticipante() {
        return participante;
    }

    public String getIspb() {
        return ispb;
    }

    public String getFonte() {
        return fonte;
    }

    /** EndToEndId gerado na consulta ao DICT; é o mesmo do pagamento. */
    public String getEndToEndId() {
        return endToEndId;
    }

    public String getTitular() {
        return titular;
    }
}
