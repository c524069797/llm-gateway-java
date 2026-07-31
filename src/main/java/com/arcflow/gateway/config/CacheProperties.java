package com.arcflow.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "gateway.cache")
public record CacheProperties(Boolean enabled, Duration ttl, Integer maxEntries, Double similarityThreshold) {

    public boolean isEnabled() {
        return enabled == null || enabled;
    }

    public Duration effectiveTtl() {
        return ttl != null ? ttl : Duration.ofMinutes(5);
    }

    public int capacity() {
        return maxEntries != null ? maxEntries : 500;
    }

    public double threshold() {
        return similarityThreshold != null ? similarityThreshold : 0.92;
    }
}
