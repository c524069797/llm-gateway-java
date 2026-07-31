package com.arcflow.gateway.billing;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 网关侧请求流水（对账的"应收"一方）：只要上游调用成功就记录，与账单通道是否丢事件无关 */
@Component
public class RequestLogStore {

    private static final int CAPACITY = 10_000;

    private final ConcurrentLinkedDeque<UsageEvent> events = new ConcurrentLinkedDeque<>();

    public void add(UsageEvent event) {
        events.addLast(event);
        while (events.size() > CAPACITY) {
            events.pollFirst();
        }
    }

    public List<UsageEvent> all() {
        return List.copyOf(events);
    }

    public Map<String, UsageEvent> byRequestId() {
        return all().stream().collect(Collectors.toMap(UsageEvent::requestId, Function.identity(), (a, b) -> a));
    }

    public double totalCost() {
        return all().stream().mapToDouble(UsageEvent::cost).sum();
    }
}
