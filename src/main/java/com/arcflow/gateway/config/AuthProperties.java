package com.arcflow.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "gateway.auth")
public record AuthProperties(Boolean enabled, List<ApiKeyConfig> apiKeys) {

    public boolean isEnabled() {
        return enabled == null || enabled;
    }

    public List<ApiKeyConfig> keys() {
        return apiKeys != null ? apiKeys : List.of();
    }

    public record ApiKeyConfig(String key, String name, int rpm, int tpm) {
    }
}
