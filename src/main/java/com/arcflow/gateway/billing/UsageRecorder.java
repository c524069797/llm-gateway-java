package com.arcflow.gateway.billing;

import com.arcflow.gateway.auth.ApiKeyPrincipal;
import com.arcflow.gateway.model.Usage;
import com.arcflow.gateway.provider.LlmProvider;
import com.arcflow.gateway.provider.ProviderRegistry;
import com.arcflow.gateway.ratelimit.RateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 统一记账点：请求流水（先记，对账基准）→ TPM 记账 → 账单事件发布（chaos 可注入丢失）。
 * 演示计价 = costWeight × 0.01 元/千 token；生产替换为独立单价表。
 */
@Component
public class UsageRecorder {

    private static final Logger log = LoggerFactory.getLogger(UsageRecorder.class);

    private final RequestLogStore requestLog;
    private final RateLimiter rateLimiter;
    private final BillingChannel channel;
    private final BillingChaos chaos;
    private final ProviderRegistry registry;

    public UsageRecorder(RequestLogStore requestLog, RateLimiter rateLimiter,
                         BillingChannel channel, BillingChaos chaos, ProviderRegistry registry) {
        this.requestLog = requestLog;
        this.rateLimiter = rateLimiter;
        this.channel = channel;
        this.chaos = chaos;
        this.registry = registry;
    }

    public void record(ApiKeyPrincipal principal, String requestId, String providerName,
                       String model, Usage usage) {
        if (usage == null) {
            return;
        }
        double pricePer1k = registry.byName(providerName)
                .map(LlmProvider::costWeight)
                .orElse(0.5) * 0.01;
        UsageEvent event = new UsageEvent(
                requestId,
                principal.key(),
                principal.name(),
                providerName,
                model,
                usage.promptTokens(),
                usage.completionTokens(),
                usage.totalTokens(),
                usage.totalTokens() / 1000.0 * pricePer1k,
                System.currentTimeMillis());
        requestLog.add(event);
        if (!principal.anonymous()) {
            rateLimiter.recordTokens(principal.key(), usage.totalTokens());
        }
        if (chaos.shouldDrop()) {
            log.warn("chaos 注入：账单事件被丢弃 requestId={}（等待对账兜底）", requestId);
            return;
        }
        channel.publish(event);
    }

    /** 对账补偿：直接重发事件（消费端幂等保证重复安全） */
    public void republish(UsageEvent event) {
        channel.publish(event);
    }
}
