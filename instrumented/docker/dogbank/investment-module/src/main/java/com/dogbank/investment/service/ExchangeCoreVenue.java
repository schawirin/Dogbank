package com.dogbank.investment.service;

import datadog.trace.api.Trace;
import exchange.core2.core.ExchangeApi;
import exchange.core2.core.ExchangeCore;
import exchange.core2.core.common.*;
import exchange.core2.core.common.api.*;
import exchange.core2.core.common.api.binary.BatchAddSymbolsCommand;
import exchange.core2.core.common.api.reports.TotalCurrencyBalanceReportQuery;
import exchange.core2.core.common.cmd.CommandResultCode;
import exchange.core2.core.common.cmd.OrderCommand;
import exchange.core2.core.common.config.ExchangeConfiguration;
import exchange.core2.core.common.config.PerformanceConfiguration;
import exchange.core2.core.orderbook.OrderBookDirectImpl;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import javax.annotation.PreDestroy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Real in-memory matching/risk, exclusively with synthetic funds and counterparties. */
@Service
public class ExchangeCoreVenue implements AutoCloseable {
    public static final String ENGINE = "exchange-core";
    public static final String VERSION = "0.5.3";
    private static final long MAKER = 1001, TAKER = 1002;
    private static final int USD = 840;
    private final Object gateway = new Object();
    private final Map<String, Integer> symbols = new HashMap<>();
    private final ExchangeCore core;
    private final ExchangeApi api;
    private long sequence = 10000;
    private long transaction = 1;
    private volatile long executions;
    private final boolean internalTimings;

    public record Fill(long orderId, long matchedOrderId, int quantity, BigDecimal price,
                       BigDecimal grossValue, Double engineCommandLatencyMs, Double venueLatencyMs) { }

    public ExchangeCoreVenue() throws Exception {
        this(false);
    }

    @Autowired
    public ExchangeCoreVenue(@Value("${lab.internal-timings-enabled:false}") boolean internalTimings) throws Exception {
        this.internalTimings = internalTimings;
        var performance = PerformanceConfiguration.baseBuilder().ringBufferSize(1024)
            .msgsInGroupLimit(64).orderBookFactory(OrderBookDirectImpl::new).build();
        core = ExchangeCore.builder().exchangeConfiguration(ExchangeConfiguration.defaultBuilder()
            .performanceCfg(performance).build()).resultsConsumer((command, seq) -> { }).build();
        api = core.getApi();
        core.startup();
        try {
            success(api.submitCommandAsync(ApiAddUser.builder().uid(MAKER).build()).get(5, TimeUnit.SECONDS));
            success(api.submitCommandAsync(ApiAddUser.builder().uid(TAKER).build()).get(5, TimeUnit.SECONDS));
            fund(MAKER, USD, 1_000_000_000_000_000L);
            fund(TAKER, USD, 1_000_000_000_000_000L);
            for (String symbol : new String[]{"DDOG", "NVDA", "MSFT", "AAPL", "AMZN", "GOOGL", "META", "TSLA", "AMD"}) ensureSymbol(symbol);
        } catch (Exception failure) {
            core.shutdown(5, TimeUnit.SECONDS);
            throw failure;
        }
    }

    private static void success(CommandResultCode result) {
        if (result != CommandResultCode.SUCCESS) throw new IllegalStateException("Exchange Core rejected command: " + result);
    }

    private void fund(long uid, int currency, long amount) throws Exception {
        success(api.submitCommandAsync(ApiAdjustUserBalance.builder().uid(uid).currency(currency)
            .amount(amount).transactionId(transaction++).build()).get(5, TimeUnit.SECONDS));
    }

    private int ensureSymbol(String symbol) throws Exception {
        Integer known = symbols.get(symbol);
        if (known != null) return known;
        if (symbols.size() >= 100) throw new IllegalArgumentException("Virtual venue symbol limit reached");
        int id = 2000 + symbols.size();
        var specification = CoreSymbolSpecification.builder().symbolId(id)
            .type(SymbolType.CURRENCY_EXCHANGE_PAIR).baseCurrency(id).quoteCurrency(USD)
            .baseScaleK(1).quoteScaleK(1).takerFee(0).makerFee(0).build();
        success(api.submitBinaryDataAsync(new BatchAddSymbolsCommand(specification)).get(5, TimeUnit.SECONDS));
        fund(MAKER, id, 1_000_000_000L);
        fund(TAKER, id, 1_000_000_000L);
        symbols.put(symbol, id);
        return id;
    }

