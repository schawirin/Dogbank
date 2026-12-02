package com.dogbank.bancocentral.util;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;

/**
 * Atributos de negócio no span ativo, pela API do OpenTelemetry. Com o agente Datadog
 * exige DD_TRACE_OTEL_ENABLED=true; sem agente, vira no-op. Nada aqui pode quebrar o PIX.
 */
public final class Tags {

    private Tags() {
    }

    public static void put(String chave, String valor) {
        if (valor == null) {
            return;
        }
        try {
            Span.current().setAttribute(chave, valor);
        } catch (Throwable ignorado) {
            // telemetria nunca derruba o PIX
        }
    }

    public static void put(String chave, long valor) {
        try {
            Span.current().setAttribute(chave, valor);
        } catch (Throwable ignorado) {
            // telemetria nunca derruba o PIX
        }
    }

    public static void put(String chave, boolean valor) {
        try {
            Span.current().setAttribute(chave, valor);
        } catch (Throwable ignorado) {
            // telemetria nunca derruba o PIX
        }
    }

    /** Marca o span ativo com erro (usado na divergência de liquidação). */
    public static void erro(String mensagem) {
        try {
            Span.current().setStatus(StatusCode.ERROR, mensagem);
        } catch (Throwable ignorado) {
            // telemetria nunca derruba o PIX
        }
    }
}
