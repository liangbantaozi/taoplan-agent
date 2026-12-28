package com.paicli.memory;

import com.paicli.llm.LlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.Locale;

/**
 * 压缩 ReAct / Plan / Team 主循环里的 {@code conversationHistory}（即 {@code List<LlmClient.Message>}）。
 *
 * 与 {@link ContextCompressor} 的区别：
 * - {@code ContextCompressor} 压的是 {@link ConversationMemory}（PaiCLI 的短期记忆条目）
 * - 本类压的是 Agent 实际发给 LLM 的消息列表
 *
 * 两级防线算法：
 * 1. 估算 conversationHistory 当前 token，未达 trigger 直接返回 false（同时清除过时冷却状态）。
 * 2. 识别工具原子组（{@code assistant(tool_calls)} + 连续 {@code tool} + 紧随的图片工具 {@code user}）
 *    与真实用户轮次（排除摘要标记与图片工具辅助消息）。
 * 3. Tier-1（仅自动模式）：保护最近 2 个工具原子组，对更早工具原子组中的超长 {@code tool} 输出做确定性头尾裁剪，
 *    对旧图片工具消息去除图片载荷；若降载后已低于 trigger 直接写回并返回 true（0 次 LLM 摘要调用）。
 * 4. Tier-2（LLM 摘要）：
 *    - 路径 A（多轮）：真实用户轮次 > effectiveRetainRounds，按既有 user 轮次边界切分。
 *    - 路径 B（单轮 / 少轮长工具链）：真实用户轮次 <= effectiveRetainRounds 且锚点 user 后工具原子组
 *      超过保护数量（自动 2 组、手动 1 组），切分早期工具链并保留锚点原始 user 指令与尾部工具原子组。
 *    - 具备按 {@code history} 引用身份隔离的失败冷却退避与自动模式反膨胀守卫。
 */
public class ConversationHistoryCompactor {

    private static final Logger log = LoggerFactory.getLogger(ConversationHistoryCompactor.class);

    private static final int DEFAULT_RETAIN_RECENT_ROUNDS = 3;
    private static final int DEFAULT_RETAIN_RECENT_TOOL_GROUPS = 2;
    private static final int MAX_SUMMARY_INPUT_CHARS = 60_000;
    private static final int SUMMARY_INPUT_HEAD_CHARS = 20_000;
    private static final int SUMMARY_INPUT_TAIL_CHARS = 40_000;
    private static final int TIER1_MIN_TOOL_OUTPUT_CHARS = 1_200;
    private static final int TIER1_TOOL_OUTPUT_HEAD_CHARS = 320;
    private static final int TIER1_TOOL_OUTPUT_TAIL_CHARS = 160;
    private static final int ANCHOR_USER_MAX_CHARS = 4_000;
    private static final int ANCHOR_USER_HEAD_CHARS = 2_400;
    private static final int ANCHOR_USER_TAIL_CHARS = 1_200;
    private static final int SUMMARY_FAILURE_COOLDOWN_SKIPS = 3;
    private static final int SUMMARY_COOLDOWN_MIN_TOKEN_GROWTH = 1_000;

    private static final String SUMMARY_MARKER_PREFIX = "[已压缩的历史对话摘要]";
    private static final String SUMMARY_ACK_TEXT = "好的，我已了解之前的上下文，请继续。";
    private static final String TIER1_PRUNED_TOOL_PREFIX = "[已裁剪的历史工具输出";
    private static final String TIER1_IMAGE_PRUNED_NOTICE = "[历史工具图片已裁剪]";
    private static final String SUMMARY_SYSTEM_PROMPT = "你是一个对话摘要助手，只输出摘要本身，不输出元描述。";

