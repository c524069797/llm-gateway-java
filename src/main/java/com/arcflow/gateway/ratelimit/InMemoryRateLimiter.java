package com.arcflow.gateway.ratelimit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 内存限流实现（单实例语义）。令牌桶：容量 = rpm，补充速率 = rpm/60000 每毫秒；
 * TPM：固定分钟窗口计数，惰性清理过期窗口。
 */
public class InMemoryRateLimiter implements RateLimiter {

    private static final class Bucket {
        double tokens;
        long lastRefillMs;

        Bucket(double tokens, long lastRefillMs) {
            this.tokens = tokens;
            this.lastRefillMs = lastRefillMs;
        }
    }

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Map<String, AtomicLong> tokenWindows = new ConcurrentHashMap<>();

    @Override
    public Decision tryAcquireRequest(String apiKey, int rpm) {
        long now = System.currentTimeMillis();
        double refillPerMs = rpm / 60000.0;
        Bucket bucket = buckets.computeIfAbsent(apiKey, k -> new Bucket(rpm, now));
        synchronized (bucket) {
            bucket.tokens = Math.min(rpm, bucket.tokens + (now - bucket.lastRefillMs) * refillPerMs);
            bucket.lastRefillMs = now;
            if (bucket.tokens >= 1) {
                bucket.tokens -= 1;
                return Decision.ok();
            }
            long waitMs = (long) Math.ceil((1 - bucket.tokens) / refillPerMs);
            return Decision.rejected(waitMs / 1000 + 1);
        }
    }

    @Override
    public boolean hasTokenBudget(String apiKey, int tpm) {
        return currentWindow(apiKey).get() < tpm;
    }

    @Override
    public void recordTokens(String apiKey, int tokens) {
        currentWindow(apiKey).addAndGet(tokens);
    }

    private AtomicLong currentWindow(String apiKey) {
        long minute = System.currentTimeMillis() / 60000;
        String windowKey = apiKey + ":" + minute;
        AtomicLong counter = tokenWindows.computeIfAbsent(windowKey, k -> new AtomicLong());
        // 惰性清理：只保留当前与上一分钟窗口
        tokenWindows.keySet().removeIf(key -> {
            int idx = key.lastIndexOf(':');
            long m = Long.parseLong(key.substring(idx + 1));
            return m < minute - 1;
        });
        return counter;
    }
}
