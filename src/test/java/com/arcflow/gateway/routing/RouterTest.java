package com.arcflow.gateway.routing;

import com.arcflow.gateway.config.GatewayProperties;
import com.arcflow.gateway.provider.ProviderRegistry;
import com.arcflow.gateway.resilience.CircuitBreakerManager;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RouterTest {

    private ProviderRegistry registry;
    private CircuitBreakerManager breakers;
    private Router router;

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
    }

    @Test
    @DisplayName("健康时低成本供应商为主选，其余按分构成降级链")
    void primaryWinsWhenHealthy() {
        var ranked = router.rank("gw-auto");

        assertEquals(2, ranked.size());
        assertEquals("mock-primary", ranked.get(0).name());
        assertEquals("mock-fallback", ranked.get(1).name());
    }

    @Test
    @DisplayName("熔断开闸后主选健康分归零，次优上位为主选")
    void fallbackWinsWhenPrimaryCircuitOpen() {
        CircuitBreaker breaker = breakers.of("mock-primary");
        for (int i = 0; i < 4; i++) {
            breaker.tryAcquirePermission();
            breaker.onError(10, TimeUnit.MILLISECONDS, new RuntimeException("boom"));
        }

        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        assertEquals(0.0, router.healthScore("mock-primary"));
        assertEquals("mock-fallback", router.rank("gw-auto").get(0).name());
    }
}
