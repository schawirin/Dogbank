package com.bacen.spi.controller;

import com.bacen.spi.util.Icom;
import com.bacen.spi.util.Participantes;
import com.bacen.spi.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Entrada do ICOM (Manual das Interfaces de Comunicação 1.12, seção 2.2.1):
 *   POST /api/v1/in/{ispb}/msgs, Content-Type application/xml; charset=utf-8, gzip opcional
 *   201 Created + PI-ResourceId, sem corpo: a mensagem foi gravada e será processada em seguida
 *   4xx/5xx em application/problem+xml (só type e title, como nos exemplos do manual)
 * O processamento (validação, conta PI, recebedor, liquidação) roda depois, e a pacs.002 em XML
 * (gzip) é entregue ao conector do PSP pagador.
 */
@RestController
public class IcomEntradaController {

    private static final Logger log = LoggerFactory.getLogger(IcomEntradaController.class);
    private static final MediaType PROBLEM_XML = MediaType.parseMediaType("application/problem+xml");

    private final SpiController spi;
    private final String icomPagadorUrl;
    private final RestTemplate saida;
    // ExecutorService é instrumentado pelos agentes: em modo transparente, o processamento segue no mesmo trace
    private final ExecutorService fila = Executors.newFixedThreadPool(8);

    public IcomEntradaController(SpiController spi,
                                 @Value("${icom.pagador.url:http://bancocentral-service:8085}") String icomPagadorUrl) {
        this.spi = spi;
        this.icomPagadorUrl = icomPagadorUrl;
        SimpleClientHttpRequestFactory fabrica = new SimpleClientHttpRequestFactory();
        fabrica.setConnectTimeout(2000);
        fabrica.setReadTimeout(5000);
        this.saida = new RestTemplate(fabrica);
    }

    @PostMapping("/api/v1/in/{ispb}/msgs")
    public ResponseEntity<?> receber(@PathVariable("ispb") String ispb,
                                     @RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
                                     @RequestHeader(value = HttpHeaders.CONTENT_ENCODING, required = false) String contentEncoding,
                                     @RequestBody(required = false) byte[] corpo) {
        Tags.put("pix.icom.content_encoding", contentEncoding == null ? "identity" : contentEncoding);
        Tags.put("pix.icom.bytes_recebidos", corpo == null ? 0L : (long) corpo.length);

        // 2.1.2: Content-Type application/xml com charset utf-8; sem ele, 415
        String tipo = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (!tipo.startsWith("application/xml")) {
            return problema(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "unsupported-media-type", "Content-Type inválido.");
        }
        if (tipo.contains("charset") && !tipo.replace(" ", "").contains("charset=utf-8")) {
            return problema(HttpStatus.BAD_REQUEST, "charset", "Charset XML inválido.");
        }
        // 2.1.5: só gzip; outro formato de compressão dá 415
        String xml;
        try {
            if (contentEncoding == null || contentEncoding.isBlank() || contentEncoding.equalsIgnoreCase("identity")) {
                xml = corpo == null ? "" : new String(corpo, java.nio.charset.StandardCharsets.UTF_8);
            } else if (contentEncoding.equalsIgnoreCase("gzip")) {
                xml = Icom.gunzip(corpo);
            } else {
                return problema(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "content-encoding", "Content-Encoding não suportado.");
            }
        } catch (IOException e) {
            return problema(HttpStatus.BAD_REQUEST, "content-encoding", "Conteúdo gzip inválido.");
        }
        Tags.put("pix.icom.bytes_xml", (long) xml.length());

        String endToEndId = Icom.campo(xml, "EndToEndId");
        String valorTexto = Icom.campo(xml, "IntrBkSttlmAmt");
        if (endToEndId == null || valorTexto == null) {
            return problema(HttpStatus.BAD_REQUEST, "bad-request", "Mensagem inválida.");
        }
        double valor = Double.parseDouble(valorTexto);
        Tags.put("pix.end_to_end_id", endToEndId);

        if (valor == 666.66 || valor == 606.66) {
            // Cenário de erro interno do SPI na entrada (nada foi gravado)
            log.error("🚨 [BACEN-SPI] HTTP 500 problem+xml na entrada (E2E {})", endToEndId);
            return problema(HttpStatus.INTERNAL_SERVER_ERROR, "internal-server-error", "Erro interno do servidor.");
        }

        String resourceId = Icom.novoResourceId();
        Tags.put("pix.icom.resource_id", resourceId);
        log.info("📥 [BACEN-SPI] pacs.008 gravada (E2E {}, PI-ResourceId {}, {} bytes XML, encoding {})",
                endToEndId, resourceId, xml.length(), contentEncoding == null ? "identity" : contentEncoding);

        Map<String, Object> pedido = new HashMap<>();
        pedido.put("viaIcom", true);
        pedido.put("endToEndId", endToEndId);
        pedido.put("amount", valor);
        pedido.put("pixKey", Icom.campo(xml, "CdtrAcct", "Id"));
        String ispbPagador = Icom.campo(xml, "DbtrAgt", "MmbId");
        String ispbRecebedor = Icom.campo(xml, "CdtrAgt", "MmbId");
        pedido.put("ispbPagador", ispbPagador != null ? ispbPagador : ispb);
        pedido.put("ispbRecebedor", ispbRecebedor);
        pedido.put("participanteRecebedor", Participantes.nome(ispbRecebedor));
        pedido.put("pacs008", xml);
        pedido.put("assinatura", Icom.campo(xml, "Sgntr"));
        String pagador = ispbPagador != null ? ispbPagador : ispb;
        fila.submit(() -> processarEEntregar(pedido, resourceId, pagador));

        return ResponseEntity.status(HttpStatus.CREATED).header("PI-ResourceId", resourceId).build();
    }

