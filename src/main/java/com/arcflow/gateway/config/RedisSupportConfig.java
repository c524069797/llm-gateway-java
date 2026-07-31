package com.arcflow.gateway.config;

import com.arcflow.gateway.billing.BillingChannel;
import com.arcflow.gateway.billing.BillingLedger;
import com.arcflow.gateway.billing.InMemoryBillingChannel;
import com.arcflow.gateway.billing.RedisStreamBillingChannel;
import com.arcflow.gateway.ratelimit.InMemoryRateLimiter;
import com.arcflow.gateway.ratelimit.RateLimiter;
import com.arcflow.gateway.ratelimit.RedisRateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 可达性探测与实现选择。
 * mode=auto：探测可达 → Redis 实现（分布式语义）；不可达 → 内存实现（单实例语义等价）并告警。
 * mode=on：强依赖，不可达直接启动失败；mode=off：强制内存实现。
 */
@Configuration
public class RedisSupportConfig {

    private static final Logger log = LoggerFactory.getLogger(RedisSupportConfig.class);

    @Bean
    public RedisAvailability redisAvailability(RedisModeProperties properties,
                                               ObjectProvider<RedisConnectionFactory> factoryProvider) {
        String mode = properties.effectiveMode();
        if ("off".equals(mode)) {
            log.info("Redis 已配置为 off，限流与账单通道使用内存实现");
            return new RedisAvailability(false);
        }
        RedisConnectionFactory factory = factoryProvider.getIfAvailable();
        boolean reachable = false;
        if (factory != null) {
            try (RedisConnection connection = factory.getConnection()) {
                reachable = "PONG".equalsIgnoreCase(connection.ping());
            } catch (Exception e) {
                reachable = false;
            }
        }
        if (reachable) {
            log.info("Redis 可达，限流使用分布式实现（Lua 令牌桶）");
        } else if ("on".equals(mode)) {
            throw new IllegalStateException("gateway.redis.mode=on 但 Redis 不可达，请检查 spring.data.redis 配置");
        } else {
            log.warn("Redis 不可达，自动降级为内存限流与进程内账单通道（单实例语义等价；多实例部署请接入 Redis）");
        }
        return new RedisAvailability(reachable);
    }

    @Bean
    public RateLimiter rateLimiter(RedisAvailability availability,
                                   ObjectProvider<StringRedisTemplate> templateProvider) {
        if (availability.available()) {
            return new RedisRateLimiter(templateProvider.getObject());
        }
        return new InMemoryRateLimiter();
    }

    @Bean
    public BillingChannel billingChannel(BillingProperties billing,
                                         RedisAvailability availability,
                                         ObjectProvider<StringRedisTemplate> templateProvider,
                                         BillingLedger ledger,
                                         ObjectMapper objectMapper) {
        boolean wantStream = "redis-stream".equals(billing.effectiveTransport());
        if (wantStream && availability.available()) {
            log.info("账单通道使用 Redis Stream（consumer group + ACK）");
            return new RedisStreamBillingChannel(templateProvider.getObject(), ledger, objectMapper);
        }
        if (wantStream) {
            log.warn("billing.transport=redis-stream 但 Redis 不可达，降级为进程内通道");
        }
        return new InMemoryBillingChannel(ledger);
    }

    public record RedisAvailability(boolean available) {
    }
}
