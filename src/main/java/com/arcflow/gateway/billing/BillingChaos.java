package com.arcflow.gateway.billing;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** 故障注入：丢弃接下来 N 个账单事件（模拟通道丢消息），用于演示对账兜底 */
@Component
public class BillingChaos {

    private final AtomicInteger dropNext = new AtomicInteger();
    private final AtomicLong totalDropped = new AtomicLong();

    public void dropNext(int n) {
        dropNext.set(Math.max(0, n));
    }

    public boolean shouldDrop() {
        while (true) {
            int current = dropNext.get();
            if (current <= 0) {
                return false;
            }
            if (dropNext.compareAndSet(current, current - 1)) {
                totalDropped.incrementAndGet();
                return true;
            }
        }
    }

    public int pendingDrops() {
        return dropNext.get();
    }

    public long totalDropped() {
        return totalDropped.get();
    }
}
