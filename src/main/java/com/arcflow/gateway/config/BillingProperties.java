package com.arcflow.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * transport: inmemory（默认，进程内队列）| redis-stream（Redis 可达时的分布式通道）
 * redis mode: auto（探测可达自动选择）| on（强依赖，不可达启动失败）| off（强制内存实现）
 */
@ConfigurationProperties(prefix = "gateway.billing")
public record BillingProperties(String transport) {

    public String effectiveTransport() {
        return transport != null ? transport : "inmemory";
    }
}
