package com.arcflow.gateway.cache;

import java.util.HashMap;
import java.util.Map;

/** 演示级文本相似度：归一化 + 字符 bigram 余弦。生产替换为 embedding + 向量索引（见 README 演进） */
public final class TextSimilarity {

    private TextSimilarity() {
    }

    /** 小写化并去除空白与中英文标点，保留语义字符 */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase().replaceAll("[\\s\\p{Punct}，。！？、：；“”‘’（）【】《》]+", "");
    }

    public static double bigramCosine(String a, String b) {
        if (a.equals(b)) {
            return 1.0;
        }
        Map<String, Integer> va = bigrams(a);
        Map<String, Integer> vb = bigrams(b);
        if (va.isEmpty() || vb.isEmpty()) {
            return 0.0;
        }
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (Map.Entry<String, Integer> e : va.entrySet()) {
            normA += (double) e.getValue() * e.getValue();
            Integer other = vb.get(e.getKey());
            if (other != null) {
                dot += (double) e.getValue() * other;
            }
        }
        for (int v : vb.values()) {
            normB += (double) v * v;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private static Map<String, Integer> bigrams(String s) {
        Map<String, Integer> map = new HashMap<>();
        for (int i = 0; i < s.length() - 1; i++) {
            map.merge(s.substring(i, i + 2), 1, Integer::sum);
        }
        return map;
    }
}