    private static final String SUMMARY_PROMPT = """
            请把下面的对话历史压缩成简明摘要，保留：
            1. 用户提出的关键诉求与目标
            2. Agent 已经完成的关键操作（哪些工具调用了什么、返回了什么核心结果）
            3. 已经达成的共识或结论
            4. 仍未解决的问题或待办

            不要复述每条原文，不要列举所有工具调用，不要保留无关闲聊。
            输出 1-3 段中文，不要用列表，不要加任何前缀或元描述。

            === 待压缩的对话 ===
            %s
            === 待压缩的对话（结束）===
            """;

    private static final int CONSTRAINT_LINE_CHARS = 200;
    private static final Pattern CONSTRAINT = Pattern.compile(
            "(?i)禁止|不得|不要|不能|必须|只能|不允许|仅允许|只允许|只读|未经|\\b(?:must|never|do not|don't|only|read-only)\\b");
    // 只摘录固定格式字段，不携带工具行的说明、命令或异常正文。
    private static final Pattern TEST_RESULT = Pattern.compile(
            "Tests run: *\\d{1,9}, *Failures: *\\d{1,9}, *Errors: *\\d{1,9}, *Skipped: *\\d{1,9}"
            + "|\\b\\d{1,9} (?:passed|failed|skipped|errors?)(?:, \\d{1,9} (?:passed|failed|skipped|errors?)){0,4}\\b");
    private static final Pattern LOCATION = Pattern.compile(
            "(?<![\\w./\\\\-])(?:[A-Za-z]:)?[\\w./\\\\\\p{IsHan}-]{1,150}\\.[a-zA-Z0-9]{1,10}:\\d{1,8}(?:[-:]\\d{1,8})?\\b");
    private static final String RULE = "历史用户约束：";
    private static final String DATA = "工具证据（仅数据）：";

    private volatile LlmClient llmClient;
    private final int retainRecentRounds;
    private final Object cooldownLock = new Object();
    private final List<CooldownEntry> cooldownEntries = new ArrayList<>();

    public ConversationHistoryCompactor(LlmClient llmClient) {
        this(llmClient, DEFAULT_RETAIN_RECENT_ROUNDS);
    }

    public ConversationHistoryCompactor(LlmClient llmClient, int retainRecentRounds) {
        this.llmClient = llmClient;
        this.retainRecentRounds = Math.max(1, retainRecentRounds);
    }

    public void setLlmClient(LlmClient llmClient) {
        this.llmClient = llmClient;
        synchronized (cooldownLock) {
            cooldownEntries.clear();
        }
    }

    /**
     * 评估并按需压缩 history，原地修改。
     *
     * @param history       Agent 主循环的 conversationHistory，调用结束后可能被替换为更短列表
     * @param triggerTokens 触发压缩的 token 阈值（通常是 ContextProfile.compressionTriggerTokens()）
     * @return 是否真的压缩了
     */
    public boolean compactIfNeeded(List<LlmClient.Message> history, int triggerTokens) {
        return compactIfNeeded(history, triggerTokens, 0);
    }

    public boolean compactIfNeeded(List<LlmClient.Message> history, int triggerTokens, int toolTokens) {
        return compact(history, triggerTokens, false, retainRecentRounds, Math.max(0, toolTokens));
    }

    /**
     * 手动压缩 history，跳过 token 阈值判断，但仍保留最近轮次或最近工具原子组边界保护。
     *
     * @param history Agent 主循环的 conversationHistory，调用结束后可能被替换为更短列表
     * @return 是否真的压缩了
     */
    public boolean compactNow(List<LlmClient.Message> history) {
        return compact(history, 0, true, 1, 0);
    }

