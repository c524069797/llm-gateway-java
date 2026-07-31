package com.arcflow.gateway.resilience;

import com.arcflow.gateway.model.ChatCompletionChunk;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;
import com.arcflow.gateway.provider.LlmProvider;
import com.arcflow.gateway.routing.ProviderStats;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 降级执行器：按 Router 排序遍历供应商。熔断开闸的供应商 tryAcquirePermission 拿不到许可、
 * 零成本跳过；调用失败记入熔断器并尝试下一位；全链失败抛 GatewayUpstreamException。
 */
@Component
public class FailoverExecutor {

    private static final Logger log = LoggerFactory.getLogger(FailoverExecutor.class);

    private final CircuitBreakerManager circuitBreakers;
    private final ProviderStats stats;

    public FailoverExecutor(CircuitBreakerManager circuitBreakers, ProviderStats stats) {
        this.circuitBreakers = circuitBreakers;
        this.stats = stats;
    }

    public record Attempt<T>(T result, String provider, boolean degraded) {
    }

    public record OpenedStream(String provider, boolean degraded,
                               ChatCompletionChunk first, Iterator<ChatCompletionChunk> rest) {
    }

    public Attempt<ChatCompletionResponse> complete(List<LlmProvider> ranked, ChatCompletionRequest request) {
        List<String> failures = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            LlmProvider provider = ranked.get(i);
            CircuitBreaker breaker = circuitBreakers.of(provider.name());
            if (!breaker.tryAcquirePermission()) {
                failures.add(provider.name() + "(熔断开闸)");
                continue;
            }
            long start = System.nanoTime();
            try {
                ChatCompletionResponse response = provider.complete(request);
                long elapsed = elapsedMs(start);
                breaker.onSuccess(elapsed, TimeUnit.MILLISECONDS);
                stats.record(provider.name(), elapsed);
                return new Attempt<>(response, provider.name(), i > 0);
            } catch (Exception e) {
                breaker.onError(elapsedMs(start), TimeUnit.MILLISECONDS, e);
                failures.add(provider.name() + "(" + e.getMessage() + ")");
                log.warn("供应商 {} 调用失败，尝试降级: {}", provider.name(), e.getMessage());
            }
        }
        throw new GatewayUpstreamException("所有供应商均不可用: " + String.join("; ", failures));
    }

    /** 流式开流：取到首个 chunk 才算供应商成功，此前失败可降级；首块之后的断裂由调用方处理，不再降级 */
    public OpenedStream openStream(List<LlmProvider> ranked, ChatCompletionRequest request) {
        List<String> failures = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            LlmProvider provider = ranked.get(i);
            CircuitBreaker breaker = circuitBreakers.of(provider.name());
            if (!breaker.tryAcquirePermission()) {
                failures.add(provider.name() + "(熔断开闸)");
                continue;
            }
            long start = System.nanoTime();
            try {
                Iterator<ChatCompletionChunk> iterator = provider.stream(request);
                ChatCompletionChunk first = iterator.next();
                long elapsed = elapsedMs(start);
                breaker.onSuccess(elapsed, TimeUnit.MILLISECONDS);
                stats.record(provider.name(), elapsed);
                return new OpenedStream(provider.name(), i > 0, first, iterator);
            } catch (Exception e) {
                breaker.onError(elapsedMs(start), TimeUnit.MILLISECONDS, e);
                failures.add(provider.name() + "(" + e.getMessage() + ")");
                log.warn("供应商 {} 流式开流失败，尝试降级: {}", provider.name(), e.getMessage());
            }
        }
        throw new GatewayUpstreamException("所有供应商均不可用: " + String.join("; ", failures));
    }

    private long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
