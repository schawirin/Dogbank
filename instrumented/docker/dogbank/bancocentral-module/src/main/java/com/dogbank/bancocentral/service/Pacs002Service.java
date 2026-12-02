package com.dogbank.bancocentral.service;

import com.dogbank.bancocentral.util.Latencia;
import com.dogbank.bancocentral.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Fila de retorno da RSFN no conector da fintech: recebe as pacs.002 que chegam fora da
 * chamada síncrona e compara com o que o DogBank já respondeu ao cliente. Se o SPI
 * liquidou um PIX que aqui terminou em timeout, há divergência: o cliente viu erro,
 * mas o dinheiro saiu.
 */
@Service
public class Pacs002Service {

    private static final Logger log = LoggerFactory.getLogger(Pacs002Service.class);
    private static final int MAX_REGISTROS = 5000;

    private final Map<String, String> statusLocal = new ConcurrentHashMap<>();
    /** PIX esperando a pacs.002 dentro do prazo do conector (EndToEndId -> espera). */
    private final Map<String, CompletableFuture<Map<String, Object>>> esperando = new ConcurrentHashMap<>();

    /** Registra a espera ANTES de enviar a pacs.008, para não perder uma pacs.002 rápida. */
    public CompletableFuture<Map<String, Object>> registrarEspera(String endToEndId) {
        CompletableFuture<Map<String, Object>> espera = new CompletableFuture<>();
        esperando.put(endToEndId, espera);
        return espera;
    }

    /** A pacs.008 nem foi gravada (erro na entrada): ninguém mais espera a pacs.002 deste PIX. */
    public void cancelarEspera(String endToEndId) {
        if (endToEndId != null) {
            esperando.remove(endToEndId);
        }
    }

    /** Espera a pacs.002 do SPI por até {@code prazoMs}. Vazio = o prazo do conector acabou. */
    public Map<String, Object> aguardarPacs002(String endToEndId, CompletableFuture<Map<String, Object>> espera,
                                               long prazoMs) {
        Tags.put("pix.end_to_end_id", endToEndId);
        Tags.put("pix.icom.prazo_ms", prazoMs);
        try {
            Map<String, Object> pacs002 = espera.get(Math.max(prazoMs, 0), TimeUnit.MILLISECONDS);
            Tags.put("pix.tx_sts", String.valueOf(pacs002.get("status")));
            return pacs002;
        } catch (TimeoutException e) {
            Tags.put("pix.icom.prazo_esgotado", true);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (ExecutionException e) {
            return null;
        } finally {
            esperando.remove(endToEndId);
        }
    }

    /** pacs.002 chegou do SPI: entrega a quem está esperando ou, se chegou tarde, confere divergência. */
    public Map<String, Object> receber(Map<String, Object> pacs002) {
        String endToEndId = String.valueOf(pacs002.get("endToEndId"));
        CompletableFuture<Map<String, Object>> espera = esperando.remove(endToEndId);
        if (espera != null && espera.complete(pacs002)) {
            Tags.put("pix.end_to_end_id", endToEndId);
            Tags.put("pix.pacs002.no_prazo", true);
            log.info("📨 [ICOM] pacs.002 {} recebida no prazo (E2E {})", pacs002.get("status"), endToEndId);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("endToEndId", endToEndId);
            r.put("noPrazo", true);
            return r;
        }
        return processar(pacs002);
    }

    /** Guarda como a espera terminou aqui (ex.: TIMEOUT) para comparar com a pacs.002 que chegar depois. */
    public void registrarStatusLocal(String endToEndId, String status) {
        if (endToEndId == null || status == null) {
            return;
        }
        if (statusLocal.size() > MAX_REGISTROS) {
            statusLocal.clear();
        }
        statusLocal.put(endToEndId, status);
    }

    public Map<String, Object> processar(Map<String, Object> pacs002) {
        Latencia.entre(5, 10);
        String endToEndId = String.valueOf(pacs002.get("endToEndId"));
        String statusSpi = String.valueOf(pacs002.get("status"));
        String local = statusLocal.getOrDefault(endToEndId, "DESCONHECIDO");
        boolean divergente = "ACSC".equals(statusSpi) && "TIMEOUT".equals(local);

        Tags.put("pix.end_to_end_id", endToEndId);
        Tags.put("pix.pacs002.status", statusSpi);
        Tags.put("pix.status_local", local);
        Tags.put("pix.divergencia", divergente);

        if (divergente) {
            statusLocal.put(endToEndId, "DIVERGENTE");
            MDC.put("evento", "PIX_DIVERGENCIA");
            MDC.put("pix_end_to_end_id", endToEndId);
            MDC.put("erro_codigo", "LIQUIDADO_APOS_TIMEOUT");
            try {
                log.error("🚨 [ICOM] DIVERGÊNCIA: o SPI liquidou o PIX {} depois que o DogBank respondeu "
                        + "timeout ao cliente. Acionar conciliação.", endToEndId);
            } finally {
                MDC.remove("evento");
                MDC.remove("pix_end_to_end_id");
                MDC.remove("erro_codigo");
            }
            Tags.erro("PIX liquidado no SPI após timeout no DogBank (E2E " + endToEndId + ")");
        } else {
            log.info("📨 [ICOM] pacs.002 {} recebida (E2E {}, status local {})", statusSpi, endToEndId, local);
        }

        Map<String, Object> resultado = new LinkedHashMap<>();
        resultado.put("endToEndId", endToEndId);
        resultado.put("statusSpi", statusSpi);
        resultado.put("statusLocal", local);
        resultado.put("divergencia", divergente);
        return resultado;
    }
}
