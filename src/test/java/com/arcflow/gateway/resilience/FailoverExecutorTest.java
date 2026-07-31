package com.arcflow.gateway.resilience;

import com.arcflow.gateway.config.GatewayProperties;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatMessage;
import com.arcflow.gateway.provider.MockProvider;
import com.arcflow.gateway.provider.ProviderRegistry;
import com.arcflow.gateway.routing.ProviderStats;
import com.arcflow.gateway.routing.Router;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailoverExecutorTest {

    private ProviderRegistry registry;
    private CircuitBreakerManager breakers;
    private Router router;
    private FailoverExecutor failover;
    private MockProvider primary;
    private MockProvider fallback;

    @BeforeEach
    void setUp() {
        GatewayProperties properties = new GatewayProperties(
                List.of(
                        new GatewayProperties.ProviderConfig(
                                "mock-primary", "mock", null, null, List.of("gw-auto"), 0.2, 5, null),
                        new GatewayProperties.ProviderConfig(
                                "mock-fallback", "mock", null, null, List.of("gw-auto"), 0.5, 10, null)),
                new GatewayProperties.CircuitBreakerProps(8, 4, 50f, Duration.ofSeconds(5), 2));
        registry = new ProviderRegistry(properties);
        ProviderStats stats = new ProviderStats();
        breakers = new CircuitBreakerManager(properties, stats);
        router = new Router(registry, stats, breakers);
        failover = new FailoverExecutor(breakers, stats);
        primary = (MockProvider) registry.byName("mock-primary").orElseThrow();
        fallback = (MockProvider) registry.byName("mock-fallback").orElseThrow();
    }

    @Test
    @DisplayName("主选故障时透明降级到次优，客户端拿到成功结果")
    void failsOverToFallback() {
        primary.setFailing(true);

        var attempt = failover.complete(router.rank("gw-auto"), request());

        assertEquals("mock-fallback", attempt.provider());
        assertTrue(attempt.degraded());
        assertNotNull(attempt.result().choices().get(0).message().content());
    }

    @Test
    @DisplayName("连续失败触发熔断后，主选被零成本跳过（不再实际调用）")
    void openCircuitSkipsPrimaryWithoutCalling() {
        primary.setFailing(true);
        for (int i = 0; i < 5; i++) {
            failover.complete(router.rank("gw-auto"), request());
        }
        assertEquals(CircuitBreaker.State.OPEN, breakers.of("mock-primary").getState());

        int callsBefore = primary.calls();
        var attempt = failover.complete(router.rank("gw-auto"), request());

        assertEquals("mock-fallback", attempt.provider());
        assertEquals(callsBefore, primary.calls());
    }

    @Test
    @DisplayName("全部供应商失败时抛 GatewayUpstreamException（映射为 502）")
    void throwsWhenAllFail() {
        primary.setFailing(true);
        fallback.setFailing(true);

        assertThrows(GatewayUpstreamException.class,
                () -> failover.complete(router.rank("gw-auto"), request()));
    }

    @Test
    @DisplayName("流式开流失败同样可降级，首块来自次优供应商")
    void streamFailover() {
        primary.setFailing(true);

        var opened = failover.openStream(router.rank("gw-auto"), request());

        assertEquals("mock-fallback", opened.provider());
        assertTrue(opened.degraded());
        assertNotNull(opened.first());
    }

    private ChatCompletionRequest request() {
        return new ChatCompletionRequest(
                "gw-auto", List.of(new ChatMessage("user", "你好")), false, null, null);
    }
}
