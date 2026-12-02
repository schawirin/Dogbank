package com.dogbank.transaction.pix;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;

/**
 * Limite por transação configurado na fintech. Não bloqueia na demo: os cenários de limite
 * já existentes (R$ 1.000 no Banco Central, acima de R$ 100.000 no SPI) continuam valendo.
 */
@Service
public class LimitesService {

    private static final BigDecimal LIMITE_POR_TRANSACAO = new BigDecimal("200000.00");

    public boolean verificar(Long contaOrigem, BigDecimal valor) {
        Latencia.entre(5, 15);
        boolean dentroDoLimite = valor == null || valor.compareTo(LIMITE_POR_TRANSACAO) <= 0;
        Tags.put("limite.por_transacao", LIMITE_POR_TRANSACAO.doubleValue());
        Tags.put("limite.dentro", dentroDoLimite);
        return dentroDoLimite;
    }
}
