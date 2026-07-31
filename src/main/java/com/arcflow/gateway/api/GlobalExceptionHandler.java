package com.arcflow.gateway.api;

import com.arcflow.gateway.model.OpenAiError;
import com.arcflow.gateway.resilience.GatewayUpstreamException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<OpenAiError> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest()
                .body(OpenAiError.of(e.getMessage(), "invalid_request_error", "bad_request"));
    }

    @ExceptionHandler(GatewayUpstreamException.class)
    public ResponseEntity<OpenAiError> upstream(GatewayUpstreamException e) {
        log.error("上游全链失败: {}", e.getMessage());
        return ResponseEntity.status(502)
                .body(OpenAiError.of(e.getMessage(), "upstream_error", "all_providers_failed"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<OpenAiError> generic(Exception e) {
        log.error("网关内部错误", e);
        return ResponseEntity.status(500)
                .body(OpenAiError.of("网关内部错误: " + e.getMessage(), "gateway_error", "internal"));
    }
}
