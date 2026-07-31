package com.arcflow.gateway.billing;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 对账：网关请求流水（应入账）vs 账本（实入账）。
 * 漏账（有流水无账本）→ 可补偿重发；孤账（有账本无流水）→ 异常，只报告不自动处理。
 * 这是"最终一致 + 对账兜底"模式：通道尽力可靠，对账是最后一道防线。
 */
@Component
public class ReconciliationService {

    public record Report(
            int logCount,
            int ledgerCount,
            int matched,
            List<String> missingRequestIds,
            List<String> orphanRequestIds,
            double logCost,
            double ledgerCost,
            int compensated,
            long duplicatesBlocked) {
    }

    private final RequestLogStore requestLog;
    private final BillingLedger ledger;
    private final UsageRecorder recorder;

    public ReconciliationService(RequestLogStore requestLog, BillingLedger ledger, UsageRecorder recorder) {
        this.requestLog = requestLog;
        this.ledger = ledger;
        this.recorder = recorder;
    }

    public Report reconcile(boolean compensate) {
        Map<String, UsageEvent> logs = requestLog.byRequestId();
        List<UsageEvent> ledgerEntries = ledger.entries();

        List<String> missing = new ArrayList<>();
        for (String requestId : logs.keySet()) {
            if (!ledger.contains(requestId)) {
                missing.add(requestId);
            }
        }
        List<String> orphan = new ArrayList<>();
        for (UsageEvent entry : ledgerEntries) {
            if (!logs.containsKey(entry.requestId())) {
                orphan.add(entry.requestId());
            }
        }

        int compensated = 0;
        if (compensate) {
            for (String requestId : missing) {
                recorder.republish(logs.get(requestId));
                compensated++;
            }
        }

        double ledgerCost = ledgerEntries.stream().mapToDouble(UsageEvent::cost).sum();
        return new Report(
                logs.size(),
                ledgerEntries.size(),
                logs.size() - missing.size(),
                missing,
                orphan,
                round(requestLog.totalCost()),
                round(ledgerCost),
                compensated,
                ledger.duplicatesBlocked());
    }

    private double round(double value) {
        return Math.round(value * 1_000_000) / 1_000_000.0;
    }
}
