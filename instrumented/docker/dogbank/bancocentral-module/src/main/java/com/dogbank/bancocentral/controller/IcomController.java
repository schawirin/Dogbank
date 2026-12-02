package com.dogbank.bancocentral.controller;

import com.dogbank.bancocentral.service.IcomXml;
import com.dogbank.bancocentral.service.Pacs002Service;
import com.dogbank.bancocentral.service.RotaSpiService;
import com.dogbank.bancocentral.util.Tags;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/bancocentral")
public class IcomController {

    private static final Logger log = LoggerFactory.getLogger(IcomController.class);

    private final Pacs002Service pacs002Service;
    private final RotaSpiService rotaSpi;

    public IcomController(Pacs002Service pacs002Service, RotaSpiService rotaSpi) {
        this.pacs002Service = pacs002Service;
        this.rotaSpi = rotaSpi;
    }

    /**
     * Saída do ICOM: o SPI entrega aqui as mensagens para o DogBank (pacs.002 em XML, com gzip).
     * No ICOM real o PSP lê em GET /api/v1/out/{ispb}/stream; o mock empurra para simplificar.
     */
    @PostMapping("/icom/out")
    public ResponseEntity<Map<String, Object>> receberMensagem(
            @RequestHeader(value = HttpHeaders.CONTENT_ENCODING, required = false) String contentEncoding,
            @RequestHeader(value = "PI-ResourceId", required = false) String resourceId,
            @RequestBody byte[] corpo) throws IOException {
        String xml = "gzip".equalsIgnoreCase(contentEncoding)
                ? IcomXml.gunzip(corpo) : new String(corpo, StandardCharsets.UTF_8);
        Map<String, Object> pacs002 = IcomXml.lerPacs002(xml);
        pacs002.put("resource_id", resourceId);
        Tags.put("pix.icom.saida.resource_id", resourceId);
        Tags.put("pix.icom.saida.bytes", (long) corpo.length);
        log.info("📬 [ICOM] {} recebida do SPI (E2E {}, TxSts {}, PI-ResourceId {}, {} bytes {})",
                pacs002.get("msg_type"), pacs002.get("endToEndId"), pacs002.get("status"), resourceId,
                corpo.length, contentEncoding == null ? "" : contentEncoding);
        return ResponseEntity.ok(pacs002Service.receber(pacs002));
    }

    /** Fila de retorno antiga (JSON), mantida para compatibilidade. */
    @PostMapping("/icom/pacs002")
    public ResponseEntity<Map<String, Object>> receberPacs002(@RequestBody Map<String, Object> pacs002) {
        return ResponseEntity.ok(pacs002Service.processar(pacs002));
    }

    @GetMapping("/admin/rota-spi")
    public Map<String, Object> rota() {
        return resposta(rotaSpi.rota());
    }

    @PostMapping("/admin/rota-spi")
    public Map<String, Object> definirRota(@RequestParam("destino") String destino) {
        return resposta(rotaSpi.definir(destino));
    }

    private static Map<String, Object> resposta(String rota) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("valor", "150.00");
        corpo.put("rota", rota);
        return corpo;
    }
}
