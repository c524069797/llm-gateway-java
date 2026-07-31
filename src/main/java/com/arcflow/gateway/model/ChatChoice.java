package com.arcflow.gateway.model;

public record ChatChoice(int index, ChatMessage message, String finishReason) {
}
