package com.arcflow.gateway.cache;

import com.arcflow.gateway.config.CacheProperties;
import com.arcflow.gateway.model.ChatChoice;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;
import com.arcflow.gateway.model.ChatMessage;
import com.arcflow.gateway.model.Usage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SemanticCacheTest {

    private SemanticCache cache(int capacity, long ttlMs, double threshold) {
        return new SemanticCache(new CacheProperties(true, Duration.ofMillis(ttlMs), capacity, threshold));
    }

    private ChatCompletionRequest req(String content) {
        return new ChatCompletionRequest("gw-auto", List.of(new ChatMessage("user", content)), false, null, null);
    }

    private ChatCompletionResponse resp(String text) {
        return new ChatCompletionResponse("id-1", "chat.completion", 0, "gw-auto",
                List.of(new ChatChoice(0, new ChatMessage("assistant", text), "stop")), Usage.of(5, 5));
    }

    @Test
    @DisplayName("精确命中：同问题第二次直接返回缓存与原供应商")
    void exactHit() {
        SemanticCache cache = cache(10, 60_000, 0.9);
        cache.put(req("介绍一下备份策略"), resp("答案"), "mock-primary");

        var hit = cache.lookup(req("介绍一下备份策略"));

        assertTrue(hit.isPresent());
        assertEquals("mock-primary", hit.get().provider());
    }

    @Test
    @DisplayName("相似命中：近似问法达到阈值也命中")
    void similarHit() {
        SemanticCache cache = cache(10, 60_000, 0.85);
        cache.put(req("介绍一下备份策略"), resp("答案"), "mock-primary");

        assertTrue(cache.lookup(req("介绍下备份策略")).isPresent(), "只少一个字应命中");
    }

    @Test
    @DisplayName("不相似不命中：不同主题低于阈值")
    void dissimilarMiss() {
        SemanticCache cache = cache(10, 60_000, 0.85);
        cache.put(req("介绍一下备份策略"), resp("答案"), "mock-primary");

        assertTrue(cache.lookup(req("今天天气怎么样")).isEmpty());
    }

    @Test
    @DisplayName("TTL 过期后不命中")
    void ttlExpiry() throws Exception {
        SemanticCache cache = cache(10, 200, 0.9);
        cache.put(req("介绍一下备份策略"), resp("答案"), "mock-primary");

        Thread.sleep(300);

        assertTrue(cache.lookup(req("介绍一下备份策略")).isEmpty());
    }

    @Test
    @DisplayName("LRU 逐出：超出容量时最久未访问条目被淘汰")
    void lruEviction() {
        SemanticCache cache = cache(2, 60_000, 0.95);
        cache.put(req("数据库索引优化"), resp("a"), "p");
        cache.put(req("消息队列削峰填谷"), resp("b"), "p");
        cache.put(req("前端渲染性能调优"), resp("c"), "p");

        assertTrue(cache.lookup(req("数据库索引优化")).isEmpty(), "最早条目应被逐出");
        assertTrue(cache.lookup(req("前端渲染性能调优")).isPresent());
    }

    @Test
    @DisplayName("流式与高温请求不参与缓存")
    void notCacheable() {
        SemanticCache cache = cache(10, 60_000, 0.9);
        ChatCompletionRequest streaming = new ChatCompletionRequest(
                "gw-auto", List.of(new ChatMessage("user", "x")), true, null, null);
        ChatCompletionRequest hot = new ChatCompletionRequest(
                "gw-auto", List.of(new ChatMessage("user", "x")), false, 1.2, null);
        ChatCompletionRequest cool = new ChatCompletionRequest(
                "gw-auto", List.of(new ChatMessage("user", "x")), false, 0.5, null);

        assertFalse(cache.cacheable(streaming));
        assertFalse(cache.cacheable(hot));
        assertTrue(cache.cacheable(cool));
    }
}
