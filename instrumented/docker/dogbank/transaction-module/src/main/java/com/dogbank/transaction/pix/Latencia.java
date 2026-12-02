package com.dogbank.transaction.pix;

import java.util.concurrent.ThreadLocalRandom;

/** Pausas curtas para cada etapa ter duração própria no waterfall do trace. */
final class Latencia {

    private Latencia() {
    }

    static void entre(int minMs, int maxMs) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(minMs, maxMs + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
