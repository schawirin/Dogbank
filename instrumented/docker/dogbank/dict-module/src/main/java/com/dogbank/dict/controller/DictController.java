package com.dogbank.dict.controller;

import com.dogbank.dict.service.DictBacenClient.DictIndisponivelException;
import com.dogbank.dict.service.DictConsultaService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * API da fintech para consulta de chave Pix.
 *   POST /api/dict/consultas              app: o cliente digitou a chave
 *   GET  /api/dict/consultas/{endToEndId} transaction-service: o cliente confirmou o PIX
 */
@RestController
@RequestMapping("/api/dict")
public class DictController {

    private static final Logger log = LoggerFactory.getLogger(DictController.class);

    private final DictConsultaService consultas;

    public DictController(DictConsultaService consultas) {
        this.consultas = consultas;
    }

    @PostMapping("/consultas")
    public ResponseEntity<Map<String, Object>> consultar(@RequestBody Map<String, Object> pedido) {
        Object chave = pedido.get("chave");
        if (chave == null || String.valueOf(chave).isBlank()) {
            return erro(HttpStatus.BAD_REQUEST, "CHAVE_OBRIGATORIA", "Informe a chave Pix");
        }
        String cpfPagador = pedido.get("cpfPagador") != null ? String.valueOf(pedido.get("cpfPagador")) : null;
        Long contaOrigemId = pedido.get("contaOrigemId") instanceof Number
                ? ((Number) pedido.get("contaOrigemId")).longValue() : null;
        return consultas.consultar(String.valueOf(chave), cpfPagador, contaOrigemId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> erro(HttpStatus.NOT_FOUND, "CHAVE_NAO_ENCONTRADA",
                        "Chave Pix não encontrada. Confira a chave e tente de novo."));
    }

    @GetMapping("/consultas/{endToEndId}")
    public ResponseEntity<Map<String, Object>> buscar(@PathVariable String endToEndId) {
        return consultas.buscarConsulta(endToEndId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> erro(HttpStatus.NOT_FOUND, "CONSULTA_EXPIRADA",
                        "A consulta da chave expirou. Consulte a chave de novo."));
    }

    @ExceptionHandler(DictIndisponivelException.class)
    public ResponseEntity<Map<String, Object>> dictForaDoAr(DictIndisponivelException e) {
        log.error("🔑 [DICT] DICT do Banco Central não respondeu: {}", e.getMessage());
        return erro(HttpStatus.SERVICE_UNAVAILABLE, "DICT_INDISPONIVEL",
                "Não foi possível consultar a chave agora. Tente de novo em instantes.");
    }

    /** RFC 7807 (application/problem+json), no estilo da API Pix. "codigo" e "mensagem" ficam por compatibilidade. */
    private static ResponseEntity<Map<String, Object>> erro(HttpStatus status, String codigo, String mensagem) {
        String tipo = codigo.equals("CHAVE_NAO_ENCONTRADA") ? "ChaveNaoEncontrada"
                : codigo.equals("CONSULTA_EXPIRADA") ? "ConsultaExpirada"
                : codigo.equals("DICT_INDISPONIVEL") ? "ServicoIndisponivel" : "RequisicaoInvalida";
        Map<String, Object> corpo = new java.util.LinkedHashMap<>();
        corpo.put("type", "https://dogbank.dog/api/v1/error/" + tipo);
        corpo.put("title", status.getReasonPhrase());
        corpo.put("status", status.value());
        corpo.put("detail", mensagem);
        corpo.put("codigo", codigo);
        corpo.put("mensagem", mensagem);
        return ResponseEntity.status(status)
                .contentType(org.springframework.http.MediaType.parseMediaType("application/problem+json"))
                .body(corpo);
    }
}
