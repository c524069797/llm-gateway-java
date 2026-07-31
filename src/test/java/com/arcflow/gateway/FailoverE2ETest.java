package com.arcflow.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 端到端降级故事线：故障注入 → 客户端无感降级 → 熔断开闸 → 修复后冷却恢复回主选。
 * test profile 将熔断冷却缩短为 1s 保证测试快且稳。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class FailoverE2ETest {

    @Autowired
    TestRestTemplate rest;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    @DisplayName("端到端：注入故障 → 透明降级 → 熔断开闸 → 恢复回主选")
    void fullFailoverStory() throws Exception {
        // 1. 注入主选故障
        rest.postForEntity("/admin/mock/mock-primary/fail?on=true", null, String.class);

        // 2. 连续 5 次请求：客户端全程 200，由 fallback 承接。
        //    前 4 次主选被尝试后降级（degraded=true）；第 4 次错误后熔断开闸，
        //    第 5 次 fallback 直接排为主选（degraded=false）——备胎转正
        for (int i = 1; i <= 5; i++) {
            ResponseEntity<String> response = chat("第 " + i + " 次请求");
            assertEquals(200, response.getStatusCode().value(), "客户端不应感知上游故障");
            assertEquals("mock-fallback", response.getHeaders().getFirst("X-Gateway-Provider"));
            assertEquals(String.valueOf(i <= 4), response.getHeaders().getFirst("X-Gateway-Degraded"),
                    "第 " + i + " 次请求的降级标记");
        }

        // 3. 主选熔断器已开闸
        JsonNode state = mapper.readTree(rest.getForEntity("/admin/state", String.class).getBody());
        assertEquals("OPEN", state.path("providers").path("mock-primary").path("circuit_breaker").asText());

        // 4. 修复故障，等待熔断冷却自动进入半开
        rest.postForEntity("/admin/mock/mock-primary/fail?on=false", null, String.class);
        Thread.sleep(1500);

        // 5. 半开探测流量回到主选，成功即恢复
        ResponseEntity<String> recovered = chat("恢复验证");
        assertEquals(200, recovered.getStatusCode().value());
        assertEquals("mock-primary", recovered.getHeaders().getFirst("X-Gateway-Provider"));
    }

    private ResponseEntity<String> chat(String content) {
        Map<String, Object> body = Map.of(
                "model", "gw-auto",
                "messages", List.of(Map.of("role", "user", "content", content)));
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
        headers.setBearerAuth("sk-demo-full");
        headers.set("X-Gateway-Cache-Bypass", "true");
        return rest.exchange("/v1/chat/completions", org.springframework.http.HttpMethod.POST,
                new org.springframework.http.HttpEntity<>(body, headers), String.class);
    }
}
