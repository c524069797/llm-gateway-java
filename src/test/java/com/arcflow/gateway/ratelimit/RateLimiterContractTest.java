package com.arcflow.gateway.ratelimit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 限流器契约（内存实现；Redis 实现语义一致，多实例共享计数） */
class RateLimiterContractTest {

    private final InMemoryRateLimiter limiter = new InMemoryRateLimiter();

    @Test
    @DisplayName("RPM 令牌桶：容量内允许突发，耗尽后拒绝并给出 Retry-After")
    void bucketBurstThenReject() {
        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.tryAcquireRequest("key-a", 3).allowed(), "第 " + (i + 1) + " 次应在桶容量内");
        }
        RateLimiter.Decision rejected = limiter.tryAcquireRequest("key-a", 3);
        assertFalse(rejected.allowed());
        assertTrue(rejected.retryAfterSeconds() >= 1, "拒绝时必须给出建议等待时间");
    }

    @Test
    @DisplayName("不同 API key 的桶相互隔离")
    void bucketsIsolatedPerKey() {
        for (int i = 0; i < 3; i++) {
            limiter.tryAcquireRequest("key-b", 3);
        }
        assertFalse(limiter.tryAcquireRequest("key-b", 3).allowed());
        assertTrue(limiter.tryAcquireRequest("key-c", 3).allowed(), "其他 key 不受影响");
    }

    @Test
    @DisplayName("TPM 窗口：记账后余量耗尽即拒绝")
    void tokenWindowBudget() {
        assertTrue(limiter.hasTokenBudget("key-d", 300));
        limiter.recordTokens("key-d", 299);
        assertTrue(limiter.hasTokenBudget("key-d", 300), "未打满仍放行");
        limiter.recordTokens("key-d", 10);
        assertFalse(limiter.hasTokenBudget("key-d", 300), "窗口打满即拒（事后记账，最后一笔可溢出）");
    }
}
