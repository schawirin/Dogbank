package com.dogbank.transaction.pix;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;

/**
 * Reserva (lock) de saldo enquanto o PIX está no SPI: reservar antes de mandar a pacs.008,
 * confirmar quando o SPI liquida, liberar quando rejeita ou dá timeout. Na demo a reserva
 * fica no Redis só como registro; o débito em si continua no account-service. Falha no
 * Redis nunca derruba o PIX.
 */
@Service
public class ReservaSaldoService {

    private static final Logger log = LoggerFactory.getLogger(ReservaSaldoService.class);
    private static final String PREFIXO = "pix:reserva:";

    @Autowired
    private RedisTemplate<String, String> redisTemplate;

    public void reservar(String endToEndId, Long contaOrigem, BigDecimal valor) {
        Latencia.entre(3, 8);
        try {
            redisTemplate.opsForValue().set(PREFIXO + endToEndId, contaOrigem + ":" + valor, 10, TimeUnit.MINUTES);
        } catch (Exception e) {
            log.warn("⚠️ [SALDO] Não foi possível registrar a reserva do PIX {}: {}", endToEndId, e.getMessage());
        }
        Tags.put("saldo.reserva", "RESERVADO");
    }

    public void confirmar(String endToEndId) {
        Latencia.entre(2, 5);
        apagar(endToEndId);
        Tags.put("saldo.reserva", "CONFIRMADO");
    }

    public void liberar(String endToEndId, String motivo) {
        Latencia.entre(2, 5);
        apagar(endToEndId);
        Tags.put("saldo.reserva", "LIBERADO");
        Tags.put("saldo.reserva.motivo", motivo);
        log.info("🔓 [SALDO] Reserva do PIX {} liberada ({})", endToEndId, motivo);
    }

    private void apagar(String endToEndId) {
        try {
            redisTemplate.delete(PREFIXO + endToEndId);
        } catch (Exception e) {
            log.warn("⚠️ [SALDO] Não foi possível apagar a reserva do PIX {}: {}", endToEndId, e.getMessage());
        }
    }
}
