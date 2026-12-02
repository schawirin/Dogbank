package com.bacen.spi.controller;

import com.bacen.spi.service.PspRecebedorService;
import com.bacen.spi.util.Campos;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * PSP recebedor simulado (aparece como "psp-recebedor" quando este mock roda nesse papel).
 * O SPI encaminha a pacs.008 para cá e espera a pacs.002 de resposta.
 */
@RestController
@RequestMapping("/api/psp")
public class PspRecebedorController {

    private final PspRecebedorService pspRecebedor;

    public PspRecebedorController(PspRecebedorService pspRecebedor) {
        this.pspRecebedor = pspRecebedor;
    }

    @PostMapping("/pacs008")
    public ResponseEntity<Map<String, Object>> receberPacs008(@RequestBody Map<String, Object> pacs008) {
        String endToEndId = Campos.texto(pacs008.get("endToEndId"), "E-SEM-ID");
        String participante = Campos.texto(pacs008.get("participanteRecebedor"), "PSP-EXTERNO");
        double valor = Campos.numero(pacs008.get("amount"));

        pspRecebedor.validarConta(endToEndId, participante, valor);
        String lancamento = pspRecebedor.creditar(endToEndId, participante, valor);

        Map<String, Object> pacs002 = new LinkedHashMap<>();
        pacs002.put("mensagem", "pacs.002");
        pacs002.put("endToEndId", endToEndId);
        pacs002.put("status", "ACSC");
        pacs002.put("participante", participante);
        pacs002.put("lancamento", lancamento);
        return ResponseEntity.ok(pacs002);
    }
}
