package com.arcflow.gateway.billing;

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
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 账单链路端到端：请求 → 事件 → 账本平账；chaos 丢事件 → 对账抓漏 → 补偿归平；消费幂等 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class BillingReconcileTest {

    @Autowired
    TestRestTemplate rest;

    @Autowired
    ReconciliationService reconciliation;

    @Autowired
    BillingChaos chaos;

    @Autowired
    BillingLedger ledger;

    @Test
    @DisplayName("端到端：正常入账 → chaos 丢事件 → 对账抓漏 → 补偿归平")
    void reconcileStory() {
        // 0. 排干历史 pending，确保基线平账
        await("基线平账", () -> reconciliation.reconcile(false).missingRequestIds().isEmpty());

        // 1. 正常请求入账
        String normalId = chatAndGetRequestId("账单演示正常请求");
        await("正常事件落账", () -> ledger.contains(normalId));

        // 2. chaos 丢弃下一个事件 → 该请求有流水无账本
        chaos.dropNext(1);
        String lostId = chatAndGetRequestId("账单演示被丢事件的请求");
        assertEquals(0, chaos.pendingDrops(), "chaos 应恰好消耗一次");

        // 3. 对账抓出漏账
        await("漏账被对账发现", () ->
                reconciliation.reconcile(false).missingRequestIds().contains(lostId));
        assertFalse(ledger.contains(lostId), "补偿前账本不应有该条");

        // 4. 补偿重发 → 账本归平
        ReconciliationService.Report compensated = reconciliation.reconcile(true);
        assertTrue(compensated.compensated() >= 1);
        await("补偿事件落账", () -> ledger.contains(lostId));
        await("对账归平", () -> reconciliation.reconcile(false).missingRequestIds().isEmpty());
    }

    @Test
    @DisplayName("消费幂等：同一 requestId 事件重复投递只入账一次")
    void ledgerIdempotent() {
        UsageEvent event = new UsageEvent("dup-req-1", "sk-demo-full", "demo-app",
                "mock-primary", "gw-auto", 10, 10, 20, 0.0001, System.currentTimeMillis());
        long blockedBefore = ledger.duplicatesBlocked();

        assertTrue(ledger.apply(event), "首次入账成功");
        assertFalse(ledger.apply(event), "重复投递被幂等挡下");
        assertEquals(blockedBefore + 1, ledger.duplicatesBlocked());
    }

    private String chatAndGetRequestId(String content) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth("sk-demo-full");
        headers.set("X-Gateway-Cache-Bypass", "true");
        Map<String, Object> body = Map.of(
                "model", "gw-auto",
                "messages", List.of(Map.of("role", "user", "content", content)));
        ResponseEntity<String> response = rest.exchange("/v1/chat/completions", HttpMethod.POST,
                new HttpEntity<>(body, headers), String.class);
        assertEquals(200, response.getStatusCode().value());
        String requestId = response.getHeaders().getFirst("X-Gateway-Request-Id");
        assertNotNull(requestId);
        return requestId;
    }

    private void await(String what, BooleanSupplier condition) {
        for (int i = 0; i < 60; i++) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertTrue(condition.getAsBoolean(), "等待超时: " + what);
    }
}
