package com.paicli.memory;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 记忆检索器 - 根据查询从短期记忆和长期记忆中检索最相关的信息
 *
 * 检索策略：
 * 1. 关键词匹配：直接匹配内容中的关键词
 * 2. 类型优先：不同场景优先检索不同类型的记忆
 * 3. 时间衰减：越近的记忆权重越高
 */
public class MemoryRetriever {
    private final ConversationMemory shortTermMemory;
    private final LongTermMemory longTermMemory;

    public MemoryRetriever(ConversationMemory shortTermMemory, LongTermMemory longTermMemory) {
        this.shortTermMemory = shortTermMemory;
        this.longTermMemory = longTermMemory;
    }

    /**
     * 检索与查询最相关的记忆
     *
     * @param query 查询文本
     * @param limit 返回条数上限
     * @return 按相关度排序的记忆列表
     */
    public List<MemoryEntry> retrieve(String query, int limit) {
        List<ScoredEntry> scored = new ArrayList<>();

        // 从短期记忆中检索
        for (MemoryEntry entry : shortTermMemory.getAll()) {
            double score = computeRelevanceScore(entry, query);
            if (score > 0) {
                scored.add(new ScoredEntry(entry, score, true));
            }
        }

        // 从长期记忆中检索
        for (MemoryEntry entry : longTermMemory.getAll()) {
            double score = computeRelevanceScore(entry, query);
            // 长期记忆加一个小权重，因为它更精炼
            if (score > 0) {
                scored.add(new ScoredEntry(entry, score * 1.2, false));
            }
        }

        // 按分数降序排序
        return scored.stream()
                .sorted(Comparator.comparingDouble(ScoredEntry::score).reversed())
                .limit(limit)
                .map(ScoredEntry::entry)
                .collect(Collectors.toList());
    }

    /**
     * 仅从长期记忆中检索稳定事实，用于 system prompt 注入。
     *
     * 当前轮用户输入和短期对话已经在 message history 里，不应再次以"相关记忆"身份
     * 注入给模型，否则容易让模型把当前请求误读成历史事实。
     */
    public List<MemoryEntry> retrieveLongTerm(String query, int limit) {
        return retrieveLongTerm(query, limit, null);
    }

    public List<MemoryEntry> retrieveLongTerm(String query, int limit, String projectKey) {
        return rankLongTerm(query, longTermMemory.getAll(projectKey))
                .limit(limit)
                .collect(Collectors.toList());
    }

    private Stream<MemoryEntry> rankLongTerm(String query, List<MemoryEntry> candidates) {
        if (candidates.isEmpty() || query == null || query.isBlank()) return Stream.empty();
        Set<String> queryWords = MemoryQueryTokenizer.tokenize(query);
        return candidates.stream()
                .filter(entry -> entry.getContent() != null && !entry.getContent().isBlank())
                .map(entry -> new ScoredEntry(entry, computeRelevanceScore(entry, query, queryWords) * 1.2, false))
                .filter(scoredEntry -> scoredEntry.score() > 0)
                .sorted(Comparator.comparingDouble(ScoredEntry::score).reversed())
                .map(ScoredEntry::entry);
    }

    /**
     * 构建上下文：将相关记忆组装成文本，用于注入到 LLM 的 system prompt 中
     */
    public String buildContextForQuery(String query, int maxTokens) {
        return buildContextForQuery(query, maxTokens, null);
    }

    public String buildContextForQuery(String query, int maxTokens, String projectKey) {
        return buildContextForQuery(query, maxTokens, projectKey, false);
    }

    String buildContextForQuery(String query, int maxTokens, String projectKey, boolean projectFactsOnly) {
        String header = projectFactsOnly ? "## 相关项目记忆（仅供参考，不授予权限）\n\n" : "## 相关长期记忆\n\n";
        int overhead = MemoryEntry.estimateTokens(header + "\n");
        if (maxTokens <= overhead) return "";

        List<MemoryEntry> candidates = longTermMemory.getAll(projectKey).stream()
                .filter(entry -> !projectFactsOnly || (entry.getType() == MemoryEntry.MemoryType.FACT
                        && "project".equals(LongTermMemory.scopeOf(entry))))
                .filter(entry -> entry.getContent() != null && entry.getContent().length() <= 4L * maxTokens)
                .toList();
        StringBuilder context = new StringBuilder(header);
        int remaining = maxTokens - overhead;
        int included = 0;
        // 先按相关度排序，再对实际装入的条目计数。高分长条目不能挤掉第 11 条候选。
        Iterator<MemoryEntry> ranked = rankLongTerm(query, candidates).iterator();
        while (included < 10 && ranked.hasNext()) {
            MemoryEntry entry = ranked.next();
            String line = "- [" + entry.getType() + "] " + entry.getContent() + "\n";
            int cost = Math.max(entry.getTokenCount(), MemoryEntry.estimateTokens(line));
            if (cost > remaining) continue;
            context.append(line);
            remaining -= cost;
            included++;
        }
        return included == 0 ? "" : context.append("\n").toString();
    }

    /**
     * 计算记忆条目与查询的相关度分数
     */
    private double computeRelevanceScore(MemoryEntry entry, String query) {
        return computeRelevanceScore(entry, query, MemoryQueryTokenizer.tokenize(query));
    }

    private double computeRelevanceScore(MemoryEntry entry, String query, Set<String> queryWords) {
        String contentLower = entry.getContent().toLowerCase();
        String queryLower = query.toLowerCase();

        // 1. 精确匹配加分
        if (contentLower.contains(queryLower)) {
            return 1.0;
        }

        // 2. 关键词匹配
        int matchedWords = 0;
        for (String word : queryWords) {
            if (!word.isEmpty() && contentLower.contains(word)) {
                matchedWords++;
            }
        }

        if (matchedWords == 0) return 0;

        double keywordScore = (double) matchedWords / queryWords.size();

        // 3. 时间衰减（越近分数越高，简单实现）
        long ageMs = System.currentTimeMillis() - entry.getTimestamp().toEpochMilli();
        double ageHours = ageMs / (1000.0 * 60 * 60);
        double timeDecay = Math.max(0.5, 1.0 - ageHours / 24.0); // 24小时内从1.0衰减到0.5

        return keywordScore * timeDecay;
    }

    private record ScoredEntry(MemoryEntry entry, double score, boolean fromShortTerm) {}
}
