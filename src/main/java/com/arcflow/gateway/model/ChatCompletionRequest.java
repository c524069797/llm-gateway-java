package com.arcflow.gateway.model;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.List;

public record ChatCompletionRequest(
        String model,
        List<ChatMessage> messages,
        Boolean stream,
        Double temperature,
        Integer maxTokens) {

    @JsonIgnore
    public boolean streaming() {
        return Boolean.TRUE.equals(stream);
    }
}
