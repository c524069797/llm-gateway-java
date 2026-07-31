package com.arcflow.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.List;

@ConfigurationProperties(prefix = "gateway")
public record GatewayProperties(List<ProviderConfig> providers, CircuitBreakerProps circuitBreaker) {

    public record ProviderConfig(
            String name,
            String type,
            String baseUrl,
            String apiKey,
            List<String> models,
            double costWeight,
            long baseLatencyMs,
            String defaultModel) {
    }

    public record CircuitBreakerProps(
            Integer slidingWindowSize,
            Integer minimumNumberOfCalls,
            Float failureRateThreshold,
            Duration waitDurationInOpenState,
            Integer permittedNumberOfCallsInHalfOpenState) {

        public int windowSize() {
            return slidingWindowSize != null ? slidingWindowSize : 8;
        }

        public int minCalls() {
            return minimumNumberOfCalls != null ? minimumNumberOfCalls : 4;
        }

        public float failureRate() {
            return failureRateThreshold != null ? failureRateThreshold : 50f;
        }

        public Duration openWait() {
            return waitDurationInOpenState != null ? waitDurationInOpenState : Duration.ofSeconds(5);
        }

        public int halfOpenCalls() {
            return permittedNumberOfCallsInHalfOpenState != null ? permittedNumberOfCallsInHalfOpenState : 2;
        }
    }
}
