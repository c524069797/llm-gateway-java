package com.arcflow.gateway.resilience;

import com.arcflow.gateway.config.GatewayProperties;
import com.arcflow.gateway.routing.ProviderStats;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 每个供应商一个熔断器实例，手动装配（不走注解/AOP），参数来自 gateway.circuit-breaker.*。
 */
@Component
public class CircuitBreakerManager {

    private final CircuitBreakerRegistry registry;
    private final ProviderStats stats;

    public CircuitBreakerManager(GatewayProperties properties, ProviderStats stats) {
        this.stats = stats;
        GatewayProperties.CircuitBreakerProps props = properties.circuitBreaker() != null
                ? properties.circuitBreaker()
                : new GatewayProperties.CircuitBreakerProps(null, null, null, null, null);
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(props.windowSize())
                .minimumNumberOfCalls(props.minCalls())
                .failureRateThreshold(props.failureRate())
                .waitDurationInOpenState(props.openWait())
                .permittedNumberOfCallsInHalfOpenState(props.halfOpenCalls())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .build();
        this.registry = CircuitBreakerRegistry.of(config);
    }

    public CircuitBreaker of(String providerName) {
        boolean existed = registry.find(providerName).isPresent();
        CircuitBreaker breaker = registry.circuitBreaker(providerName);
        if (!existed) {
            breaker.getEventPublisher().onStateTransition(event -> {
                if (event.getStateTransition().getToState() == CircuitBreaker.State.CLOSED) {
                    stats.reset(providerName);
                }
            });
        }
        return breaker;
    }

    public Map<String, String> states() {
        Map<String, String> result = new LinkedHashMap<>();
        registry.getAllCircuitBreakers()
                .forEach(cb -> result.put(cb.getName(), cb.getState().name()));
        return result;
    }
}
