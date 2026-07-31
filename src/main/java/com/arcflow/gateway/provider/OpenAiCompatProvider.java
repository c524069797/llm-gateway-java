package com.arcflow.gateway.provider;

import com.arcflow.gateway.model.ChatCompletionChunk;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/**
 * 真实 OpenAI 兼容上游：非流式走 RestClient；流式走 JDK HttpClient 逐行惰性解析 SSE。
 * 仅当环境变量提供 base-url 与 api-key 时才会被注册。
 */
public class OpenAiCompatProvider implements LlmProvider {

    private final String name;
    private final List<String> models;
    private final double costWeight;
    private final String baseUrl;
    private final String apiKey;
    private final String defaultModel;
    private final RestClient restClient;
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final ObjectMapper mapper;

    public OpenAiCompatProvider(String name, List<String> models, double costWeight,
                                String baseUrl, String apiKey, String defaultModel) {
        this.name = name;
        this.models = models;
        this.costWeight = costWeight;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.apiKey = apiKey;
        this.defaultModel = defaultModel;
        this.restClient = RestClient.builder()
                .baseUrl(this.baseUrl)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build();
        this.mapper = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL)
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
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
        try {
            String body = mapper.writeValueAsString(upstreamRequest(request, false));
            String raw = restClient.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            return mapper.readValue(raw, ChatCompletionResponse.class);
        } catch (Exception e) {
            throw new ProviderException(name + " 上游调用失败: " + e.getMessage(), e);
        }
    }

    @Override
    public Iterator<ChatCompletionChunk> stream(ChatCompletionRequest request) {
        try {
            String body = mapper.writeValueAsString(upstreamRequest(request, true));
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<java.util.stream.Stream<String>> response =
                    httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofLines());
            if (response.statusCode() >= 400) {
                throw new ProviderException(name + " 上游流式响应码 " + response.statusCode());
            }
            Iterator<String> lines = response.body().iterator();
            return new Iterator<>() {
                private ChatCompletionChunk next = advance();

                private ChatCompletionChunk advance() {
                    while (lines.hasNext()) {
                        String line = lines.next().trim();
                        if (!line.startsWith("data:")) {
                            continue;
                        }
                        String payload = line.substring(5).trim();
                        if ("[DONE]".equals(payload)) {
                            return null;
                        }
                        try {
                            return mapper.readValue(payload, ChatCompletionChunk.class);
                        } catch (IOException e) {
                            throw new ProviderException(name + " 流式 chunk 解析失败", e);
                        }
                    }
                    return null;
                }

                @Override
                public boolean hasNext() {
                    return next != null;
                }

                @Override
                public ChatCompletionChunk next() {
                    if (next == null) {
                        throw new NoSuchElementException();
                    }
                    ChatCompletionChunk current = next;
                    next = advance();
                    return current;
                }
            };
        } catch (ProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new ProviderException(name + " 上游流式调用失败: " + e.getMessage(), e);
        }
    }

    /** gw-auto 等网关虚拟模型名映射为上游真实模型名 */
    private ChatCompletionRequest upstreamRequest(ChatCompletionRequest request, boolean stream) {
        String model = request.model();
        if (model == null || model.isBlank() || "gw-auto".equals(model)) {
            model = defaultModel;
        }
        return new ChatCompletionRequest(model, request.messages(), stream,
                request.temperature(), request.maxTokens());
    }
}
