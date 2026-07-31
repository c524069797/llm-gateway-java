package com.arcflow.gateway.api;

import com.arcflow.gateway.model.ChatCompletionChunk;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;
import com.arcflow.gateway.provider.LlmProvider;
import com.arcflow.gateway.resilience.FailoverExecutor;
import com.arcflow.gateway.routing.Router;
import com.fasterxml.jackson.databind.ObjectMapper;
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

@RestController
@RequestMapping("/v1")
public class ChatCompletionController {

    private static final Logger log = LoggerFactory.getLogger(ChatCompletionController.class);

    public static final String HEADER_PROVIDER = "X-Gateway-Provider";
    public static final String HEADER_DEGRADED = "X-Gateway-Degraded";
    private static final long SSE_TIMEOUT_MS = 120_000L;

    private final Router router;
    private final FailoverExecutor failover;
    private final ObjectMapper objectMapper;

    public ChatCompletionController(Router router, FailoverExecutor failover, ObjectMapper objectMapper) {
        this.router = router;
        this.failover = failover;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/chat/completions")
    public ResponseEntity<?> chat(@RequestBody ChatCompletionRequest request) {
        if (request.messages() == null || request.messages().isEmpty()) {
            throw new IllegalArgumentException("messages 不能为空");
        }
        List<LlmProvider> ranked = router.rank(request.model());
        if (ranked.isEmpty()) {
            throw new IllegalArgumentException("不支持的模型: " + request.model());
        }
        if (request.streaming()) {
            return streamResponse(ranked, request);
        }
        long start = System.currentTimeMillis();
        FailoverExecutor.Attempt<ChatCompletionResponse> attempt = failover.complete(ranked, request);
        log.info("chat 完成 provider={} degraded={} 耗时={}ms",
                attempt.provider(), attempt.degraded(), System.currentTimeMillis() - start);
        return ResponseEntity.ok()
                .header(HEADER_PROVIDER, attempt.provider())
                .header(HEADER_DEGRADED, String.valueOf(attempt.degraded()))
                .body(attempt.result());
    }

    /** 控制器线程内同步开流（含降级），首块到手后才提交响应头，剩余 chunk 交虚拟线程泵送 */
    private ResponseEntity<SseEmitter> streamResponse(List<LlmProvider> ranked, ChatCompletionRequest request) {
        FailoverExecutor.OpenedStream opened = failover.openStream(ranked, request);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        Thread.startVirtualThread(() -> pump(opened, emitter));
        log.info("chat 流式开流 provider={} degraded={}", opened.provider(), opened.degraded());
        return ResponseEntity.ok()
                .header(HEADER_PROVIDER, opened.provider())
                .header(HEADER_DEGRADED, String.valueOf(opened.degraded()))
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
}