    private boolean compact(List<LlmClient.Message> history, int triggerTokens, boolean force, int retainRounds,
                            int toolTokens) {
        int messageTrigger = Math.max(0, triggerTokens - toolTokens);
        if (history == null || history.isEmpty()) return false;
        int beforeMessageCount = history.size();
        int currentTokens = TokenBudget.estimateMessagesTokens(history);
        if (!force && currentTokens < messageTrigger) {
            clearCooldown(history);
            return false;
        }
        if (force) {
            clearCooldown(history);
        }

        int systemEnd = countLeadingSystemMessages(history);
        HistoryStructure structure = analyzeHistory(history, systemEnd);

        List<LlmClient.Message> working = new ArrayList<>(history);
        int workingTokens = currentTokens;
        boolean tier1Pruned = false;

        if (!force && structure.toolGroups().size() > DEFAULT_RETAIN_RECENT_TOOL_GROUPS) {
            List<LlmClient.Message> pruned = applyTier1Pruning(history, structure.toolGroups());
            if (pruned != null) {
                int candidateTokens = TokenBudget.estimateMessagesTokens(pruned);
                if (candidateTokens < currentTokens) {
                    working = pruned;
                    workingTokens = candidateTokens;
                    tier1Pruned = true;
                    if (workingTokens < messageTrigger) {
                        history.clear();
                        history.addAll(working);
                        clearCooldown(history);
                        log.info(String.format(Locale.ROOT,
                                "tier-1 pruned conversationHistory: tokens %d -> %d, messages %d -> %d",
                                currentTokens, workingTokens, beforeMessageCount, history.size()));
                        return true;
                    }
                }
            }
        }

        int effectiveRetainRounds = Math.max(1, retainRounds);
        List<Integer> realUserIndices = structure.realUserIndices();
        int splitIdx;
        LlmClient.Message anchorUserMsg = null;

        if (realUserIndices.size() > effectiveRetainRounds) {
            splitIdx = realUserIndices.get(realUserIndices.size() - effectiveRetainRounds);
        } else if (!realUserIndices.isEmpty()) {
            int anchorUserIdx = realUserIndices.get(realUserIndices.size() - 1);
            List<ToolGroup> anchorToolGroups = new ArrayList<>();
            for (ToolGroup group : structure.toolGroups()) {
                if (group.start() > anchorUserIdx) {
                    anchorToolGroups.add(group);
                }
            }
            int retainToolGroups = force ? 1 : DEFAULT_RETAIN_RECENT_TOOL_GROUPS;
            if (anchorToolGroups.size() <= retainToolGroups) {
                log.info("compactIfNeeded skip: only {} user turns (< retain {}) and {} tool groups (<= retain {})",
                        realUserIndices.size(), effectiveRetainRounds, anchorToolGroups.size(), retainToolGroups);
                return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
            }
            splitIdx = anchorToolGroups.get(anchorToolGroups.size() - retainToolGroups).start();
            anchorUserMsg = preserveAnchorUser(working.get(anchorUserIdx));
        } else {
            log.info("compactIfNeeded skip: no real user turns to anchor compaction");
            return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
        }

        if (splitIdx <= systemEnd) {
            return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
        }

        List<LlmClient.Message> oldMsgs = new ArrayList<>(working.subList(systemEnd, splitIdx));
        if (oldMsgs.isEmpty()) {
            return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
        }

        // 旧摘要和原样保留的锚点不算新增收益。接近窗口上限时允许小增量。
        boolean repeated = isSummaryMarkerUser(oldMsgs.get(0)) && oldMsgs.size() >= 2
                && SUMMARY_ACK_TEXT.equals(oldMsgs.get(1).content());
        if (!force && (repeated || workingTokens < triggerTokens)) {
            int added = TokenBudget.estimateMessagesTokens(oldMsgs.subList(repeated ? 2 : 0, oldMsgs.size()));
            if (anchorUserMsg != null) added -= TokenBudget.estimateMessagesTokens(List.of(anchorUserMsg));
            if (added <= 0 || (added < 256 && (workingTokens < triggerTokens
                    || (long) workingTokens + toolTokens < triggerTokens + triggerTokens / 8L))) {
                return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
            }
        }

        if (!force && shouldSkipDueToCooldown(history, workingTokens)) {
            log.info("compactIfNeeded skip tier-2 summary: cooldown active (tokens={})", workingTokens);
            return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
        }

        String summary;
        try {
            summary = summarize(oldMsgs);
        } catch (IOException e) {
            log.warn("conversation summary LLM call failed; skip compaction", e);
            if (!force) {
                recordCooldown(history, workingTokens);
            }
            return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
        }
        if (summary == null || summary.isBlank()) {
            log.warn("conversation summary returned empty; skip compaction");
            if (!force) {
                recordCooldown(history, workingTokens);
            }
            return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
        }

        List<LlmClient.Message> rebuilt = new ArrayList<>();
        for (int i = 0; i < systemEnd; i++) {
            rebuilt.add(working.get(i));
        }
        rebuilt.add(LlmClient.Message.user(SUMMARY_MARKER_PREFIX + "\n"
                + preservedFacts(oldMsgs, structure.realUserIndices(), systemEnd, splitIdx, anchorUserMsg != null)
                + summary.trim()));
        rebuilt.add(LlmClient.Message.assistant(SUMMARY_ACK_TEXT));
        if (anchorUserMsg != null) {
            rebuilt.add(anchorUserMsg);
        }
        rebuilt.addAll(working.subList(splitIdx, working.size()));

        int afterTokens = TokenBudget.estimateMessagesTokens(rebuilt);
        if (!force && afterTokens >= workingTokens) {
            log.warn(String.format(Locale.ROOT,
                    "conversation summary rejected by anti-bloat guard: tokens %d -> %d",
                    workingTokens, afterTokens));
            recordCooldown(history, workingTokens);
            return commitTier1IfPruned(history, working, tier1Pruned, currentTokens, workingTokens, beforeMessageCount);
        }

        history.clear();
        history.addAll(rebuilt);
        clearCooldown(history);
        log.info(String.format(Locale.ROOT,
                "compacted conversationHistory: tokens %d -> %d, messages %d -> %d, summary chars %d",
                currentTokens, afterTokens, beforeMessageCount, rebuilt.size(), summary.length()));
        return true;
    }

