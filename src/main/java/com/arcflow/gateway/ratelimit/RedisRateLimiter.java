package com.arcflow.gateway.ratelimit;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.List;

/**
 * Redis 限流实现（分布式语义，多实例共享计数）。
 * RPM 令牌桶用 Lua 脚本把「读状态 → 计算补充 → 判断 → 扣减」做成单步原子操作，
 * 避免"读了再写"的并发竞态；TPM 用固定分钟窗口 INCRBY + 过期。
 */
public class RedisRateLimiter implements RateLimiter {

    private static final String BUCKET_LUA = """
            local data = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
            local capacity = tonumber(ARGV[1])
            local refill_per_ms = tonumber(ARGV[2])
            local now = tonumber(ARGV[3])
            local tokens = tonumber(data[1])
            local ts = tonumber(data[2])
            if tokens == nil then tokens = capacity end
            if ts == nil then ts = now end
            tokens = math.min(capacity, tokens + math.max(0, now - ts) * refill_per_ms)
            local allowed = 0
            if tokens >= 1 then
              tokens = tokens - 1
              allowed = 1
            end
            redis.call('HSET', KEYS[1], 'tokens', tokens, 'ts', now)
            redis.call('PEXPIRE', KEYS[1], 180000)
            if allowed == 1 then
              return {1, 0}
            end
            return {0, math.ceil((1 - tokens) / refill_per_ms / 1000) + 1}
            """;

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<List> bucketScript;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
        this.bucketScript = new DefaultRedisScript<>(BUCKET_LUA, List.class);
    }

    @Override
    public Decision tryAcquireRequest(String apiKey, int rpm) {
        List<?> result = redis.execute(bucketScript,
                List.of("gw:rpm:" + apiKey),
                String.valueOf(rpm),
                String.valueOf(rpm / 60000.0),
                String.valueOf(System.currentTimeMillis()));
        if (result == null || result.size() < 2) {
            return Decision.ok();
        }
        boolean allowed = ((Number) result.get(0)).intValue() == 1;
        return allowed ? Decision.ok() : Decision.rejected(((Number) result.get(1)).longValue());
    }

    @Override
    public boolean hasTokenBudget(String apiKey, int tpm) {
        String value = redis.opsForValue().get(windowKey(apiKey));
        return value == null || Long.parseLong(value) < tpm;
    }

    @Override
    public void recordTokens(String apiKey, int tokens) {
        String key = windowKey(apiKey);
        Long total = redis.opsForValue().increment(key, tokens);
        if (total != null && total == tokens) {
            redis.expire(key, Duration.ofSeconds(120));
        }
    }

    private String windowKey(String apiKey) {
        return "gw:tpm:" + apiKey + ":" + System.currentTimeMillis() / 60000;
    }
}
