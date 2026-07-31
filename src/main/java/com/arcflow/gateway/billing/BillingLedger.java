package com.arcflow.gateway.billing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

/** 账本（对账的"实收"一方）：消费账单事件落账，requestId 唯一约束保证消费幂等 */
@Component
public class BillingLedger {

    private static final Logger log = LoggerFactory.getLogger(BillingLedger.class);

    private final Map<String, UsageEvent> entries = new LinkedHashMap<>();
    private final AtomicLong duplicatesBlocked = new AtomicLong();

    /** @return true=入账；false=重复事件被幂等挡下 */
    public synchronized boolean apply(UsageEvent event) {
        if (entries.containsKey(event.requestId())) {
            duplicatesBlocked.incrementAndGet();
            log.info("账单事件重复投递被幂等挡下 requestId={}", event.requestId());
            return false;
        }
        entries.put(event.requestId(), event);
        return true;
    }

    public synchronized List<UsageEvent> entries() {
        return List.copyOf(entries.values());
    }

    public synchronized boolean contains(String requestId) {
        return entries.containsKey(requestId);
    }

    public long duplicatesBlocked() {
        return duplicatesBlocked.get();
    }

    public synchronized Map<String, Object> summary() {
        double totalCost = entries.values().stream().mapToDouble(UsageEvent::cost).sum();
        long totalTokens = entries.values().stream().mapToLong(UsageEvent::totalTokens).sum();
        Map<String, Double> costByApp = new TreeMap<>();
        Map<String, Double> costByProvider = new TreeMap<>();
        for (UsageEvent e : entries.values()) {
            costByApp.merge(e.appName(), e.cost(), Double::sum);
            costByProvider.merge(e.provider(), e.cost(), Double::sum);
        }
        return Map.of(
                "entries", entries.size(),
                "total_tokens", totalTokens,
                "total_cost", round(totalCost),
                "cost_by_app", costByApp,
                "cost_by_provider", costByProvider,
                "duplicates_blocked", duplicatesBlocked.get());
    }

    private double round(double value) {
        return Math.round(value * 1_000_000) / 1_000_000.0;
    }
}
