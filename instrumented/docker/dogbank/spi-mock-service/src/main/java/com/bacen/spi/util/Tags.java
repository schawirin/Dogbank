package com.bacen.spi.util;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;

/**
 * Atributos de negócio no span ativo, pela API do OpenTelemetry.
 *
 * Funciona com os dois agentes que esta imagem pode carregar:
 * - agente OpenTelemetry (TRACER=otel): API nativa;
 * - agente Datadog (TRACER=datadog): com DD_TRACE_OTEL_ENABLED=true, o dd-java-agent
 *   liga a API do OpenTelemetry aos spans dele.
 * Sem agente, as chamadas viram no-op. Nada aqui pode quebrar o fluxo do PIX.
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
