package com.arcflow.gateway.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApiKeyAuthRateLimitTest {

    @Autowired
    TestRestTemplate rest;

    private final ObjectMapper mapper = new ObjectMapper();

    private ResponseEntity<String> chat(String apiKey, String content) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (apiKey != null) {
            headers.setBearerAuth(apiKey);
        }
        headers.set("X-Gateway-Cache-Bypass", "true");
        Map<String, Object> body = Map.of(
                "model", "gw-auto",
                "messages", List.of(Map.of("role", "user", "content", content)));
        return rest.exchange("/v1/chat/completions", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
    }

    @Test
    @DisplayName("缺少 API key 返回 401 OpenAI error")
    void missingKey401() throws Exception {
        ResponseEntity<String> response = chat(null, "无 key 请求");

        assertEquals(401, response.getStatusCode().value());
        JsonNode json = mapper.readTree(response.getBody());
        assertEquals("missing_api_key", json.path("error").path("code").asText());
    }

    @Test
    @DisplayName("无效 API key 返回 401")
    void invalidKey401() throws Exception {
        ResponseEntity<String> response = chat("sk-not-exists", "错误 key 请求");

        assertEquals(401, response.getStatusCode().value());
        JsonNode json = mapper.readTree(response.getBody());
        assertEquals("invalid_api_key", json.path("error").path("code").asText());
    }

    @Test
    @DisplayName("有效 key 正常放行")
    void validKey200() {
        assertEquals(200, chat("sk-demo-full", "正常鉴权请求").getStatusCode().value());
    }

    @Test
    @DisplayName("低额度 key 连发触发 429 + Retry-After（RPM 令牌桶）")
    void limitedKeyRpm429() throws Exception {
        for (int i = 1; i <= 3; i++) {
            assertEquals(200, chat("sk-demo-limited", "限流演示第 " + i + " 波").getStatusCode().value(),
                    "桶容量内第 " + i + " 次应放行");
        }

        ResponseEntity<String> rejected = chat("sk-demo-limited", "超出桶容量的请求");

        assertEquals(429, rejected.getStatusCode().value());
        assertNotNull(rejected.getHeaders().getFirst("Retry-After"), "429 必须携带 Retry-After");
        JsonNode json = mapper.readTree(rejected.getBody());
        assertEquals("rpm_exceeded", json.path("error").path("code").asText());
        assertEquals("rate_limit_error", json.path("error").path("type").asText());
    }
}
