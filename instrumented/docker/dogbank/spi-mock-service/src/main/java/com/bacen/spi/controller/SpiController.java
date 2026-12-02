package com.bacen.spi.controller;

import com.bacen.spi.service.SpiLiquidacaoService;
import com.bacen.spi.util.Campos;
import com.bacen.spi.util.Cenarios;
import com.bacen.spi.util.Icom;
import com.bacen.spi.util.Participantes;
import com.bacen.spi.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * Controlador que simula a API do SPI (Sistema de Pagamentos Instantâneos)
 * do Banco Central do Brasil.
 * 
 * Este serviço aparece como "spi.bacen.gov.br" no Service Map do Datadog,
 * simulando uma API externa real.
 */
@RestController
@RequestMapping("/api/spi")
public class SpiController {

    private static final Logger log = LoggerFactory.getLogger(SpiController.class);
    private final Random random = new Random();

    @Autowired
    private SpiLiquidacaoService liquidacao;

    /**
     * Endpoint de validação de transação PIX
     * Simula o endpoint real do BACEN: POST /api/v2/pix/validate
     */
    @PostMapping("/validate")
    public ResponseEntity<?> validatePixTransaction(@RequestBody Map<String, Object> request) {
        String pixKey = (String) request.get("pixKey");
        Double amount = ((Number) request.get("amount")).doubleValue();
        String senderDocument = (String) request.get("senderDocument");
        String requestId = (String) request.get("requestId");
        
        log.info("🏛️ [BACEN-SPI] Recebida solicitação de validação PIX");
        log.info("🏛️ [BACEN-SPI] Request ID: {}, Chave: {}, Valor: R$ {}", requestId, maskPixKey(pixKey), amount);
        
        // Simula latência de rede (50-300ms)
        simulateNetworkLatency();
        
        // Verifica regras de negócio do SPI
        Map<String, Object> response = new HashMap<>();
        String spiTransactionId = generateSpiTransactionId();
        // Protocolo de armazenamento da mensagem no SPI (cabeçalho PI-ResourceId)
        String resourceId = Icom.novoResourceId();
        String e2e = Campos.texto(request.get("endToEndId"), "E-SEM-ID");
        Tags.put("pix.icom.resource_id", resourceId);

        // Simula diferentes cenários de resposta
        if (amount == 100.00 || amount == 101.01) {
            // O recebedor não respondeu no prazo: o SPI rejeita e avisa (o conector desiste antes, em 4 s)
            log.warn("⏱️ [BACEN-SPI] Timeout na validação - Valor: R$ {}", amount);
            simulateLongDelay();
            return rejeitada(resourceId, "SPI-TIMEOUT", "Timeout no processamento da transação",
                    Icom.pacs002Rejeitada(resourceId, e2e, "AB03", Icom.ISPB_BCB,
                            "Tempo esgotado aguardando o PSP recebedor"));
        }

        if (amount == 666.66 || amount == 606.66) {
            // Falha na entrada da API: RFC 7807 em application/problem+xml (manual ICOM 2.1.1)
            log.error("❌ [BACEN-SPI] Erro interno do sistema SPI");
            log.error("🚨 [BACEN-SPI] HTTP 500 problem+xml type={}internal-server-error", Icom.TIPO_ERRO);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .contentType(MediaType.parseMediaType("application/problem+xml"))
                    .body(Icom.problemXml("internal-server-error", "Erro interno do servidor."));
        }

        if (amount > 100000.00) {
            // Recusa de negócio pelo SPI: pacs.002 RJCT, motivo AM02 (valor não permitido)
            log.warn("⚠️ [BACEN-SPI] Valor acima do limite permitido: R$ {}", amount);
            return rejeitada(resourceId, "SPI-LIMIT-EXCEEDED", "Valor excede o limite máximo permitido pelo SPI",
                    Icom.pacs002Rejeitada(resourceId, e2e, "AM02", Icom.ISPB_BCB,
                            "Valor excede o limite permitido"));
        }

        // ===== Liquidação: validar a pacs.008, conferir a conta PI, ouvir o recebedor, liquidar =====
        String endToEndId = Campos.texto(request.get("endToEndId"), "E-SEM-ID");
        String ispbPagador = Campos.texto(request.get("ispbPagador"), Participantes.ISPB_DOGBANK);
        String ispbRecebedor = Campos.texto(request.get("ispbRecebedor"), Participantes.ISPB_DESCONHECIDO);
        String participanteRecebedor = Campos.texto(request.get("participanteRecebedor"), "PSP-EXTERNO");
        Tags.put("pix.end_to_end_id", endToEndId);
        Tags.put("pix.valor", amount);

        liquidacao.validarMensagem(endToEndId, Campos.texto(request.get("pacs008"), ""),
                Campos.texto(request.get("assinatura"), ""));
        liquidacao.verificarSaldoContaPI(ispbPagador, amount);
        Map<String, Object> pacs002Recebedor = liquidacao.encaminharAoRecebedor(
                endToEndId, amount, pixKey, ispbRecebedor, participanteRecebedor);
        if (!"ACSC".equals(String.valueOf(pacs002Recebedor.get("status")))) {
            // Recusa do PSP recebedor: pacs.002 RJCT com o ISPB dele como Orgtr
            String motivo = Campos.texto(pacs002Recebedor.get("motivo"), "AC03");
            return rejeitada(resourceId, "SPI-RECEBEDOR-REJEITOU", "PSP recebedor rejeitou a transação",
                    Icom.pacs002Rejeitada(resourceId, e2e, motivo, ispbRecebedor,
                            "Rejeitada pelo PSP recebedor"));
        }
        spiTransactionId = liquidacao.liquidar(endToEndId, amount, ispbPagador, ispbRecebedor);

        if (Cenarios.ehRecebedorLento(amount) && !Boolean.TRUE.equals(request.get("viaIcom"))) {
            // R$ 150: o conector do PSP pagador já desistiu de esperar (4 s). Como na RSFN,
            // a pacs.002 segue pela fila de retorno e chega ao pagador depois do erro.
            liquidacao.notificarPagador(endToEndId, spiTransactionId, "ACSC");
        }

        // Transação aprovada: pacs.002 ACSC (liquidação concluída, para o PSP pagador)
        Map<String, Object> pix = Icom.pacs002Liquidada(resourceId, e2e, amount);
        response.put("status", "APPROVED");
        response.put("spiTransactionId", spiTransactionId);
        response.put("message", "Transação validada com sucesso pelo SPI");
        response.put("timestamp", System.currentTimeMillis());
        response.put("processingTimeMs", random.nextInt(100) + 50);
        response.put("pix", pix);
        Tags.put("pix.tx_sts", "ACSC");

        log.info("✅ [BACEN-SPI] Transação aprovada - SPI ID: {}, pacs.002 TxSts=ACSC, PI-ResourceId={}",
                spiTransactionId, resourceId);

        return ResponseEntity.ok().header("PI-ResourceId", resourceId).body(response);
    }
    
