package com.dogbank.bancocentral.service;

import com.dogbank.bancocentral.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import org.springframework.http.HttpMethod;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import java.util.Map;
import java.util.Random;

/**
 * Serviço que simula a comunicação com o SPI (Sistema de Pagamentos Instantâneos)
 * do Banco Central do Brasil.
 * 
 * Esta é uma API externa simulada que aparece no Service Map do Datadog.
 */
@Service
public class SpiExternalService {

    private static final Logger log = LoggerFactory.getLogger(SpiExternalService.class);
    
    private final RestTemplate restTemplate;
    private final Random random = new Random();
    
    @Value("${spi.api.url:http://spi-mock-service:8090}")
    private String spiApiUrl;

    @Value("${spi.fallback.approve:false}")
    private boolean approveFallback;

    /** SPI instrumentado com OpenTelemetry (cenário tail spans). Vazio = desligado. */
    @Value("${spi.otel.url:}")
    private String spiOtelUrl;

    @Autowired
    private RotaSpiService rotaSpi;

    @Autowired
    private Pacs002Service pacs002Service;

    @Autowired
    private Pacs008Service pacs008Service;

    /** Quanto o conector espera a pacs.002 depois do 201 (mesmo prazo de antes: 4 s). */
    private static final long PRAZO_PACS002_MS = 4000;

