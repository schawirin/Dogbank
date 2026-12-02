package com.bacen.spi.util;

import java.util.concurrent.ThreadLocalRandom;

/** Pausas curtas para cada etapa ter duração própria no waterfall do trace. */
public final class Latencia {

    private Latencia() {
    }

    public static void entre(int minMs, int maxMs) {
        dormir(ThreadLocalRandom.current().nextInt(minMs, maxMs + 1));
    }

    public static void dormir(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
