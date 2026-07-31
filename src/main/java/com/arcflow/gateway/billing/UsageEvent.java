package com.arcflow.gateway.billing;

/** 计费事件：网关每次成功的上游调用产生一条，经通道投递到账本 */
public record UsageEvent(
        String requestId,
        String apiKey,
        String appName,
        String provider,
        String model,
        int promptTokens,
        int completionTokens,
        int totalTokens,
        double cost,
        long timestampMs) {
}
