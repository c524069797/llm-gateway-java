package com.arcflow.gateway.model;

public record OpenAiError(ErrorBody error) {

    public record ErrorBody(String message, String type, String code) {
    }

    public static OpenAiError of(String message, String type, String code) {
        return new OpenAiError(new ErrorBody(message, type, code));
    }
}
