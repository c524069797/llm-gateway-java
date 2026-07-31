package com.arcflow.gateway.routing;

import com.arcflow.gateway.provider.LlmProvider;
import com.arcflow.gateway.provider.ProviderRegistry;
import com.arcflow.gateway.resilience.CircuitBreakerManager;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.stream.Collectors;

/**
 * 多因子打分路由：score = 健康 0.5 + 成本 0.3 + 延迟 0.2。
 * 健康以熔断器状态为唯一权威（CLOSED=1.0 / HALF_OPEN=0.9 / OPEN=0），
 * HALF_OPEN 略降但仍高于备胎，保证半开探测流量能够进入；
 * 延迟因子只在有成功样本的供应商之间做相对比较，无样本取中性值 1.0——
 * 失败惩罚统一交给熔断器，两个信号源分离，避免故障供应商被延迟因子饿死、熔断器反而攒不够样本。
 */
@Component
public class Router {

    static final double W_HEALTH = 0.5;
    static final double W_COST = 0.3;
    static final double W_LATENCY = 0.2;

    private final ProviderRegistry registry;
    private final ProviderStats stats;
    private final CircuitBreakerManager circuitBreakers;

    public Router(ProviderRegistry registry, ProviderStats stats, CircuitBreakerManager circuitBreakers) {
        this.registry = registry;
        this.stats = stats;
        this.circuitBreakers = circuitBreakers;
    }

    /** 按得分从高到低返回候选供应商，首位为主选，其余构成降级链 */
    public List<LlmProvider> rank(String model) {
        List<LlmProvider> candidates = registry.supporting(model);
        if (candidates.isEmpty()) {
            return candidates;
        }
        Map<String, OptionalDouble> latency = candidates.stream().collect(Collectors.toMap(
                LlmProvider::name, p -> stats.avgLatency(p.name())));
        double fastest = latency.values().stream()
                .filter(OptionalDouble::isPresent)
                .mapToDouble(OptionalDouble::getAsDouble)
                .min()
                .orElse(0);
        return candidates.stream()
                .sorted(Comparator.comparingDouble(
                        (LlmProvider p) -> score(p, latency.get(p.name()), fastest)).reversed())
                .toList();
    }

    double score(LlmProvider provider, OptionalDouble avgLatencyMs, double fastestLatencyMs) {
        return W_HEALTH * healthScore(provider.name())
                + W_COST * (1 - provider.costWeight())
                + W_LATENCY * latencyScore(avgLatencyMs, fastestLatencyMs);
    }

    private double latencyScore(OptionalDouble avgLatencyMs, double fastestLatencyMs) {
        if (avgLatencyMs.isEmpty()) {
            return 1.0;
        }
        return fastestLatencyMs / Math.max(avgLatencyMs.getAsDouble(), 1);
    }

    double healthScore(String providerName) {
        CircuitBreaker.State state = circuitBreakers.of(providerName).getState();
        return switch (state) {
            case OPEN, FORCED_OPEN -> 0;
            case HALF_OPEN -> 0.9;
            default -> 1.0;
        };
    }
}