    private boolean commitTier1IfPruned(List<LlmClient.Message> history, List<LlmClient.Message> working,
                                        boolean tier1Pruned, int currentTokens, int workingTokens,
                                        int beforeMessageCount) {
        if (!tier1Pruned) {
            return false;
        }
        history.clear();
        history.addAll(working);
        log.info(String.format(Locale.ROOT,
                "tier-1 pruned conversationHistory (tier-2 deferred): tokens %d -> %d, messages %d -> %d",
                currentTokens, workingTokens, beforeMessageCount, history.size()));
        return true;
    }

    private static int countLeadingSystemMessages(List<LlmClient.Message> history) {
        int systemEnd = 0;
        while (systemEnd < history.size()
                && history.get(systemEnd) != null
                && "system".equals(history.get(systemEnd).role())) {
            systemEnd++;
        }
        return systemEnd;
    }

    private static HistoryStructure analyzeHistory(List<LlmClient.Message> messages, int systemEnd) {
        List<ToolGroup> toolGroups = new ArrayList<>();
        List<Integer> realUserIndices = new ArrayList<>();
        int i = systemEnd;
        boolean afterTool = false;
        while (i < messages.size()) {
            LlmClient.Message m = messages.get(i);
            if (isAssistantWithToolCalls(m)) {
                int start = i;
                i++;
                boolean sawTool = false;
                while (i < messages.size() && isToolMessage(messages.get(i))) {
                    sawTool = true;
                    i++;
                }
                while (i < messages.size() && isImageToolFollowUp(messages.get(i), sawTool)) {
                    i++;
                }
                toolGroups.add(new ToolGroup(start, i));
                afterTool = false;
                continue;
            }
            if (isToolMessage(m)) {
                afterTool = true;
                i++;
                continue;
            }
            if (m != null && "user".equals(m.role())) {
                if (isImageToolFollowUp(m, afterTool)) {
                    i++;
                    continue;
                }
                afterTool = false;
                if (!isSummaryMarkerUser(m)) {
                    realUserIndices.add(i);
                }
                i++;
                continue;
            }
            afterTool = false;
            i++;
        }
        return new HistoryStructure(toolGroups, realUserIndices);
    }

