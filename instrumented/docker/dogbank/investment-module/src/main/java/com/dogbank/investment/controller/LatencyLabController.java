package com.dogbank.investment.controller;

import com.dogbank.investment.service.AsyncInvestmentMetrics;
import com.dogbank.investment.service.ExchangeCoreVenue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.lang.management.ManagementFactory;
import java.util.Map;

@RestController
@RequestMapping("/api/latency")
public class LatencyLabController {
    private final AsyncInvestmentMetrics metrics;

    private final ExchangeCoreVenue venue;
    public LatencyLabController(AsyncInvestmentMetrics metrics, ExchangeCoreVenue venue) { this.metrics = metrics; this.venue = venue; }

    @GetMapping("/status")
    public Map<String, Object> status() {
        boolean sdk = ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .anyMatch(argument -> argument.equals("-javaagent:/opt/datadog/dd-java-agent.jar"));
        long agents = ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
            .filter(argument -> argument.startsWith("-javaagent:")).count();
        return Map.of("mode", System.getenv().getOrDefault("LAB_MODE", "demo"),
            "java_agent_loaded", sdk, "java_agent_count", agents,
            "trace_rate_limit", System.getenv().getOrDefault("DD_TRACE_RATE_LIMIT", "default"),
            "async_metrics", metrics.snapshot(), "engine", venue.snapshot());
    }
}
