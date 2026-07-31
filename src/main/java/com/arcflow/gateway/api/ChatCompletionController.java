package com.arcflow.gateway.api;

import com.arcflow.gateway.auth.ApiKeyPrincipal;
import com.arcflow.gateway.billing.UsageRecorder;
import com.arcflow.gateway.cache.SemanticCache;
import com.arcflow.gateway.model.ChatCompletionChunk;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;
import com.arcflow.gateway.provider.LlmProvider;
import com.arcflow.gateway.resilience.FailoverExecutor;
import com.arcflow.gateway.routing.Router;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Iterator;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/v1")
public class ChatCompletionController {

    private static final Logger log = LoggerFactory.getLogger(ChatCompletionController.class);

    public static final String HEADER_PROVIDER = "X-Gateway-Provider";
    public static final String HEADER_DEGRADED = "X-Gateway-Degraded";
    public static final String HEADER_CACHE = "X-Gateway-Cache";
    public static final String HEADER_REQUEST_ID = "X-Gateway-Request-Id";
    public static final String HEADER_CACHE_BYPASS = "X-Gateway-Cache-Bypass";
    private static final long SSE_TIMEOUT_MS = 120_000L;

    private final Router router;
    private final FailoverExecutor failover;
    private final SemanticCache cache;
    private final UsageRecorder usageRecorder;
    private final ObjectMapper objectMapper;

    public ChatCompletionController(Router router, FailoverExecutor failover, SemanticCache cache,
                                    UsageRecorder usageRecorder, ObjectMapper objectMapper) {
        this.router = router;
        this.failover = failover;
        this.cache = cache;
        this.usageRecorder = usageRecorder;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/chat/completions")
    public ResponseEntity<?> chat(@RequestBody ChatCompletionRequest request, HttpServletRequest httpRequest) {
        if (request.messages() == null || request.messages().isEmpty()) {
            throw new IllegalArgumentException("messages 不能为空");
        }
        List<LlmProvider> ranked = router.rank(request.model());
        if (ranked.isEmpty()) {
            throw new IllegalArgumentException("不支持的模型: " + request.model());
        }
        ApiKeyPrincipal principal = principalOf(httpRequest);
        String requestId = UUID.randomUUID().toString();
        if (request.streaming()) {
            return streamResponse(ranked, request, requestId);
        }
        return completeResponse(ranked, request, httpRequest, principal, requestId);
    }

    private ResponseEntity<ChatCompletionResponse> completeResponse(List<LlmProvider> ranked,
                                                                    ChatCompletionRequest request,
                                                                    HttpServletRequest httpRequest,
                                                                    ApiKeyPrincipal principal,
                                                                    String requestId) {
        boolean bypass = "true".equalsIgnoreCase(httpRequest.getHeader(HEADER_CACHE_BYPASS));
        boolean cacheEligible = !bypass && cache.cacheable(request);
        if (cacheEligible) {
            var hit = cache.lookup(request);
            if (hit.isPresent()) {
                log.info("chat 缓存命中 requestId={} 原供应商={}", requestId, hit.get().provider());
                return ResponseEntity.ok()
                        .header(HEADER_PROVIDER, hit.get().provider())
                        .header(HEADER_DEGRADED, "false")
                        .header(HEADER_CACHE, "hit")
                        .header(HEADER_REQUEST_ID, requestId)
                        .body(hit.get().response());
            }
        }
        long start = System.currentTimeMillis();
        FailoverExecutor.Attempt<ChatCompletionResponse> attempt = failover.complete(ranked, request);
        usageRecorder.record(principal, requestId, attempt.provider(),
                attempt.result().model(), attempt.result().usage());
        if (cacheEligible) {
            cache.put(request, attempt.result(), attempt.provider());
        }
        log.info("chat 完成 requestId={} provider={} degraded={} 耗时={}ms",
                requestId, attempt.provider(), attempt.degraded(), System.currentTimeMillis() - start);
        return ResponseEntity.ok()
                .header(HEADER_PROVIDER, attempt.provider())
                .header(HEADER_DEGRADED, String.valueOf(attempt.degraded()))
                .header(HEADER_CACHE, cacheEligible ? "miss" : "bypass")
                .header(HEADER_REQUEST_ID, requestId)
                .body(attempt.result());
    }

    /** 控制器线程内同步开流（含降级），首块到手后才提交响应头，剩余 chunk 交虚拟线程泵送。
     *  流式 usage 需上游 include_usage 支持，MVP 不计 TPM 与账单（见 docs/03 决策 4） */
    private ResponseEntity<SseEmitter> streamResponse(List<LlmProvider> ranked,
                                                      ChatCompletionRequest request,
                                                      String requestId) {
        FailoverExecutor.OpenedStream opened = failover.openStream(ranked, request);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        Thread.startVirtualThread(() -> pump(opened, emitter));
        log.info("chat 流式开流 requestId={} provider={} degraded={}",
                requestId, opened.provider(), opened.degraded());
        return ResponseEntity.ok()
                .header(HEADER_PROVIDER, opened.provider())
                .header(HEADER_DEGRADED, String.valueOf(opened.degraded()))
                .header(HEADER_CACHE, "bypass")
                .header(HEADER_REQUEST_ID, requestId)
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }

    private void pump(FailoverExecutor.OpenedStream opened, SseEmitter emitter) {
        try {
            send(emitter, opened.first());
            Iterator<ChatCompletionChunk> rest = opened.rest();
            while (rest.hasNext()) {
                send(emitter, rest.next());
            }
            emitter.send(SseEmitter.event().data("[DONE]", MediaType.TEXT_PLAIN));
            emitter.complete();
        } catch (Exception e) {
            log.warn("流式输出中断（首块后不再降级）: {}", e.getMessage());
            emitter.completeWithError(e);
        }
    }

    private void send(SseEmitter emitter, ChatCompletionChunk chunk) throws Exception {
        emitter.send(SseEmitter.event().data(objectMapper.writeValueAsString(chunk), MediaType.TEXT_PLAIN));
    }

    private ApiKeyPrincipal principalOf(HttpServletRequest request) {
        Object attribute = request.getAttribute(ApiKeyPrincipal.REQUEST_ATTRIBUTE);
        return attribute instanceof ApiKeyPrincipal principal ? principal : ApiKeyPrincipal.anonymousPrincipal();
    }
}