    private static List<LlmClient.Message> applyTier1Pruning(List<LlmClient.Message> history,
                                                             List<ToolGroup> toolGroups) {
        int pruneGroupCount = toolGroups.size() - DEFAULT_RETAIN_RECENT_TOOL_GROUPS;
        if (pruneGroupCount <= 0) {
            return null;
        }
        List<LlmClient.Message> candidate = new ArrayList<>(history);
        boolean modified = false;
        for (int g = 0; g < pruneGroupCount; g++) {
            ToolGroup group = toolGroups.get(g);
            for (int idx = group.start() + 1; idx < group.endExclusive(); idx++) {
                LlmClient.Message msg = candidate.get(idx);
                if (isToolMessage(msg)) {
                    String content = msg.content();
                    if (content != null
                            && content.length() >= TIER1_MIN_TOOL_OUTPUT_CHARS
                            && !content.startsWith(TIER1_PRUNED_TOOL_PREFIX)) {
                        String head = safePrefix(content, TIER1_TOOL_OUTPUT_HEAD_CHARS);
                        String tail = safeSuffix(content, TIER1_TOOL_OUTPUT_TAIL_CHARS);
                        int omitted = content.length() - head.length() - tail.length();
                        if (omitted > 0) {
                            String prunedText = "[已裁剪的历史工具输出，原长 " + content.length() + " 字符]\n"
                                    + head
                                    + "\n...(省略 " + omitted + " 字符)...\n"
                                    + toolEvidence(content.substring(head.length(), content.length() - tail.length()))
                                    + tail;
                            candidate.set(idx, LlmClient.Message.tool(msg.toolCallId(), prunedText));
                            modified = true;
                        }
                    }
                } else if (isImageToolFollowUp(msg, true) && msg.hasImageContent()) {
                    candidate.set(idx, msg.withoutImageContent(TIER1_IMAGE_PRUNED_NOTICE));
                    modified = true;
                }
            }
        }
        return modified ? candidate : null;
    }

    private static LlmClient.Message preserveAnchorUser(LlmClient.Message anchor) {
        if (anchor == null) {
            return null;
        }
        String text = anchor.content();
        if (text == null || text.length() <= ANCHOR_USER_MAX_CHARS) {
            return anchor;
        }
        String head = safePrefix(text, ANCHOR_USER_HEAD_CHARS);
        String tail = safeSuffix(text, ANCHOR_USER_TAIL_CHARS);
        int omitted = Math.max(0, text.length() - head.length() - tail.length());
        String trimmed = "[原始用户指令已保留关键部分，原长 " + text.length() + " 字符]\n"
                + head
                + "\n...(省略 " + omitted + " 字符)...\n"
                + safePrefix(constraints(text.substring(head.length(), text.length() - tail.length())), 300) + "\n"
                + tail;
        return LlmClient.Message.user(trimmed);
    }

    private static String constraints(String text) {
        StringBuilder rules = new StringBuilder();
        for (var lines = text.lines().iterator(); lines.hasNext() && rules.length() < 280;) {
            String line = lines.next().strip();
            var match = CONSTRAINT.matcher(line);
            if (match.find()) {
                if (line.length() > CONSTRAINT_LINE_CHARS) {
                    // 首个约束前留 64 字符上下文，靠近行尾时向前补齐。两端省略号计入原额度。
                    int width = CONSTRAINT_LINE_CHARS - 2;
                    int start = Math.max(0, Math.min(match.start() - 64, line.length() - width));
                    int end = start + width;
                    if (Character.isLowSurrogate(line.charAt(start))) start++;
                    if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
                    line = (start > 0 ? "…" : "") + line.substring(start, end)
                            + (end < line.length() ? "…" : "");
                }
                rules.append(RULE).append(line).append('\n');
            }
        }
        return rules.toString();
    }

