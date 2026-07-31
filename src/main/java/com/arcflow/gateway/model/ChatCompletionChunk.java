package com.arcflow.gateway.model;

import java.util.List;

public record ChatCompletionChunk(
        String id,
        String object,
        long created,
        String model,
        List<ChunkChoice> choices) {

    public record ChunkChoice(int index, Delta delta, String finishReason) {
    }

    public record Delta(String role, String content) {
    }
}
