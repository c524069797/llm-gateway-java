package com.arcflow.gateway.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChatApiContractTest {

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate rest;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("非流式契约：OpenAI 响应结构 + 实际供应商响应头")
    void nonStreamContract() throws Exception {
        Map<String, Object> body = Map.of(
                "model", "gw-auto",
                "messages", List.of(Map.of("role", "user", "content", "你好")));

        ResponseEntity<String> response = rest.postForEntity("/v1/chat/completions", body, String.class);

        assertEquals(200, response.getStatusCode().value());
        assertEquals("mock-primary", response.getHeaders().getFirst("X-Gateway-Provider"));
        assertEquals("false", response.getHeaders().getFirst("X-Gateway-Degraded"));
        JsonNode json = mapper.readTree(response.getBody());
        assertEquals("chat.completion", json.path("object").asText());
        assertEquals("assistant", json.path("choices").get(0).path("message").path("role").asText());
        assertFalse(json.path("choices").get(0).path("message").path("content").asText().isEmpty());
        assertTrue(json.path("usage").path("total_tokens").asInt() > 0);
    }

    @Test
    @DisplayName("流式契约：SSE 多 chunk 且以 [DONE] 结束")
    void streamContract() throws Exception {
        String body = """
                {"model":"gw-auto","stream":true,"messages":[{"role":"user","content":"流式测试"}]}
                """;
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/v1/chat/completions"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<Stream<String>> response = client.send(request, HttpResponse.BodyHandlers.ofLines());

        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
        assertEquals("mock-primary", response.headers().firstValue("X-Gateway-Provider").orElse(""));
        List<String> dataLines = response.body()
                .filter(line -> line.startsWith("data:"))
                .toList();
        assertTrue(dataLines.size() >= 3, "至少应有多个 chunk + [DONE]，实际: " + dataLines);
        assertEquals("[DONE]", dataLines.get(dataLines.size() - 1).substring(5).trim());
        assertTrue(dataLines.get(0).contains("chat.completion.chunk"));
    }

    @Test
    @DisplayName("models 接口聚合各供应商模型")
    void modelsContract() throws Exception {
        ResponseEntity<String> response = rest.getForEntity("/v1/models", String.class);

        assertEquals(200, response.getStatusCode().value());
        JsonNode json = mapper.readTree(response.getBody());
        assertEquals("list", json.path("object").asText());
        assertTrue(json.path("data").size() >= 4, "两个 mock 供应商各两个模型");
    }
}
