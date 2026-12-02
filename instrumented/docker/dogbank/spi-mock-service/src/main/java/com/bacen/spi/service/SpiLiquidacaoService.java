package com.bacen.spi.service;

import com.bacen.spi.util.Latencia;
import com.bacen.spi.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Etapas do SPI (Sistema de Pagamentos Instantâneos) entre receber a pacs.008 do
 * PSP pagador e devolver a pacs.002. Cada método público vira um span pelo
 * DD_TRACE_METHODS (agente Datadog) ou OTEL_INSTRUMENTATION_METHODS_INCLUDE
 * (agente OpenTelemetry). Nenhuma etapa marca erro por conta própria: no cenário
 * de R$ 150, o pedaço do SPI precisa sair "limpo" para o tail sampling descartá-lo.
 */
@Service
public class SpiLiquidacaoService {

    private static final Logger log = LoggerFactory.getLogger(SpiLiquidacaoService.class);

    private final String pspRecebedorUrl;
    private final String icomPagadorUrl;
    private final RestTemplate clienteRecebedor;
    private final RestTemplate clienteIcom;

    public SpiLiquidacaoService(
            @Value("${psp.recebedor.url:http://psp-recebedor-mock:8090}") String pspRecebedorUrl,
            @Value("${icom.pagador.url:http://bancocentral-service:8085}") String icomPagadorUrl) {
        this.pspRecebedorUrl = pspRecebedorUrl;
        this.icomPagadorUrl = icomPagadorUrl;
        this.clienteRecebedor = criarCliente(2000, 10000); // o SPI espera o recebedor por até 10 s
        this.clienteIcom = criarCliente(2000, 5000);
    }

    private static RestTemplate criarCliente(int conexaoMs, int leituraMs) {
        SimpleClientHttpRequestFactory fabrica = new SimpleClientHttpRequestFactory();
        fabrica.setConnectTimeout(conexaoMs);
        fabrica.setReadTimeout(leituraMs);
        return new RestTemplate(fabrica);
    }

    /** Valida o formato da pacs.008 (ISO 20022) e a assinatura do participante. */
    public void validarMensagem(String endToEndId, String pacs008, String assinatura) {
        Latencia.entre(10, 30);
        boolean assinada = assinatura != null && !assinatura.isEmpty();
        boolean formatoOk = pacs008 == null || pacs008.isEmpty() || pacs008.contains("<EndToEndId>");
        Tags.put("pix.end_to_end_id", endToEndId);
        Tags.put("iso20022.mensagem", "pacs.008");
        Tags.put("iso20022.tamanho_bytes", pacs008 == null ? 0L : (long) pacs008.length());
        Tags.put("iso20022.assinatura_presente", assinada);
        Tags.put("iso20022.formato_valido", formatoOk);
        log.info("🧾 [BACEN-SPI] pacs.008 validada (E2E {}, assinada={})", endToEndId, assinada);
    }

    /** Confere se a conta PI (Pagamentos Instantâneos) do PSP pagador tem saldo para liquidar. */
    public void verificarSaldoContaPI(String ispbPagador, double valor) {
        Latencia.entre(5, 15);
        Tags.put("spi.ispb_pagador", ispbPagador);
        Tags.put("spi.conta_pi.saldo_suficiente", true);
    }

    /** Encaminha a pacs.008 ao PSP recebedor e espera a pacs.002 dele. */
    public Map<String, Object> encaminharAoRecebedor(String endToEndId, double valor, String chave,
                                                     String ispbRecebedor, String participanteRecebedor) {
        Tags.put("spi.ispb_recebedor", ispbRecebedor);
        Tags.put("spi.participante_recebedor", participanteRecebedor);

        Map<String, Object> pacs008 = new LinkedHashMap<>();
        pacs008.put("mensagem", "pacs.008");
        pacs008.put("endToEndId", endToEndId);
        pacs008.put("amount", valor);
        pacs008.put("pixKey", chave);
        pacs008.put("ispbRecebedor", ispbRecebedor);
        pacs008.put("participanteRecebedor", participanteRecebedor);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-RSFN-Message-Type", "pacs.008");
        try {
            @SuppressWarnings("rawtypes")
            ResponseEntity<Map> resposta = clienteRecebedor.postForEntity(
                    pspRecebedorUrl + "/api/psp/pacs008", new HttpEntity<>(pacs008, headers), Map.class);
            Map<String, Object> corpo = new HashMap<>();
            if (resposta.getBody() != null) {
                for (Object entrada : resposta.getBody().entrySet()) {
                    Map.Entry<?, ?> e = (Map.Entry<?, ?>) entrada;
                    corpo.put(String.valueOf(e.getKey()), e.getValue());
                }
            }
            Tags.put("spi.recebedor.status", String.valueOf(corpo.get("status")));
            return corpo;
        } catch (ResourceAccessException e) {
            // Recebedor fora do ar no mock: segue em modo degradado para não derrubar todos os PIX da demo.
            log.warn("⚠️ [BACEN-SPI] PSP recebedor indisponível ({}): seguindo em modo degradado", e.getMessage());
            Tags.put("spi.recebedor.degradado", true);
            Map<String, Object> corpo = new HashMap<>();
            corpo.put("status", "ACSC");
            corpo.put("degradado", true);
            return corpo;
        }
    }

    /** Liquida nas contas PI: debita o PSP pagador e credita o PSP recebedor. */
    public String liquidar(String endToEndId, double valor, String ispbPagador, String ispbRecebedor) {
        Latencia.entre(10, 25);
        String id = "SPI-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        Tags.put("spi.liquidacao.id", id);
        Tags.put("spi.liquidacao.valor", valor);
        log.info("🏦 [BACEN-SPI] Liquidação {} concluída: {} → {}, R$ {} (E2E {})",
                id, ispbPagador, ispbRecebedor, valor, endToEndId);
        return id;
    }

    /** Entrega a pacs.002 ao conector do PSP pagador, pela fila de retorno da RSFN. */
    public void notificarPagador(String endToEndId, String liquidacaoId, String status) {
        Map<String, Object> pacs002 = new LinkedHashMap<>();
        pacs002.put("mensagem", "pacs.002");
        pacs002.put("endToEndId", endToEndId);
        pacs002.put("status", status);
        pacs002.put("spiTransactionId", liquidacaoId);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-RSFN-Message-Type", "pacs.002");
        try {
            clienteIcom.postForEntity(icomPagadorUrl + "/api/bancocentral/icom/pacs002",
                    new HttpEntity<>(pacs002, headers), Map.class);
            Tags.put("spi.pacs002.entregue", true);
            log.info("📨 [BACEN-SPI] pacs.002 {} entregue ao PSP pagador (E2E {})", status, endToEndId);
        } catch (Exception e) {
            Tags.put("spi.pacs002.entregue", false);
            log.warn("⚠️ [BACEN-SPI] Não foi possível entregar a pacs.002 ao PSP pagador: {}", e.getMessage());
        }
    }
}