    /** Processa a pacs.008 gravada e entrega a pacs.002 (ACSC ou RJCT) ao PSP pagador. */
    private void processarEEntregar(Map<String, Object> pedido, String resourceIdEntrada, String ispbPagador) {
        try {
            ResponseEntity<?> resultado = spi.validatePixTransaction(pedido);
            Object corpo = resultado.getBody();
            if (!(corpo instanceof Map) || !(((Map<?, ?>) corpo).get("pix") instanceof Map)) {
                log.warn("⚠️ [BACEN-SPI] Processamento sem pacs.002 (E2E {})", pedido.get("endToEndId"));
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> pix = (Map<String, Object>) ((Map<?, ?>) corpo).get("pix");
            String xml = Icom.pacs002Xml(pix, ispbPagador);
            byte[] compactado = Icom.gzip(xml);

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType("application/xml; charset=utf-8"));
            headers.set(HttpHeaders.CONTENT_ENCODING, "gzip");
            headers.set("PI-ResourceId", Icom.novoResourceId());
            headers.set("PI-ResourceId-Original", resourceIdEntrada);
            saida.postForEntity(icomPagadorUrl + "/api/bancocentral/icom/out", new HttpEntity<>(compactado, headers),
                    String.class);
            log.info("📨 [BACEN-SPI] pacs.002 {} entregue ao PSP pagador (E2E {}, {} → {} bytes com gzip)",
                    pix.get("tx_sts"), pedido.get("endToEndId"), xml.length(), compactado.length);
        } catch (Exception e) {
            log.warn("⚠️ [BACEN-SPI] Não foi possível entregar a pacs.002 (E2E {}): {}",
                    pedido.get("endToEndId"), e.getMessage());
        }
    }

    private static ResponseEntity<String> problema(HttpStatus status, String tipo, String titulo) {
        log.error("🚨 [BACEN-SPI] HTTP {} problem+xml type={}{}", status.value(), Icom.TIPO_ERRO, tipo);
        return ResponseEntity.status(status).contentType(PROBLEM_XML).body(Icom.problemXml(tipo, titulo));
    }
}
