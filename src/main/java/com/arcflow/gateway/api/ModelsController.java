package com.arcflow.gateway.api;

import com.arcflow.gateway.model.ModelListResponse;
import com.arcflow.gateway.provider.ProviderRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/v1")
public class ModelsController {

    private final ProviderRegistry registry;

    public ModelsController(ProviderRegistry registry) {
        this.registry = registry;
    }

    @GetMapping("/models")
    public ModelListResponse models() {
        long now = System.currentTimeMillis() / 1000;
        List<ModelListResponse.ModelInfo> data = registry.all().stream()
                .flatMap(provider -> provider.models().stream()
                        .map(model -> new ModelListResponse.ModelInfo(model, "model", now, provider.name())))
                .toList();
        return new ModelListResponse("list", data);
    }
}
