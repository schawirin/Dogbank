package com.dogbank.transaction.pix;

import io.opentelemetry.api.trace.Span;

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

    public static void put(String chave, double valor) {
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
}
