package com.arcflow.gateway.routing;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 供应商近期延迟滑动窗口（内存态，仅记录成功调用）。
 * 只承担延迟因子；健康因子以熔断器状态为唯一权威。无样本的供应商在打分时取中性乐观值
 * 而非默认惩罚——失败的惩罚交给熔断器，避免故障/新上线供应商被延迟因子饿死。
 */
@Component
public class ProviderStats {

    private static final int WINDOW = 20;

    private final Map<String, Deque<Long>> latencies = new ConcurrentHashMap<>();

    public void record(String provider, long latencyMs) {
        Deque<Long> window = latencies.computeIfAbsent(provider, k -> new ArrayDeque<>());
        // 短临界区且无 IO，虚拟线程 pinning 无实际影响
        synchronized (window) {
            window.addLast(latencyMs);
            while (window.size() > WINDOW) {
                window.removeFirst();
            }
        }
    }

    /** 近期平均延迟；无样本返回 empty，由打分侧决定中性处理 */
    public OptionalDouble avgLatency(String provider) {
        Deque<Long> window = latencies.get(provider);
        if (window == null) {
            return OptionalDouble.empty();
        }
        synchronized (window) {
            if (window.isEmpty()) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(window.stream().mapToLong(Long::longValue).average().orElseThrow());
        }
    }

    /** 熔断闭合视为供应商恢复，历史延迟样本清零重新观察 */
    public void reset(String provider) {
        latencies.remove(provider);
    }
}
