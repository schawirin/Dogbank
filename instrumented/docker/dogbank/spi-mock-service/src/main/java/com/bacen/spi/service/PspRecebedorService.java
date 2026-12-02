package com.bacen.spi.service;

import com.bacen.spi.util.Cenarios;
import com.bacen.spi.util.Latencia;
import com.bacen.spi.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.UUID;

/**
 * Papel de PSP recebedor (o banco de quem recebe o PIX, por exemplo o WolfBank da
 * Patrícia). Recebe a pacs.008 encaminhada pelo SPI, valida a conta e credita.
 */
@Service
public class PspRecebedorService {

    private static final Logger log = LoggerFactory.getLogger(PspRecebedorService.class);

    private final long atrasoRecebedorLentoMs;

    public PspRecebedorService(@Value("${psp.recebedor.atraso-lento-ms:6000}") long atrasoRecebedorLentoMs) {
        this.atrasoRecebedorLentoMs = atrasoRecebedorLentoMs;
    }

    /** Confere no core bancário do recebedor se a conta de destino existe e aceita crédito. */
    public void validarConta(String endToEndId, String participante, double valor) {
        Tags.put("pix.end_to_end_id", endToEndId);
        Tags.put("psp.recebedor", participante);
        if (Cenarios.ehRecebedorLento(valor)) {
            Tags.put("pix.cenario", "recebedor_lento");
            log.warn("🐢 [PSP RECEBEDOR {}] Core bancário lento para validar a conta: {} ms (E2E {})",
                    participante, atrasoRecebedorLentoMs, endToEndId);
            Latencia.dormir(atrasoRecebedorLentoMs);
        } else {
            Latencia.entre(15, 40);
        }
    }

    /** Lança o crédito na conta do recebedor e devolve o identificador do lançamento. */
    public String creditar(String endToEndId, String participante, double valor) {
        Latencia.entre(10, 25);
        String lancamento = "CRED-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        Tags.put("psp.lancamento", lancamento);
        log.info("💰 [PSP RECEBEDOR {}] Crédito de R$ {} lançado ({}), E2E {}",
                participante, valor, lancamento, endToEndId);
        return lancamento;
    }
}
