package com.arcflow.gateway.cache;

import com.arcflow.gateway.config.CacheProperties;
import com.arcflow.gateway.model.ChatCompletionRequest;
import com.arcflow.gateway.model.ChatCompletionResponse;
import com.arcflow.gateway.model.ChatMessage;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 语义缓存：归一化精确匹配优先，miss 后对同模型条目做 bigram 余弦相似匹配（≥阈值）。
 * TTL + LRU 双淘汰；只缓存非流式、低温（temperature 空或 ≤0.7）请求——高温请求期望多样性，缓存违背语义。
 * 命中不消耗上游 token，因此不计 TPM、不进账单；RPM 照扣保护网关自身。
 */
@Component
public class SemanticCache {

    /** 相似扫描仅对短请求启用，长上下文只做精确匹配，避免遍历成本失控 */
    private static final int SIMILARITY_MAX_CHARS = 2000;

    public record Entry(ChatCompletionResponse response, String provider, String model,
                        String normalizedText, long cachedAtMs) {
    }

    private final CacheProperties props;
    private final LinkedHashMap<String, Entry> store;
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong misses = new AtomicLong();

    public SemanticCache(CacheProperties props) {
        this.props = props;
        this.store = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
                return size() > props.capacity();
            }
        };
    }

    public boolean cacheable(ChatCompletionRequest request) {
        if (!props.isEnabled() || request.streaming()) {
            return false;
        }
        return request.temperature() == null || request.temperature() <= 0.7;
    }

    public Optional<Entry> lookup(ChatCompletionRequest request) {
        if (!cacheable(request)) {
            return Optional.empty();
        }
        String model = modelOf(request);
        String text = normalizedText(request);
        long now = System.currentTimeMillis();
        synchronized (store) {
            Entry exact = store.get(keyOf(model, text));
            if (exact != null && fresh(exact, now)) {
                hits.incrementAndGet();
                return Optional.of(exact);
            }
            if (exact != null) {
                store.remove(keyOf(model, text));
            }
            if (text.length() <= SIMILARITY_MAX_CHARS) {
                for (Entry candidate : store.values()) {
                    if (candidate.model().equals(model) && fresh(candidate, now)
                            && TextSimilarity.bigramCosine(text, candidate.normalizedText()) >= props.threshold()) {
                        hits.incrementAndGet();
                        return Optional.of(candidate);
                    }
                }
            }
        }
        misses.incrementAndGet();
        return Optional.empty();
    }

    public void put(ChatCompletionRequest request, ChatCompletionResponse response, String provider) {
        if (!cacheable(request)) {
            return;
        }
        String model = modelOf(request);
        String text = normalizedText(request);
        Entry entry = new Entry(response, provider, model, text, System.currentTimeMillis());
        synchronized (store) {
            store.put(keyOf(model, text), entry);
        }
    }

    public Map<String, Object> stats() {
        synchronized (store) {
            return Map.of("enabled", props.isEnabled(), "size", store.size(),
                    "hits", hits.get(), "misses", misses.get(),
                    "ttl_ms", props.effectiveTtl().toMillis(),
                    "similarity_threshold", props.threshold());
        }
    }

    public void clear() {
        synchronized (store) {
            store.clear();
        }
    }

    private boolean fresh(Entry entry, long nowMs) {
        return nowMs - entry.cachedAtMs() <= props.effectiveTtl().toMillis();
    }

    private String modelOf(ChatCompletionRequest request) {
        return request.model() != null ? request.model() : "gw-auto";
    }

    private String normalizedText(ChatCompletionRequest request) {
        return request.messages().stream()
                .map(m -> m.role() + ":" + TextSimilarity.normalize(m.content()))
                .collect(Collectors.joining("|"));
    }

    private String keyOf(String model, String normalizedText) {
        return model + "\n" + normalizedText;
    }
}
