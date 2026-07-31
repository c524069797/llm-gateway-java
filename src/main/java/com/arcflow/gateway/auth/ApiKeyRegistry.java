package com.arcflow.gateway.auth;

import com.arcflow.gateway.config.AuthProperties;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
public class ApiKeyRegistry {

    private final boolean enabled;
    private final Map<String, ApiKeyPrincipal> byKey;

    public ApiKeyRegistry(AuthProperties properties) {
        this.enabled = properties.isEnabled();
        this.byKey = properties.keys().stream().collect(Collectors.toUnmodifiableMap(
                AuthProperties.ApiKeyConfig::key,
                cfg -> new ApiKeyPrincipal(cfg.key(), cfg.name(), cfg.rpm(), cfg.tpm(), false)));
    }

    public boolean enabled() {
        return enabled;
    }

    public Optional<ApiKeyPrincipal> resolve(String key) {
        return Optional.ofNullable(byKey.get(key));
    }
}
