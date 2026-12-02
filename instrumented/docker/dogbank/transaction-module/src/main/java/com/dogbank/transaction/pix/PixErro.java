package com.dogbank.transaction.pix;

import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Motivo da falha do PIX guardado na própria requisição HTTP, para o handler de erros montar
 * a resposta RFC 7807 (codigo, tipo e o que veio do SPI: txSts, rsnCd, orgtr...). Fora de uma
 * requisição (consumidores, jobs) não faz nada.
 */
public final class PixErro {

    private static final String ATRIBUTO = "dogbank.pix.erro";

    private PixErro() {
    }

    public static void registrar(String codigo, String tipo, String mensagem) {
        Map<String, Object> erro = atual(true);
        if (erro == null) {
            return;
        }
        erro.put("codigo", codigo);
        erro.put("tipo", tipo);
        erro.put("mensagem", mensagem);
    }

    /** Código de erro do bancocentral-service (PIX-LIMITE-EXCEDIDO, SPI-TIMEOUT...), para classificar. */
    public static void conector(String codigo) {
        Map<String, Object> erro = atual(true);
        if (erro != null) {
            erro.put("codigoConector", codigo);
        }
    }

    /** Campos da resposta do SPI repassados pelo bancocentral-service (txSts, rsnCd, orgtr...). */
    public static void spi(Map<?, ?> pix) {
        Map<String, Object> erro = atual(true);
        if (erro == null || pix == null) {
            return;
        }
        Map<String, Object> copia = new LinkedHashMap<>();
        pix.forEach((k, v) -> copia.put(String.valueOf(k), v));
        erro.put("spi", copia);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> atual(boolean criar) {
        RequestAttributes req = RequestContextHolder.getRequestAttributes();
        if (req == null) {
            return null;
        }
        Object valor = req.getAttribute(ATRIBUTO, RequestAttributes.SCOPE_REQUEST);
        if (valor == null && criar) {
            valor = new LinkedHashMap<String, Object>();
            req.setAttribute(ATRIBUTO, valor, RequestAttributes.SCOPE_REQUEST);
        }
        return (Map<String, Object>) valor;
    }
}
