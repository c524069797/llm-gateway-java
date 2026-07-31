package com.arcflow.gateway.ratelimit;

/**
 * 双维度限流：RPM 令牌桶（请求数，允许突发）+ TPM 固定分钟窗口（token 用量，事后记账）。
 * 内存实现与 Redis 实现语义一致：单实例用内存即可，多实例部署需 Redis 集中计数。
 */
public interface RateLimiter {

    /** RPM 令牌桶取 1 个令牌；拒绝时给出建议等待秒数（Retry-After） */
    Decision tryAcquireRequest(String apiKey, int rpm);

    /** TPM 分钟窗口是否还有余量（事后记账模式：窗口打满即拒，最后一笔可能溢出，演进方向为预扣回冲） */
    boolean hasTokenBudget(String apiKey, int tpm);

    /** 响应完成后按实际 usage 记账 */
    void recordTokens(String apiKey, int tokens);

    record Decision(boolean allowed, long retryAfterSeconds) {
        public static Decision ok() {
            return new Decision(true, 0);
        }

        public static Decision rejected(long retryAfterSeconds) {
            return new Decision(false, Math.max(1, retryAfterSeconds));
        }
    }
}
