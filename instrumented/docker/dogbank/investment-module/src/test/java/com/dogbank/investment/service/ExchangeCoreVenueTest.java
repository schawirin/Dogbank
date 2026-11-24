package com.dogbank.investment.service;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class ExchangeCoreVenueTest {
    @Test void fillsBuyAndSellThroughMatchingAndConservesBalances() throws Exception {
        try (var venue = new ExchangeCoreVenue()) {
            var buy = venue.execute("DDOG", "BUY", 3, new BigDecimal("184.3800"));
            var sell = venue.execute("DDOG", "SELL", 2, new BigDecimal("190.1250"));
            assertEquals(3, buy.quantity()); assertEquals(new BigDecimal("553.14"), buy.grossValue());
            assertEquals(new BigDecimal("190.1250"), sell.price());
            assertNotEquals(buy.orderId(), buy.matchedOrderId());
            assertNull(buy.engineCommandLatencyMs()); assertNull(buy.venueLatencyMs());
            assertEquals(false, venue.snapshot().get("internal_timings_enabled"));
            assertTrue(venue.bookEmpty("DDOG")); assertTrue(venue.balancesConserved());
        }
    }

    @Test void concurrentRequestsHaveUniqueFillsAndNoResidualOrders() throws Exception {
        try (var venue = new ExchangeCoreVenue(); var pool = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<java.util.concurrent.Future<ExchangeCoreVenue.Fill>>();
            for (int i = 0; i < 40; i++) {
                final boolean buy = i % 2 == 0;
                futures.add(pool.submit(() -> venue.execute("NVDA", buy ? "BUY" : "SELL", 1, new BigDecimal("100.00"))));
            }
            var ids = new java.util.HashSet<Long>();
            for (var future : futures) assertTrue(ids.add(future.get().orderId()));
            assertEquals(40, ids.size()); assertTrue(venue.bookEmpty("NVDA")); assertTrue(venue.balancesConserved());
        }
    }

    @Test void invalidOrdersNeverBecomeExecutions() throws Exception {
        try (var venue = new ExchangeCoreVenue()) {
            assertThrows(IllegalArgumentException.class, () -> venue.execute("DDOG", "BUY", 0, BigDecimal.ONE));
            assertThrows(IllegalArgumentException.class, () -> venue.execute("DDOG", "BUY", 1, new BigDecimal("0.00001")));
            assertEquals(0L, venue.snapshot().get("executions")); assertTrue(venue.balancesConserved());
        }
    }

    @Test void timerDiagnosticPreservesMatchingAndExplicitlyEnablesTimers() throws Exception {
        try (var venue = new ExchangeCoreVenue(true)) {
            var fill = venue.execute("DDOG", "BUY", 1, new BigDecimal("100.00"));
            assertNotNull(fill.engineCommandLatencyMs());
            assertTrue(fill.engineCommandLatencyMs() >= 0);
            assertTrue(fill.venueLatencyMs() >= fill.engineCommandLatencyMs());
            assertTrue(venue.bookEmpty("DDOG")); assertTrue(venue.balancesConserved());
            assertEquals(true, venue.snapshot().get("internal_timings_enabled"));
        }
    }
}
