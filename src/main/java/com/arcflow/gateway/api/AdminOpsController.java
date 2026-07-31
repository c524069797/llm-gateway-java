package com.arcflow.gateway.api;

import com.arcflow.gateway.billing.BillingChannel;
import com.arcflow.gateway.billing.BillingChaos;
import com.arcflow.gateway.billing.BillingLedger;
import com.arcflow.gateway.billing.ReconciliationService;
import com.arcflow.gateway.billing.RequestLogStore;
import com.arcflow.gateway.cache.SemanticCache;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/** 缓存 / 账单 / 对账运维端点（演示与内网运维用，不做鉴权） */
@RestController
@RequestMapping("/admin")
public class AdminOpsController {

    private final SemanticCache cache;
    private final BillingChannel channel;
    private final BillingChaos chaos;
    private final BillingLedger ledger;
    private final RequestLogStore requestLog;
    private final ReconciliationService reconciliation;

    public AdminOpsController(SemanticCache cache, BillingChannel channel, BillingChaos chaos,
                              BillingLedger ledger, RequestLogStore requestLog,
                              ReconciliationService reconciliation) {
        this.cache = cache;
        this.channel = channel;
        this.chaos = chaos;
        this.ledger = ledger;
        this.requestLog = requestLog;
        this.reconciliation = reconciliation;
    }

    @GetMapping("/cache/stats")
    public Map<String, Object> cacheStats() {
        return cache.stats();
    }

    @PostMapping("/cache/clear")
    public Map<String, Object> cacheClear() {
        cache.clear();
        return Map.of("cleared", true, "stats", cache.stats());
    }

    @GetMapping("/billing/report")
    public Map<String, Object> billingReport() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("transport", channel.transportName());
        report.put("pending", channel.pending());
        report.put("chaos", Map.of("pending_drops", chaos.pendingDrops(), "total_dropped", chaos.totalDropped()));
        report.put("request_log", Map.of("count", requestLog.all().size(), "total_cost", requestLog.totalCost()));
        report.put("ledger", ledger.summary());
        return report;
    }

    @PostMapping("/billing/chaos")
    public Map<String, Object> billingChaos(@RequestParam("drop") int drop) {
        chaos.dropNext(drop);
        return Map.of("will_drop_next", drop);
    }

    @PostMapping("/reconcile")
    public ReconciliationService.Report reconcile(
            @RequestParam(value = "compensate", defaultValue = "false") boolean compensate) {
        return reconciliation.reconcile(compensate);
    }
}
