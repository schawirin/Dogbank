package com.dogbank.investment.controller;

import com.dogbank.investment.service.AsyncInvestmentMetrics;
import com.dogbank.investment.service.ExchangeCoreVenue;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashMap;

/** Paper execution backed by Exchange Core. Portfolio display remains outside the timed service. */
@RestController
@RequestMapping("/api/trades")
public class MockTradeController {
    private final AsyncInvestmentMetrics metrics;

    private final ExchangeCoreVenue venue;
    public MockTradeController(AsyncInvestmentMetrics metrics, ExchangeCoreVenue venue) { this.metrics = metrics; this.venue = venue; }

    public static class Order {
        public String symbol;
        public String side;
        public Integer quantity;
        public BigDecimal referencePrice;
    }

    @PostMapping("/mock")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> execute(@RequestBody Order order) throws Exception {
        if (order.symbol == null || !order.symbol.matches("[A-Z][A-Z0-9.\\-]{0,14}")
            || order.side == null || !Set.of("BUY", "SELL").contains(order.side)
            || order.quantity == null || order.quantity < 1 || order.quantity > 10000
            || order.referencePrice == null || order.referencePrice.signum() <= 0
            || order.referencePrice.compareTo(new BigDecimal("1000000")) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid paper order");
        }
        ExchangeCoreVenue.Fill fill = venue.execute(order.symbol, order.side, order.quantity, order.referencePrice);
        metrics.recordTrade(order.symbol);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("executionId", "PAPER-" + fill.orderId());
        result.put("symbol", order.symbol); result.put("side", order.side); result.put("quantity", fill.quantity());
        result.put("price", fill.price()); result.put("grossValue", fill.grossValue());
        result.put("status", "FILLED"); result.put("simulated", true); result.put("executedAt", Instant.now().toString());
        result.put("venue", "DOGBANK-SIMULATED"); result.put("engine", ExchangeCoreVenue.ENGINE);
        result.put("engineVersion", ExchangeCoreVenue.VERSION); result.put("matchedOrderId", fill.matchedOrderId());
        result.put("engineCommandLatencyMs", fill.engineCommandLatencyMs()); result.put("venueLatencyMs", fill.venueLatencyMs());
        return result;
    }
}
