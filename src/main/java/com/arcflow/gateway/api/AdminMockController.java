package com.arcflow.gateway.api;

import com.arcflow.gateway.provider.LlmProvider;
import com.arcflow.gateway.provider.MockProvider;
import com.arcflow.gateway.provider.ProviderRegistry;
import com.arcflow.gateway.resilience.CircuitBreakerManager;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 演示与测试用管理端点：mock 故障注入 + 供应商/熔断状态查看 */
@RestController
@RequestMapping("/admin")
public class AdminMockController {

    private final ProviderRegistry registry;
    private final CircuitBreakerManager circuitBreakers;

    public AdminMockController(ProviderRegistry registry, CircuitBreakerManager circuitBreakers) {
        this.registry = registry;
        this.circuitBreakers = circuitBreakers;
    }

    @PostMapping("/mock/{name}/fail")
    public Map<String, Object> fail(@PathVariable String name, @RequestParam("on") boolean on) {
        LlmProvider provider = registry.byName(name)
                .orElseThrow(() -> new IllegalArgumentException("未知供应商: " + name));
        if (!(provider instanceof MockProvider mock)) {
            throw new IllegalArgumentException("仅 mock 供应商支持故障注入: " + name);
        }
        mock.setFailing(on);
        return Map.of("provider", name, "failing", on);
    }

    @GetMapping("/state")
    public Map<String, Object> state() {
        Map<String, Object> providers = new LinkedHashMap<>();
        for (LlmProvider provider : registry.all()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("circuit_breaker", circuitBreakers.of(provider.name()).getState().name());
            item.put("cost_weight", provider.costWeight());
            if (provider instanceof MockProvider mock) {
                item.put("failing", mock.failing());
            }
            providers.put(provider.name(), item);
        }
        return Map.of("providers", providers);
    }
}