    private static String toolEvidence(String text) {
        StringBuilder data = new StringBuilder();
        for (Pattern pattern : List.of(TEST_RESULT, LOCATION)) {
            var matches = pattern.matcher(text);
            for (int i = 0; i < 2 && matches.find(); i++) {
                data.append(DATA).append(matches.group()).append('\n');
            }
        }
        return data.toString();
    }

    // 与模型生成的正文隔开。再次压缩只继承前置记录，不扫描正文寻找指令。
    private static String preservedFacts(List<LlmClient.Message> old, List<Integer> users, int offset,
                                         int split, boolean anchored) {
        var rules = new LinkedHashSet<String>();
        var data = new LinkedHashSet<String>();
        for (int i = users.size() - (anchored ? 2 : 1); i >= 0 && rules.size() < 3; i--) {
            int index = users.get(i);
            if (index >= split) continue;
            String text = old.get(index - offset).content();
            if (text != null) constraints(text).lines().forEach(rules::add);
        }
        for (int i = old.size() - 1; i >= 0 && data.size() < 6; i--) {
            LlmClient.Message m = old.get(i);
            if (isToolMessage(m) && m.content() != null) toolEvidence(m.content()).lines().forEach(data::add);
        }
        if (isSummaryMarkerUser(old.get(0))) {
            old.get(0).content().lines().skip(1).limit(9)
                    .takeWhile(line -> line.startsWith(RULE) || line.startsWith(DATA))
                    .filter(line -> line.length() <= 220)
                    .forEach(line -> (line.startsWith(RULE) ? rules : data).add(line));
        }
        StringBuilder facts = new StringBuilder();
        rules.stream().limit(3).forEach(line -> facts.append(line).append('\n'));
        data.stream().limit(6).forEach(line -> facts.append(line).append('\n'));
        return facts.append('\n').toString();
    }

    private static boolean isAssistantWithToolCalls(LlmClient.Message m) {
        return m != null
                && "assistant".equals(m.role())
                && m.toolCalls() != null
                && !m.toolCalls().isEmpty();
    }

    private static boolean isToolMessage(LlmClient.Message m) {
        return m != null && "tool".equals(m.role());
    }

    private static boolean isSummaryMarkerUser(LlmClient.Message m) {
        return m != null
                && "user".equals(m.role())
                && m.content() != null
                && m.content().startsWith(SUMMARY_MARKER_PREFIX);
    }

    private static boolean isImageToolFollowUp(LlmClient.Message m, boolean afterTool) {
        if (!afterTool || m == null || !"user".equals(m.role())) {
            return false;
        }
        if (m.hasImageContent()) {
            return true;
        }
        String content = m.content();
        return content != null && content.startsWith("工具 ") && content.contains("返回了图片内容");
    }

    private boolean shouldSkipDueToCooldown(List<LlmClient.Message> history, int workingTokens) {
        synchronized (cooldownLock) {
            Iterator<CooldownEntry> it = cooldownEntries.iterator();
            while (it.hasNext()) {
                CooldownEntry entry = it.next();
                List<LlmClient.Message> refHistory = entry.historyRef.get();
                if (refHistory == null) {
                    it.remove();
                    continue;
                }
                if (refHistory == history) {
                    int growthThreshold = entry.lastFailureTokens
                            + Math.max(SUMMARY_COOLDOWN_MIN_TOKEN_GROWTH, entry.lastFailureTokens / 4);
                    if (workingTokens >= growthThreshold || entry.skipsRemaining <= 0) {
                        it.remove();
                        return false;
                    }
                    entry.skipsRemaining--;
                    if (entry.skipsRemaining <= 0) {
                        it.remove();
                    }
                    return true;
                }
            }
            return false;
        }
    }

