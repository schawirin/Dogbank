package com.dogbank.investment.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.annotation.PreDestroy;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Explicit experimental treatment: one bounded enqueue per successful trade or committed investment. */
@Component
public class AsyncInvestmentMetrics {
    private final boolean enabled;
    private record Metric(String kind, String instrument) { }
    private final ArrayBlockingQueue<Metric> queue = new ArrayBlockingQueue<>(4096);
    private final AtomicLong accepted = new AtomicLong();
    private final AtomicLong sent = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();
    private DatagramSocket socket;
    private Thread worker;
    private volatile boolean running;
    private final String experimentTags = ",study_id:" + System.getenv().getOrDefault("LAB_STUDY_ID", "manual")
        + ",round_id:" + System.getenv().getOrDefault("LAB_RUN_ID", "manual")
        + ",scenario:async-metrics,engine:exchange-core-0.5.3";

    public AsyncInvestmentMetrics(
        @Value("${lab.metrics.async-enabled:false}") boolean enabled,
        @Value("${DD_AGENT_HOST:localhost}") String host,
        @Value("${DD_DOGSTATSD_PORT:8125}") int port
    ) throws Exception {
        this.enabled = enabled;
        if (enabled) {
            InetAddress address = InetAddress.getByName(host);
            socket = new DatagramSocket();
            running = true;
            worker = new Thread(() -> export(address, port), "investment-metrics-exporter");
            worker.setDaemon(true);
            worker.start();
        }
    }

    public void recordCommittedInvestment(String productCode) {
        record("investment", productCode);
    }

    public void recordTrade(String symbol) {
        record("trade", symbol);
    }

    private void record(String kind, String instrument) {
        if (!enabled) return;
        // offer does not wait for queue space; its internal lock still has a cost.
        if (queue.offer(new Metric(kind, instrument))) accepted.incrementAndGet();
        else dropped.incrementAndGet();
    }

    private void export(InetAddress address, int port) {
        while (running || !queue.isEmpty()) {
            try {
                Metric metric = queue.poll(200, TimeUnit.MILLISECONDS);
                if (metric == null) continue;
                byte[] bytes = ("dogbank.lab.executions:1|c|#instrument:" + metric.instrument() + ",kind:" + metric.kind()
                    + ",service:dogbank-latency-investment,env:latency-lab" + experimentTags).getBytes(StandardCharsets.UTF_8);
                socket.send(new DatagramPacket(bytes, bytes.length, address, port));
                sent.incrementAndGet();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception failure) {
                errors.incrementAndGet();
            }
        }
    }

    public Map<String, Object> snapshot() {
        return Map.of("enabled", enabled, "queue_depth", queue.size(), "accepted", accepted.get(),
            "sent", sent.get(), "dropped", dropped.get(), "send_errors", errors.get());
    }

    @PreDestroy
    public void close() throws InterruptedException {
        running = false;
        if (worker != null) {
            worker.join(1500);
            if (worker.isAlive()) worker.interrupt();
        }
        if (socket != null) socket.close();
    }
}