    /**
     * Endpoint de consulta de status de transação
     */
    @GetMapping("/transaction/{spiTransactionId}")
    public ResponseEntity<Map<String, Object>> getTransactionStatus(@PathVariable String spiTransactionId) {
        log.info("🔍 [BACEN-SPI] Consulta de status - SPI ID: {}", spiTransactionId);
        
        simulateNetworkLatency();
        
        Map<String, Object> response = new HashMap<>();
        response.put("spiTransactionId", spiTransactionId);
        response.put("status", "COMPLETED");
        response.put("completedAt", System.currentTimeMillis());
        
        return ResponseEntity.ok(response);
    }
    
    /**
     * Endpoint de health check
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> healthCheck() {
        Map<String, Object> response = new HashMap<>();
        response.put("status", "UP");
        response.put("service", "BACEN-SPI");
        response.put("version", "2.0.0");
        response.put("timestamp", System.currentTimeMillis());
        
        return ResponseEntity.ok(response);
    }
    
    /** Recusa de negócio: HTTP 200 (a mensagem foi aceita) com a pacs.002 RJCT. */
    private ResponseEntity<Map<String, Object>> rejeitada(String resourceId, String errorCode, String message,
                                                          Map<String, Object> pix) {
        Map<String, Object> response = new HashMap<>();
        response.put("status", "FAILED");
        response.put("errorCode", errorCode);
        response.put("message", message);
        response.put("timestamp", System.currentTimeMillis());
        response.put("pix", pix);
        Tags.put("pix.tx_sts", "RJCT");
        Tags.put("pix.rsn_cd", String.valueOf(pix.get("rsn_cd")));
        Tags.put("pix.orgtr", String.valueOf(pix.get("orgtr")));
        log.error("🚨 [BACEN-SPI] pacs.002 TxSts=RJCT Cd={} Orgtr={} E2E={} ({})",
                pix.get("rsn_cd"), pix.get("orgtr"), pix.get("orgnl_end_to_end_id"), errorCode);
        return ResponseEntity.ok().header("PI-ResourceId", resourceId).body(response);
    }

    
    private void simulateNetworkLatency() {
        try {
            // Simula latência de rede entre 50-300ms
            Thread.sleep(50 + random.nextInt(250));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
    
    private void simulateLongDelay() {
        try {
            // Simula timeout de 5 segundos
            Thread.sleep(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
    
    private String generateSpiTransactionId() {
        return "SPI-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
    
    private String maskPixKey(String pixKey) {
        if (pixKey == null || pixKey.length() < 4) return "****";
        return pixKey.substring(0, 3) + "***" + pixKey.substring(pixKey.length() - 3);
    }
}
