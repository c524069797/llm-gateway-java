package com.arcflow.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway.redis")
public record RedisModeProperties(String mode) {

    public String effectiveMode() {
        return mode != null ? mode : "auto";
    }
}