    public SpiExternalService() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(4000); // SPI mock dorme 5s para R$100 → timeout real
        this.restTemplate = new RestTemplate(factory);
    }
    
    /**
     * Valida uma transação PIX com o SPI do Banco Central
     */
    public SpiValidationResult validatePixTransaction(String pixKey, Double amount, String senderCpf) {
        return validatePixTransaction(pixKey, amount, senderCpf, null, null, null, "", "");
    }

    /**
     * Envia a pacs.008 ao SPI e espera a pacs.002 (até 4 s). O PIX de R$ 150 pode ser
     * desviado para o SPI com OpenTelemetry (ver RotaSpiService).
     */
    public SpiValidationResult validatePixTransaction(String pixKey, Double amount, String senderCpf,
                                                      String endToEndId, String ispbRecebedor,
                                                      String participanteRecebedor, String pacs008,
                                                      String assinatura) {
        String spiUrl = rotaSpi != null ? rotaSpi.urlSpi(amount, spiApiUrl, spiOtelUrl) : spiApiUrl;
        log.info("📡 [SPI] Iniciando validação com Sistema de Pagamentos Instantâneos");
        log.info("📡 [SPI] URL: {}/api/v1/in/{}/msgs", spiUrl, Pacs008Service.ISPB_DOGBANK);
        Tags.put("spi.rota", spiUrl.equals(spiApiUrl) ? "datadog" : "otel");

        try {
            // ===== ICOM (Manual das Interfaces de Comunicação 1.12, seção 2.2.1) =====
            // pacs.008 em XML (AppHdr + Document, assinada), compactada com gzip (2.1.5), para
            // POST /api/v1/in/{ispb}/msgs. A resposta é 201 + PI-ResourceId, sem corpo; o resultado
            // chega depois como pacs.002 (IcomController /icom/out) e o conector espera até 4 s.
            if (endToEndId == null || endToEndId.isBlank()) {
                endToEndId = Pacs008Service.novoEndToEndId();
            }
            String documento = (pacs008 == null || pacs008.isBlank())
                    ? pacs008Service.montarPacs008(endToEndId, pixKey, amount, ispbRecebedor) : pacs008;
            String xml = pacs008Service.envelopar(documento, assinatura == null ? "" : assinatura);
            byte[] compactado = IcomXml.gzip(xml);
            // R$ 4,15: demonstração do manual 2.1.5 (só gzip é aceito; outro formato dá 415)
            String encoding = Math.abs(amount - 4.15) < 0.001 ? "deflate" : "gzip";
            Tags.put("pix.icom.content_encoding", encoding);
            Tags.put("pix.icom.bytes_xml", (long) xml.length());
            Tags.put("pix.icom.bytes_gzip", (long) compactado.length);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType("application/xml; charset=utf-8"));
            headers.set(HttpHeaders.CONTENT_ENCODING, encoding);
            headers.set(HttpHeaders.ACCEPT_ENCODING, "gzip");
            headers.set("X-RSFN-Message-Type", "pacs.008");

            long inicio = System.currentTimeMillis();
            CompletableFuture<Map<String, Object>> espera = pacs002Service.registrarEspera(endToEndId);
            ResponseEntity<String> entrada = restTemplate.exchange(
                spiUrl + "/api/v1/in/" + Pacs008Service.ISPB_DOGBANK + "/msgs",
                HttpMethod.POST, new HttpEntity<>(compactado, headers), String.class);

            Map<String, Object> pix = new LinkedHashMap<>();
            pix.put("http_status", entrada.getStatusCodeValue());
            String resourceId = entrada.getHeaders().getFirst("PI-ResourceId");
            if (resourceId != null) {
                pix.put("resource_id", resourceId);
            }
            pix.put("content_encoding", encoding);
            pix.put("bytes_xml", xml.length());
            pix.put("bytes_gzip", compactado.length);
            log.info("📤 [ICOM] pacs.008 gravada no SPI: HTTP {}, PI-ResourceId {}, {} → {} bytes com gzip (E2E {})",
                    entrada.getStatusCodeValue(), resourceId, xml.length(), compactado.length, endToEndId);

            long prazo = PRAZO_PACS002_MS - (System.currentTimeMillis() - inicio);
            Map<String, Object> pacs002 = pacs002Service.aguardarPacs002(endToEndId, espera, prazo);
            if (pacs002 == null) {
                // A pacs.008 foi gravada (201), mas a pacs.002 não chegou no prazo: não reenviar sem consultar
                pacs002Service.registrarStatusLocal(endToEndId, "TIMEOUT");
                pix.put("msg_type", "nenhuma");
                pix.put("acao", "CONSULTAR_STATUS_ANTES_DE_REENVIAR");
                registrar(pix, endToEndId);
                log.error("⏱️ [SPI] pacs.002 não chegou em {} ms (E2E {}, PI-ResourceId {})",
                        PRAZO_PACS002_MS, endToEndId, resourceId);
                return new SpiValidationResult(false, null,
                    "SPI indisponivel: timeout na conexao com o Banco Central",
                    "SPI-TIMEOUT").comPix(pix);
            }

            String txSts = String.valueOf(pacs002.get("status"));
            pix.put("msg_type", pacs002.getOrDefault("msg_type", "pacs.002"));
            pix.put("tx_sts", txSts);
            for (String campo : new String[]{"rsn_cd", "orgtr", "addtl_inf", "fctv_intr_bk_sttlm_dt_tm", "biz_msg_idr"}) {
                if (pacs002.get(campo) != null) {
                    pix.put(campo, pacs002.get(campo));
                }
            }
            boolean aprovado = "ACSC".equals(txSts);
            pix.put("acao", aprovado ? "EFETIVAR_DEBITO" : "ESTORNAR_RESERVA");
            registrar(pix, endToEndId);

            String rsn = String.valueOf(pacs002.get("rsn_cd"));
            String codigoLegado = aprovado ? null
                : "AM02".equals(rsn) ? "SPI-LIMIT-EXCEEDED"
                : "AB03".equals(rsn) ? "SPI-TIMEOUT"
                : "00038166".equals(pacs002.get("orgtr")) ? "SPI-REJEITADO" : "SPI-RECEBEDOR-REJEITOU";
            String mensagem = aprovado ? "Transação liquidada pelo SPI"
                : "Rejeitada pelo SPI (" + rsn + (pacs002.get("addtl_inf") != null ? ": " + pacs002.get("addtl_inf") : "") + ")";
            String liquidacaoId = pacs002.get("biz_msg_idr") != null ? String.valueOf(pacs002.get("biz_msg_idr")) : resourceId;
            return new SpiValidationResult(aprovado, liquidacaoId, mensagem, codigoLegado).comPix(pix);
            
        } catch (ResourceAccessException e) {
            pacs002Service.cancelarEspera(endToEndId);
            if (e.getCause() instanceof java.net.SocketTimeoutException) {
                // Guarda o desfecho local: se a pacs.002 do SPI chegar depois, o conector aponta a divergência.
                if (pacs002Service != null) {
                    pacs002Service.registrarStatusLocal(endToEndId, "TIMEOUT");
                }
                log.error("⏱️ [SPI] SocketTimeoutException: SPI do Banco Central nao respondeu no prazo (4s): {}", e.getMessage(), e);
                // Sem resposta: a pacs.008 pode ter sido gravada. Não reenviar sem consultar o status.
                Map<String, Object> pix = new LinkedHashMap<>();
                pix.put("msg_type", "nenhuma");
                pix.put("acao", "CONSULTAR_STATUS_ANTES_DE_REENVIAR");
                registrar(pix, endToEndId);
                return new SpiValidationResult(false, null,
                    "SPI indisponivel: timeout na conexao com o Banco Central",
                    "SPI-TIMEOUT").comPix(pix);
            }
            log.error("❌ [SPI] Erro de conexao com SPI: {}", e.getMessage(), e);
            if (approveFallback) {
                return simulateLocalValidation(pixKey, amount);
            }
            return new SpiValidationResult(false, null,
                "SPI indisponivel: " + e.getMessage(),
                "SPI-COMMUNICATION-ERROR");
        } catch (HttpStatusCodeException e) {
            pacs002Service.cancelarEspera(endToEndId);
            // Falha na entrada da API: RFC 7807 em application/problem+xml ou, em erro grave, text/plain
            int http = e.getRawStatusCode();
            String corpo = e.getResponseBodyAsString();
            String contentType = e.getResponseHeaders() != null && e.getResponseHeaders().getContentType() != null
                    ? e.getResponseHeaders().getContentType().toString() : "";
            Map<String, Object> pix = new LinkedHashMap<>();
            pix.put("http_status", http);
            pix.put("msg_type", contentType.contains("problem+xml") ? "problem" : "text/plain");
            String tipo = tag(corpo, "type");
            String titulo = tag(corpo, "title");
            if (tipo != null) {
                pix.put("problem_type", tipo);
            }
            if (titulo != null) {
                pix.put("problem_title", titulo);
            }
            // Manual ICOM 2.2.1.2: 4xx nada foi gravado (corrigir); 5xx pode ter sido gravado (avisar e reenviar)
            pix.put("acao", http == 429 ? "AGUARDAR_RETRY_AFTER"
                    : http >= 500 ? "AVISAR_SUPORTE_E_REENVIAR" : "CORRIGIR_SEM_REENVIAR");
            registrar(pix, endToEndId);
            if (approveFallback) {
                return simulateLocalValidation(pixKey, amount);
            }
            return new SpiValidationResult(false, null,
                "O SPI recusou a mensagem na entrada (HTTP " + http + (titulo != null ? ": " + titulo : "") + ")",
                "SPI-COMMUNICATION-ERROR").comPix(pix);
        } catch (Exception e) {
            pacs002Service.cancelarEspera(endToEndId);
            log.error("❌ [SPI] Erro inesperado ao comunicar com SPI: {}", e.getMessage(), e);
            if (approveFallback) {
                return simulateLocalValidation(pixKey, amount);
            }
            return new SpiValidationResult(false, null,
                "SPI indisponivel ou rejeitou a transacao: " + e.getMessage(),
                "SPI-COMMUNICATION-ERROR");
        }
    }
    
    /**
     * Simula validação local quando o SPI não está disponível
     */
    private SpiValidationResult simulateLocalValidation(String pixKey, Double amount) {
        log.info("🔄 [SPI-FALLBACK] Usando validação local (SPI indisponível)");
        
        // Simula delay de processamento
        try {
            Thread.sleep(100 + random.nextInt(200));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        
        // Gera um ID de transação simulado
        String spiTransactionId = "SPI-" + System.currentTimeMillis() + "-" + random.nextInt(9999);
        
        return new SpiValidationResult(true, spiTransactionId, "Validação local aprovada", null);
    }
    
    private static final Pattern XML_TAG = Pattern.compile("<(type|title)>([^<]*)</\\1>");

    private static String tag(String xml, String nome) {
        if (xml == null) {
            return null;
        }
        Matcher m = XML_TAG.matcher(xml);
        while (m.find()) {
            if (m.group(1).equals(nome)) {
                return m.group(2).trim();
            }
        }
        return null;
    }

    /** Campos padronizados pix.* no span e no log (SPI_RESPOSTA ...). */
    private void registrar(Map<String, Object> pix, String endToEndId) {
        StringBuilder linha = new StringBuilder("SPI_RESPOSTA");
        pix.forEach((k, v) -> {
            if (v != null) {
                Tags.put("pix." + k, String.valueOf(v));
                MDC.put("pix_" + k, String.valueOf(v));
                linha.append(' ').append(k).append('=').append(v);
            }
        });
        linha.append(" e2e=").append(endToEndId);
        if (pix.containsKey("rsn_cd") || pix.get("http_status") instanceof Integer && (Integer) pix.get("http_status") >= 400) {
            log.error(linha.toString());
        } else {
            log.info(linha.toString());
        }
        pix.keySet().forEach(k -> MDC.remove("pix_" + k));
    }

    private String generateRequestId() {
        return "REQ-" + System.currentTimeMillis() + "-" + random.nextInt(9999);
    }
    
    /**
     * Resultado da validação com o SPI
     */
    public static class SpiValidationResult {
        private final boolean approved;
        private final String spiTransactionId;
        private final String message;
        private final String errorCode;
        
        private Map<String, Object> pix = new LinkedHashMap<>();

        public SpiValidationResult(boolean approved, String spiTransactionId, String message, String errorCode) {
            this.approved = approved;
            this.spiTransactionId = spiTransactionId;
            this.message = message;
            this.errorCode = errorCode;
        }

        /** Resposta do SPI em campos padronizados (tx_sts, rsn_cd, orgtr, resource_id, acao...). */
        public SpiValidationResult comPix(Map<String, Object> pix) {
            this.pix = pix;
            return this;
        }

        public Map<String, Object> getPix() { return pix; }
        
        public boolean isApproved() { return approved; }
        public String getSpiTransactionId() { return spiTransactionId; }
        public String getMessage() { return message; }
        public String getErrorCode() { return errorCode; }
    }
}
