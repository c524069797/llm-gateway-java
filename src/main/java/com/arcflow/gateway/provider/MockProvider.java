package com.arcflow.gateway.provider;

import com.arcflow.gateway.model.ChatChoice;
import com.arcflow.gateway.model.ChatCompletionChunk;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;
import com.arcflow.gateway.model.ChatMessage;
import com.arcflow.gateway.model.Usage;

import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本地演示供应商：零外部依赖，支持运行时故障注入，用于演示与测试熔断降级链路。
 */
public class MockProvider implements LlmProvider {

    private final String name;
    private final List<String> models;
    private final double costWeight;
    private final long baseLatencyMs;
    private final AtomicBoolean failing = new AtomicBoolean(false);
    private final AtomicInteger calls = new AtomicInteger();

    public MockProvider(String name, List<String> models, double costWeight, long baseLatencyMs) {
        this.name = name;
        this.models = models;
        this.costWeight = costWeight;
        this.baseLatencyMs = baseLatencyMs;
    }

    public void setFailing(boolean on) {
        failing.set(on);
    }

    public boolean failing() {
        return failing.get();
    }

    public int calls() {
        return calls.get();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public List<String> models() {
        return models;
    }

    @Override
    public double costWeight() {
        return costWeight;
    }

    @Override
    public ChatCompletionResponse complete(ChatCompletionRequest request) {
        simulate();
        String reply = replyText(request);
        return new ChatCompletionResponse(
                "chatcmpl-" + UUID.randomUUID(),
                "chat.completion",
                epochSeconds(),
                resolveModel(request),
                List.of(new ChatChoice(0, new ChatMessage("assistant", reply), "stop")),
                Usage.of(estimatePromptTokens(request), reply.length() / 2));
    }

    @Override
    public Iterator<ChatCompletionChunk> stream(ChatCompletionRequest request) {
        simulate();
        String id = "chatcmpl-" + UUID.randomUUID();
        String model = resolveModel(request);
        String reply = replyText(request);
        int half = reply.length() / 2;
        List<ChatCompletionChunk> chunks = List.of(
                chunk(id, model, new ChatCompletionChunk.Delta("assistant", ""), null),
                chunk(id, model, new ChatCompletionChunk.Delta(null, reply.substring(0, half)), null),
                chunk(id, model, new ChatCompletionChunk.Delta(null, reply.substring(half)), null),
                chunk(id, model, new ChatCompletionChunk.Delta(null, null), "stop"));
        Iterator<ChatCompletionChunk> inner = chunks.iterator();
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                return inner.hasNext();
            }

            @Override
            public ChatCompletionChunk next() {
                sleep(baseLatencyMs / 4);
                return inner.next();
            }
        };
    }

    private void simulate() {
        calls.incrementAndGet();
        if (failing.get()) {
            throw new ProviderException(name + " 注入故障：模拟上游 500");
        }
        sleep(baseLatencyMs);
    }

    private String replyText(ChatCompletionRequest request) {
        int count = request.messages().size();
        String last = request.messages().get(count - 1).content();
        return "[" + name + "] 模拟回答：已收到 " + count + " 条消息，最后一条是「" + last + "」。这是网关本地演示环境的确定性输出。";
    }

    private String resolveModel(ChatCompletionRequest request) {
        return request.model() != null ? request.model() : models.get(0);
    }

    private int estimatePromptTokens(ChatCompletionRequest request) {
        return request.messages().stream()
                .mapToInt(m -> m.content() == null ? 0 : m.content().length() / 4 + 1)
                .sum();
    }

    private ChatCompletionChunk chunk(String id, String model, ChatCompletionChunk.Delta delta, String finishReason) {
        return new ChatCompletionChunk(id, "chat.completion.chunk", epochSeconds(),
                model, List.of(new ChatCompletionChunk.ChunkChoice(0, delta, finishReason)));
    }

    private long epochSeconds() {
        return System.currentTimeMillis() / 1000;
    }

    private void sleep(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProviderException(name + " 模拟调用被中断", e);
        }
    }
}