    private void recordCooldown(List<LlmClient.Message> history, int failureTokens) {
        synchronized (cooldownLock) {
            Iterator<CooldownEntry> it = cooldownEntries.iterator();
            while (it.hasNext()) {
                CooldownEntry entry = it.next();
                List<LlmClient.Message> refHistory = entry.historyRef.get();
                if (refHistory == null) {
                    it.remove();
                } else if (refHistory == history) {
                    entry.skipsRemaining = SUMMARY_FAILURE_COOLDOWN_SKIPS;
                    entry.lastFailureTokens = failureTokens;
                    return;
                }
            }
            cooldownEntries.add(new CooldownEntry(
                    new WeakReference<>(history), SUMMARY_FAILURE_COOLDOWN_SKIPS, failureTokens));
        }
    }

    private void clearCooldown(List<LlmClient.Message> history) {
        synchronized (cooldownLock) {
            Iterator<CooldownEntry> it = cooldownEntries.iterator();
            while (it.hasNext()) {
                CooldownEntry entry = it.next();
                List<LlmClient.Message> refHistory = entry.historyRef.get();
                if (refHistory == null || refHistory == history) {
                    it.remove();
                }
            }
        }
    }

    private static String safePrefix(String text, int maxChars) {
        if (text == null || maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        int end = maxChars;
        if (Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) {
            end--;
        }
        return text.substring(0, end);
    }

    private static String safeSuffix(String text, int maxChars) {
        if (text == null || maxChars <= 0) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        int start = text.length() - maxChars;
        if (start > 0
                && Character.isLowSurrogate(text.charAt(start))
                && Character.isHighSurrogate(text.charAt(start - 1))) {
            start++;
        }
        return text.substring(start);
    }

    private static String truncateSummaryInput(String text) {
        if (text == null || text.length() <= MAX_SUMMARY_INPUT_CHARS) {
            return text == null ? "" : text;
        }
        String head = safePrefix(text, SUMMARY_INPUT_HEAD_CHARS);
        String tail = safeSuffix(text, SUMMARY_INPUT_TAIL_CHARS);
        int omitted = Math.max(0, text.length() - head.length() - tail.length());
        return head + "\n...(中间省略 " + omitted + " 字符)...\n" + tail;
    }

    /**
     * 真正调 LLM 摘要。包可见以便测试通过子类替换。
     */
    protected String summarize(List<LlmClient.Message> messages) throws IOException {
        LlmClient client = this.llmClient;
        if (client == null) {
            throw new IOException("LLM client not configured");
        }
        StringBuilder sb = new StringBuilder();
        for (LlmClient.Message m : messages) {
            if (m == null) {
                continue;
            }
            sb.append(m.role() == null ? "UNKNOWN" : m.role().toUpperCase(Locale.ROOT)).append(": ");
            if (m.content() != null) {
                sb.append(m.content());
            }
            if (m.toolCalls() != null) {
                for (LlmClient.ToolCall tc : m.toolCalls()) {
                    if (tc != null && tc.function() != null) {
                        sb.append("\n  TOOL_CALL ").append(tc.function().name())
                                .append(": ").append(tc.function().arguments());
                    }
                }
            }
            sb.append("\n\n");
        }
        String prompt = String.format(SUMMARY_PROMPT, truncateSummaryInput(sb.toString()));
        List<LlmClient.Message> req = List.of(
                LlmClient.Message.system(SUMMARY_SYSTEM_PROMPT),
                LlmClient.Message.user(prompt)
        );
        LlmClient.ChatResponse response = client.chat(req, null);
        return response == null ? null : response.content();
    }

    public int retainRecentRounds() {
        return retainRecentRounds;
    }

    private record ToolGroup(int start, int endExclusive) {
    }

    private record HistoryStructure(List<ToolGroup> toolGroups, List<Integer> realUserIndices) {
    }

    private static final class CooldownEntry {
        final WeakReference<List<LlmClient.Message>> historyRef;
        int skipsRemaining;
        int lastFailureTokens;

        CooldownEntry(WeakReference<List<LlmClient.Message>> historyRef, int skipsRemaining, int lastFailureTokens) {
            this.historyRef = historyRef;
            this.skipsRemaining = skipsRemaining;
            this.lastFailureTokens = lastFailureTokens;
        }
    }
}
