package com.dogbank.transaction.exception;

import com.dogbank.transaction.controller.TransactionController;
import com.dogbank.transaction.pix.PixErro;
import com.dogbank.transaction.pix.Tags;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Erros do PIX no padrão RFC 7807 (application/problem+json), no estilo da API Pix do Banco
 * Central: type = https://dogbank.dog/api/v1/error/&lt;TipoErro&gt;, title, status, detail.
 * Mantém "error" e "errorCode" porque o app e os dashboards ainda leem esses campos.
 */
@RestControllerAdvice(assignableTypes = TransactionController.class)
public class PixProblemHandler {

    private static final String TIPO_BASE = "https://dogbank.dog/api/v1/error/";
    public static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<Map<String, Object>> falhaNoPix(RuntimeException e) {
        Map<String, Object> erro = PixErro.atual(false);
        String codigo = erro != null ? texto(erro.get("codigo")) : null;
        String tipo = erro != null ? texto(erro.get("tipo")) : null;
        String conector = erro != null ? texto(erro.get("codigoConector")) : null;
        String detalhe = e.getMessage() != null ? e.getMessage() : "Erro inesperado";
        // O código do conector é mais específico que o BC_HTTP_ERROR que fica no erro_codigo
        Problema p = classificar(conector != null ? conector : codigo, tipo, detalhe);

        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("type", TIPO_BASE + p.tipoErro);
        corpo.put("title", p.titulo);
        corpo.put("status", p.status.value());
        corpo.put("detail", detalhe);
        corpo.put("codigo", codigo != null ? codigo : p.tipoErro);
        String e2e = MDC.get("pix_end_to_end_id");
        if (e2e != null) {
            corpo.put("endToEndId", e2e);
        }
        if (erro != null && erro.get("spi") != null) {
            corpo.put("spi", erro.get("spi"));
        }
        if (conector != null) {
            corpo.put("codigoConector", conector);
        }
        corpo.put("horario", Instant.now().toString());
        // Compatibilidade com o app e com os monitores (erro_codigo)
        corpo.put("error", detalhe);
        corpo.put("errorCode", codigo != null ? codigo : p.tipoErro);

        Tags.put("pix.problem.type", TIPO_BASE + p.tipoErro);
        Tags.put("pix.problem.title", p.titulo);
        return ResponseEntity.status(p.status).contentType(PROBLEM_JSON).body(corpo);
    }

    private static Problema classificar(String codigo, String tipo, String detalhe) {
        String c = codigo != null ? codigo.toUpperCase() : "";
        String t = tipo != null ? tipo.toUpperCase() : "";
        String d = detalhe.toUpperCase();
        if (t.equals("TIMEOUT") || c.contains("TIMEOUT") || d.contains("TIMEOUT")) {
            return new Problema("IndisponibilidadePorTempoEsgotado", "Tempo esgotado", HttpStatus.GATEWAY_TIMEOUT);
        }
        if (d.contains("SENHA")) {
            return new Problema("SenhaInvalida", "Senha inválida", HttpStatus.UNAUTHORIZED);
        }
        if (t.equals("BLOQUEIO") || d.contains("BLOQUEAD")) {
            return new Problema("AcessoNegado", "Acesso negado", HttpStatus.FORBIDDEN);
        }
        if (t.equals("SALDO") || c.contains("SALDO")) {
            return new Problema("SaldoInsuficiente", "Saldo insuficiente", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        if (c.contains("LIMIT")) {
            return new Problema("LimiteExcedido", "Limite excedido", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        if (c.equals("DICT_INDISPONIVEL")) {
            return new Problema("ServicoIndisponivel", "Serviço indisponível", HttpStatus.SERVICE_UNAVAILABLE);
        }
        if (c.startsWith("CONSULTA_DICT")) {
            return new Problema("ConsultaChaveInvalida", "Consulta da chave inválida", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        if (c.contains("NAO_ENCONTRADA") || c.contains("DESTINATARIO-INVALIDO") || d.contains("NÃO ENCONTRADA")) {
            return new Problema("ChaveNaoEncontrada", "Não encontrado", HttpStatus.NOT_FOUND);
        }
        if (c.equals("TRANSFERENCIA_PARA_SI_MESMO")) {
            return new Problema("RequisicaoInvalida", "Requisição inválida", HttpStatus.BAD_REQUEST);
        }
        if (t.equals("BANCO_CENTRAL")) {
            if (c.contains("INTERNAL") || c.contains("INTERNO") || c.contains("COMMUNICATION") || c.equals("BC_HTTP_ERROR")) {
                return new Problema("FalhaNoSpi", "Falha na comunicação com o SPI", HttpStatus.BAD_GATEWAY);
            }
            return new Problema("PixRejeitado", "PIX rejeitado", HttpStatus.UNPROCESSABLE_ENTITY);
        }
        return new Problema("ErroInternoDoServidor", "Erro interno do servidor", HttpStatus.INTERNAL_SERVER_ERROR);
    }

    private static String texto(Object valor) {
        return valor == null ? null : String.valueOf(valor);
    }

    private static final class Problema {
        final String tipoErro;
        final String titulo;
        final HttpStatus status;

        Problema(String tipoErro, String titulo, HttpStatus status) {
            this.tipoErro = tipoErro;
            this.titulo = titulo;
            this.status = status;
        }
    }
}
