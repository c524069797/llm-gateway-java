package com.arcflow.gateway.auth;

import com.arcflow.gateway.model.OpenAiError;
import com.arcflow.gateway.ratelimit.RateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * /v1/** 统一入口治理：Bearer key 鉴权（401）→ RPM 令牌桶（429 + Retry-After）→ TPM 余量（429）。
 * 拒绝响应在 preHandle 直接写回 OpenAI 风格 error JSON，不进控制器。
 */
@Component
public class ApiKeyAuthInterceptor implements HandlerInterceptor {

    private final ApiKeyRegistry registry;
    private final RateLimiter rateLimiter;
    private final ObjectMapper objectMapper;

    public ApiKeyAuthInterceptor(ApiKeyRegistry registry, RateLimiter rateLimiter, ObjectMapper objectMapper) {
        this.registry = registry;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws Exception {
        if (!registry.enabled()) {
            request.setAttribute(ApiKeyPrincipal.REQUEST_ATTRIBUTE, ApiKeyPrincipal.anonymousPrincipal());
            return true;
        }
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return reject(response, 401, "缺少 API key：请携带 Authorization: Bearer <key>",
                    "invalid_request_error", "missing_api_key", 0);
        }
        ApiKeyPrincipal principal = registry.resolve(header.substring(7).trim()).orElse(null);
        if (principal == null) {
            return reject(response, 401, "无效的 API key",
                    "invalid_request_error", "invalid_api_key", 0);
        }
        RateLimiter.Decision decision = rateLimiter.tryAcquireRequest(principal.key(), principal.rpm());
        if (!decision.allowed()) {
            return reject(response, 429, "请求频率超限（RPM=" + principal.rpm() + "），请稍后重试",
                    "rate_limit_error", "rpm_exceeded", decision.retryAfterSeconds());
        }
        if (!rateLimiter.hasTokenBudget(principal.key(), principal.tpm())) {
            return reject(response, 429, "token 配额超限（TPM=" + principal.tpm() + "），请稍后重试",
                    "rate_limit_error", "tpm_exceeded", 30);
        }
        request.setAttribute(ApiKeyPrincipal.REQUEST_ATTRIBUTE, principal);
        return true;
    }

    private boolean reject(HttpServletResponse response, int status, String message,
                           String type, String code, long retryAfterSeconds) throws Exception {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        if (retryAfterSeconds > 0) {
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
        }
        response.getWriter().write(objectMapper.writeValueAsString(OpenAiError.of(message, type, code)));
        return false;
    }
}
