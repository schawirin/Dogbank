package com.dogbank.transaction.pix;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Locale;

/**
 * Antifraude pré-transação da fintech: um score de risco antes de enviar a pacs.008.
 * Regras simples e não bloqueantes na demo (o bloqueio continua nas regras atuais).
 */
@Service
public class AntifraudeService {

    private static final Logger log = LoggerFactory.getLogger(AntifraudeService.class);
    private static final BigDecimal VALOR_ALTO = new BigDecimal("5000");
    private static final ZoneId FUSO = ZoneId.of("America/Sao_Paulo");

    public double avaliarRisco(Long contaOrigem, BigDecimal valor, String bancoDestino) {
        Latencia.entre(15, 40);
        double score = 0.05;
        if (valor != null && valor.compareTo(VALOR_ALTO) > 0) {
            score += 0.30;
        }
        int hora = LocalTime.now(FUSO).getHour();
        if (hora >= 22 || hora < 6) {
            score += 0.15;
        }
        if (bancoDestino != null && !"DOG BANK".equalsIgnoreCase(bancoDestino.trim())) {
            score += 0.05;
        }
        score = Math.min(Math.round(score * 100) / 100.0, 0.99);
        String decisao = score >= 0.8 ? "REVISAO" : "APROVADO";

        Tags.put("antifraude.score", score);
        Tags.put("antifraude.decisao", decisao);
        log.info("🛡️ [ANTIFRAUDE] Score {} ({}) para a conta {}",
                String.format(Locale.ROOT, "%.2f", score), decisao, contaOrigem);
        return score;
    }
}
