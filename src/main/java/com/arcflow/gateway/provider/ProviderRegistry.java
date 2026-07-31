package com.arcflow.gateway.provider;

import com.arcflow.gateway.config.GatewayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class ProviderRegistry {

    private static final Logger log = LoggerFactory.getLogger(ProviderRegistry.class);

    public static final String AUTO_MODEL = "gw-auto";

    private final Map<String, LlmProvider> providers = new LinkedHashMap<>();

    public ProviderRegistry(GatewayProperties properties) {
        for (GatewayProperties.ProviderConfig cfg : properties.providers()) {
            LlmProvider provider = build(cfg);
            if (provider != null) {
                providers.put(provider.name(), provider);
                log.info("注册供应商 {} (type={}, costWeight={})", cfg.name(), cfg.type(), cfg.costWeight());
            }
        }
        if (providers.isEmpty()) {
            throw new IllegalStateException("没有任何可用的 LLM 供应商，请检查 gateway.providers 配置");
        }
    }

    private LlmProvider build(GatewayProperties.ProviderConfig cfg) {
        return switch (cfg.type()) {
            case "mock" -> new MockProvider(cfg.name(), cfg.models(), cfg.costWeight(), cfg.baseLatencyMs());
            case "openai-compat" -> {
                if (isBlank(cfg.baseUrl()) || isBlank(cfg.apiKey())) {
                    log.info("跳过供应商 {}：未配置 base-url / api-key 环境变量", cfg.name());
                    yield null;
                }
                yield new OpenAiCompatProvider(cfg.name(), cfg.models(), cfg.costWeight(),
                        cfg.baseUrl(), cfg.apiKey(), cfg.defaultModel());
            }
            default -> throw new IllegalStateException("未知供应商类型: " + cfg.type());
        };
    }

    public List<LlmProvider> all() {
        return List.copyOf(providers.values());
    }

    public Optional<LlmProvider> byName(String name) {
        return Optional.ofNullable(providers.get(name));
    }

    /** 支持指定模型的候选供应商；gw-auto 或空表示由网关自动路由，全员候选 */
    public List<LlmProvider> supporting(String model) {
        if (model == null || model.isBlank() || AUTO_MODEL.equals(model)) {
            return all();
        }
        return providers.values().stream()
                .filter(p -> p.models().contains(model))
                .toList();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