    @Trace(operationName = "dogbank.trade.execute", resourceName = "exchange-core.mock-venue")
    public Fill execute(String symbol, String side, int quantity, BigDecimal referencePrice) throws Exception {
        if (symbol == null || !symbol.matches("[A-Z][A-Z0-9.\\-]{0,14}") ||
            !("BUY".equals(side) || "SELL".equals(side)) || quantity < 1 || quantity > 10000 ||
            referencePrice == null || referencePrice.signum() <= 0 || referencePrice.compareTo(new BigDecimal("1000000")) > 0) {
            throw new IllegalArgumentException("Invalid virtual venue order");
        }
        long venueStart = internalTimings ? System.nanoTime() : 0;
        synchronized (gateway) {
            int id = ensureSymbol(symbol);
            long price = referencePrice.movePointRight(4).setScale(0, RoundingMode.HALF_UP).longValueExact();
            if (price <= 0) throw new IllegalArgumentException("Price is below the venue tick size (0.0001 USD)");
            long makerId = ++sequence, takerId = ++sequence;
            OrderAction action = "BUY".equals(side) ? OrderAction.BID : OrderAction.ASK;
            // A synthetic broker supplies one opposite GTC order. No external venue is called.
            success(api.submitCommandAsync(ApiPlaceOrder.builder().uid(MAKER).orderId(makerId).symbol(id)
                .price(price).reservePrice(price).size(quantity).action(action == OrderAction.BID ? OrderAction.ASK : OrderAction.BID)
                .orderType(OrderType.GTC).build()).get(5, TimeUnit.SECONDS));
            long engineStart = internalTimings ? System.nanoTime() : 0;
            OrderCommand result = match(ApiPlaceOrder.builder().uid(TAKER).orderId(takerId).symbol(id)
                .price(price).reservePrice(price).size(quantity).action(action).orderType(OrderType.IOC).build());
            Double engineMs = internalTimings ? (System.nanoTime() - engineStart) / 1e6 : null;
            success(result.resultCode);
            long filled = 0, notional = 0;
            for (MatcherTradeEvent event = result.matcherEvent; event != null; event = event.nextEvent) {
                if (event.eventType == MatcherEventType.TRADE) {
                    if (event.matchedOrderId != makerId) throw new IllegalStateException("Unexpected virtual counterparty");
                    filled += event.size;
                    notional = Math.addExact(notional, Math.multiplyExact(event.size, event.price));
                }
            }
            if (filled != quantity) throw new IllegalStateException("Engine did not fully match the simulated order");
            executions++;
            BigDecimal gross = BigDecimal.valueOf(notional, 4);
            return new Fill(takerId, makerId, quantity, gross.divide(BigDecimal.valueOf(quantity), 4, RoundingMode.HALF_UP),
                gross.setScale(2, RoundingMode.HALF_UP), engineMs,
                internalTimings ? (System.nanoTime() - venueStart) / 1e6 : null);
        }
    }

    @Trace(operationName = "dogbank.engine.match", resourceName = "exchange-core.IOC")
    private OrderCommand match(ApiPlaceOrder order) throws Exception {
        // Only this serialized gateway submits commands; inspect the reusable result before the next command.
        return api.submitCommandAsyncFullResponse(order).get(5, TimeUnit.SECONDS);
    }

    public boolean balancesConserved() throws Exception {
        synchronized (gateway) {
            return api.processReport(new TotalCurrencyBalanceReportQuery(), 0).get(5, TimeUnit.SECONDS).isGlobalBalancesAllZero();
        }
    }

    public boolean bookEmpty(String symbol) throws Exception {
        synchronized (gateway) {
            var book = api.requestOrderBookAsync(ensureSymbol(symbol), 10).get(5, TimeUnit.SECONDS);
            return book.askSize == 0 && book.bidSize == 0;
        }
    }

    public Map<String, Object> snapshot() {
        return Map.ofEntries(Map.entry("name", ENGINE), Map.entry("version", VERSION), Map.entry("executions", executions),
            Map.entry("internal_timings_enabled", internalTimings),
            Map.entry("venue", "DOGBANK-SIMULATED"), Map.entry("wait_strategy", "BLOCKING"), Map.entry("order_book", "DIRECT"),
            Map.entry("risk_engines", 1), Map.entry("matching_engines", 1), Map.entry("journal_enabled", false), Map.entry("synthetic_liquidity", true));
    }

    @PreDestroy
    @Override
    public void close() { core.shutdown(5, TimeUnit.SECONDS); }
}
