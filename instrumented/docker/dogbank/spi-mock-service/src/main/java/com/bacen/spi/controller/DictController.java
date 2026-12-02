package com.bacen.spi.controller;

import com.bacen.spi.service.DictService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;


/**
 * DICT simulado (aparece como "dict.bacen.gov.br" quando este mock roda no papel de DICT).
 * Consultado pelo dict-service da fintech antes de cada PIX. Os cabeçalhos PI-* imitam os
 * da API do DICT: participante solicitante, pagador e o EndToEndId do PIX que vem depois.
 */
@RestController
@RequestMapping("/api/dict/v2")
public class DictController {

    private final DictService dictService;

    public DictController(DictService dictService) {
        this.dictService = dictService;
    }

    @GetMapping("/entries/{chave}")
    public ResponseEntity<?> consultar(
            @PathVariable("chave") String chave,
            @RequestHeader(value = "PI-RequestingParticipant", required = false) String ispbSolicitante,
            @RequestHeader(value = "PI-EndToEndId", required = false) String endToEndId) {
        return dictService.consultar(chave, ispbSolicitante, endToEndId)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                // Mesmo corpo do exemplo NotFound da API do DICT (bacen/pix-dict-api, responses.yaml)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.parseMediaType("application/problem+xml"))
                        .body("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                                + "<problem xmlns=\"urn:ietf:rfc:7807\">\n"
                                + "  <type>https://dict.pi.rsfn.net.br/api/v1/error/NotFound</type>\n"
                                + "  <title>Not found</title>\n"
                                + "  <status>404</status>\n"
                                + "  <detail>Entry associated with given key does not exist</detail>\n"
                                + "</problem>\n"));
    }
}
