package com.dogbank.bancocentral.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Para onde vai o PIX de R$ 150 (cenário tail spans):
 * - "datadog": SPI com o SDK do Datadog (a cauda aparece no trace);
 * - "otel": SPI com OpenTelemetry, atrás de um Collector com tail sampling (a cauda some).
 * Todos os outros valores seguem sempre para o SPI padrão. Troca em tempo de execução,
 * sem reiniciar nada (ver tail-spans.sh).
 */
@Service
public class RotaSpiService {

    public static final double VALOR_CENARIO = 150.00;

    private final AtomicReference<String> rotaCenario;

    public RotaSpiService(@Value("${spi.rota150:datadog}") String rotaInicial) {
        this.rotaCenario = new AtomicReference<>(normalizar(rotaInicial));
    }

    public String rota() {
        return rotaCenario.get();
    }

    public String definir(String destino) {
        String rota = normalizar(destino);
        rotaCenario.set(rota);
        return rota;
    }

    public boolean ehCenario(double valor) {
        return Math.abs(valor - VALOR_CENARIO) < 0.001;
    }

    public String urlSpi(double valor, String urlPadrao, String urlOtel) {
        if (ehCenario(valor) && "otel".equals(rotaCenario.get()) && urlOtel != null && !urlOtel.isBlank()) {
            return urlOtel;
        }
        return urlPadrao;
    }

    private static String normalizar(String rota) {
        return rota != null && "otel".equalsIgnoreCase(rota.trim()) ? "otel" : "datadog";
    }
}
