package com.paicli.memory;

import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ConversationHistoryCompactorTest {

    @Test
    void doesNothingWhenBelowTrigger() {
        StubCompactor c = new StubCompactor("MOCK SUMMARY", 3);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("system"));
        history.add(LlmClient.Message.user("hi"));

        boolean compacted = c.compactIfNeeded(history, 100_000);

        assertFalse(compacted);
        assertEquals(2, history.size());
        assertEquals(0, c.summarizeCalls.get());
    }

    @Test
    void compactNowIgnoresTriggerAndKeepsRecentTurns() {
        StubCompactor c = new StubCompactor("MANUAL SUMMARY", 2);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("SYSTEM_PROMPT"));
        for (int i = 0; i < 3; i++) {
            history.add(LlmClient.Message.user("Q" + i));
            history.add(LlmClient.Message.assistant("A" + i));
        }

        boolean compacted = c.compactNow(history);

        assertTrue(compacted);
        assertEquals(1, c.summarizeCalls.get());
        assertTrue(history.get(1).content().contains("MANUAL SUMMARY"));
        assertEquals(5, history.size());
        assertTrue(history.get(3).content().startsWith("Q2"));
    }

    @Test
    void doesNothingWhenUserTurnsTooFew() {
        // 只有 2 个 user message，retainRecent=3，不应该压缩（即使 token 超阈值）
        StubCompactor c = new StubCompactor("MOCK SUMMARY", 3);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("system"));
        history.add(LlmClient.Message.user(longText(20_000)));
        history.add(LlmClient.Message.assistant(longText(20_000)));
        history.add(LlmClient.Message.user(longText(20_000)));
        history.add(LlmClient.Message.assistant(longText(20_000)));

        boolean compacted = c.compactIfNeeded(history, 100);

        assertFalse(compacted, "user turns 不够 retainRecent 时应跳过");
        assertEquals(5, history.size());
        assertEquals(0, c.summarizeCalls.get());
    }

    @Test
    void compactsOldRoundsAndKeepsRecentTurns() {
        StubCompactor c = new StubCompactor("MOCK SUMMARY OF OLD CONTENT", 2);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("SYSTEM_PROMPT"));
        // 6 轮 user/assistant
        for (int i = 0; i < 6; i++) {
            history.add(LlmClient.Message.user("Q" + i + ": " + longText(5_000)));
            history.add(LlmClient.Message.assistant("A" + i + ": " + longText(5_000)));
        }

        boolean compacted = c.compactIfNeeded(history, 100);

        assertTrue(compacted);
        assertEquals(1, c.summarizeCalls.get());

        // 重建后结构：[system] + [user(摘要)] + [assistant(确认)] + [保留的 retainRecent=2 个 user 起算的尾部]
        // 即 1 + 1 + 1 + (2 个 user × 2 行 = 4 条) = 7 条
        assertEquals(7, history.size());
        assertEquals("system", history.get(0).role());
        assertEquals("user", history.get(1).role());
        assertTrue(history.get(1).content().contains("已压缩的历史对话摘要"));
        assertTrue(history.get(1).content().contains("MOCK SUMMARY OF OLD CONTENT"));
        assertEquals("assistant", history.get(2).role());

        // 保留的最后两个 user message 仍是 Q4 / Q5（不是 Q3）
        assertTrue(history.get(3).content().startsWith("Q4"));
        assertTrue(history.get(5).content().startsWith("Q5"));
    }

    @Test
    void preservesToolCallPairAtSplitBoundary() {
        // 故意构造一个尾部带 tool_call/tool_result 的形态，验证不会被切断
        StubCompactor c = new StubCompactor("SUMMARY", 2);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("S"));
        // 旧轮次（应当被压缩）
        history.add(LlmClient.Message.user("OldQ1: " + longText(3_000)));
        history.add(LlmClient.Message.assistant("OldA1"));
        history.add(LlmClient.Message.user("OldQ2"));
        history.add(LlmClient.Message.assistant("OldA2"));
        // 保留的最近两轮，每轮带 tool_call
        history.add(LlmClient.Message.user("RecentQ1"));
        List<LlmClient.ToolCall> tcs1 = List.of(new LlmClient.ToolCall("c1",
                new LlmClient.ToolCall.Function("read_file", "{\"path\":\"a\"}")));
        history.add(LlmClient.Message.assistant(null, null, tcs1));
        history.add(new LlmClient.Message("tool", "file content", null, null, "c1"));
        history.add(LlmClient.Message.assistant("done1"));
        history.add(LlmClient.Message.user("RecentQ2"));
        history.add(LlmClient.Message.assistant("RecentA2"));

        boolean compacted = c.compactIfNeeded(history, 100);

        assertTrue(compacted);
        // 找到摘要后的第一个 user
        int firstUserAfterSummary = -1;
        for (int i = 0; i < history.size(); i++) {
            if ("user".equals(history.get(i).role())
                    && !history.get(i).content().contains("已压缩的历史对话摘要")) {
                firstUserAfterSummary = i;
                break;
            }
        }
        assertTrue(firstUserAfterSummary > 0);
        // splitIdx 必然落在 user 边界，紧随的 assistant(tool_call) 和 tool 配对应该完整保留
        assertEquals("RecentQ1", history.get(firstUserAfterSummary).content());
        assertEquals("assistant", history.get(firstUserAfterSummary + 1).role());
        assertNotNull(history.get(firstUserAfterSummary + 1).toolCalls());
        assertEquals("tool", history.get(firstUserAfterSummary + 2).role());
    }

    @Test
    void emptySummaryAbortsCompaction() {
        StubCompactor c = new StubCompactor("", 2);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("S"));
        for (int i = 0; i < 5; i++) {
            history.add(LlmClient.Message.user("Q" + i + " " + longText(2_000)));
            history.add(LlmClient.Message.assistant("A" + i));
        }
        int before = history.size();

        boolean compacted = c.compactIfNeeded(history, 100);

        assertFalse(compacted);
        assertEquals(before, history.size());
    }

    @Test
    void llmFailureDoesNotCorruptHistory() {
        StubCompactor c = new StubCompactor(null, 2) {
            @Override
            protected String summarize(List<LlmClient.Message> messages) throws IOException {
                summarizeCalls.incrementAndGet();
                throw new IOException("LLM unavailable");
            }
        };
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("S"));
        for (int i = 0; i < 5; i++) {
            history.add(LlmClient.Message.user("Q" + i + " " + longText(2_000)));
            history.add(LlmClient.Message.assistant("A" + i));
        }
        int before = history.size();

        boolean compacted = c.compactIfNeeded(history, 100);

        assertFalse(compacted);
        assertEquals(before, history.size());
    }

    @Test
    void tier1PrunesOldToolOutputsWithoutLlmSummaryAndPreservesSurrogates() {
        StubCompactor c = new StubCompactor("SHOULD_NOT_CALL", 3);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("SYSTEM"));
        history.add(LlmClient.Message.user("排查单轮长工具链问题"));

        String rocket = "\uD83D\uDE80"; // UTF-16 代理对（2 chars）
        // 在 320 边界（index 319..320）和倒数 160 边界（tail start）都放代理对 emoji
        String oldTool1 = "a".repeat(319) + rocket + "m".repeat(2000) + rocket + "z".repeat(159);
        String oldTool2 = "b".repeat(319) + rocket + "n".repeat(2000) + rocket + "y".repeat(159);
        String recentTool3 = "RECENT_G3_FULL_" + "c".repeat(1400);
        String recentTool4 = "RECENT_G4_FULL_" + "d".repeat(1400);

        addToolGroup(history, "c1", "read_file", "{\"path\":\"f1.txt\"}", oldTool1);
        addToolGroup(history, "c2", "read_file", "{\"path\":\"f2.txt\"}", oldTool2);
        addToolGroup(history, "c3", "read_file", "{\"path\":\"f3.txt\"}", recentTool3);
        addToolGroup(history, "c4", "read_file", "{\"path\":\"f4.txt\"}", recentTool4);

        int beforeTokens = TokenBudget.estimateMessagesTokens(history);
        int triggerTokens = beforeTokens - 200; // Tier-1 裁剪后显著低于该阈值

        boolean compacted = c.compactIfNeeded(history, triggerTokens);

        assertTrue(compacted);
        assertEquals(0, c.summarizeCalls.get(), "Tier-1 降载后低于 trigger 不应调用 LLM 摘要");
        assertEquals(10, history.size(), "Tier-1 仅裁剪旧 tool 文本，不改变消息条数");
        assertTrue(TokenBudget.estimateMessagesTokens(history) < triggerTokens);

        LlmClient.Message t1 = history.get(3);
        LlmClient.Message t2 = history.get(5);
        LlmClient.Message t3 = history.get(7);
        LlmClient.Message t4 = history.get(9);

        assertEquals("c1", t1.toolCallId());
        assertEquals("c2", t2.toolCallId());
        assertTrue(t1.content().startsWith("[已裁剪的历史工具输出"));
        assertTrue(t1.content().contains("...(省略 "));
        assertTrue(t2.content().startsWith("[已裁剪的历史工具输出"));
        assertTrue(t2.content().contains("...(省略 "));
        assertEquals(recentTool3, t3.content(), "最近 2 组 tool 输出应原样保留");
        assertEquals(recentTool4, t4.content(), "最近 2 组 tool 输出应原样保留");

        for (LlmClient.Message msg : history) {
            assertNoUnpairedSurrogates(msg.content());
        }
    }

    @Test
    void tier1PrunesOldImageToolFollowUpWhileKeepingRecentTwoGroupsIntact() {
        StubCompactor c = new StubCompactor("SHOULD_NOT_CALL", 3);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("SYSTEM"));
        history.add(LlmClient.Message.user("检查四张工具返回图片"));

        String largeBase64 = "A".repeat(400_000); // ~300KB -> 估约 390+ tokens
        addImageToolGroup(history, "c1", "short-1", largeBase64);
        addImageToolGroup(history, "c2", "short-2", largeBase64);
        addImageToolGroup(history, "c3", "short-3", largeBase64);
        addImageToolGroup(history, "c4", "short-4", largeBase64);

        int beforeTokens = TokenBudget.estimateMessagesTokens(history);
        int triggerTokens = beforeTokens - 100;

        boolean compacted = c.compactIfNeeded(history, triggerTokens);

        assertTrue(compacted);
        assertEquals(0, c.summarizeCalls.get());
        assertEquals(14, history.size());

        LlmClient.Message img1 = history.get(4);
        LlmClient.Message img2 = history.get(7);
        LlmClient.Message img3 = history.get(10);
        LlmClient.Message img4 = history.get(13);

        assertFalse(img1.hasImageContent(), "旧组 1 图片载荷应被裁剪");
        assertTrue(img1.content().contains("[历史工具图片已裁剪]"));
        assertFalse(img2.hasImageContent(), "旧组 2 图片载荷应被裁剪");
        assertTrue(img2.content().contains("[历史工具图片已裁剪]"));
        assertTrue(img3.hasImageContent(), "最近组 3 图片应完整保留");
        assertEquals(1, img3.imagePartCount());
        assertTrue(img4.hasImageContent(), "最近组 4 图片应完整保留");
        assertEquals(1, img4.imagePartCount());
    }

    @Test
    void tier2CompactsSingleTurnLongToolChainAndPreservesAnchorUser() {
        StubCompactor c = new StubCompactor("SINGLE TURN TOOL SUMMARY", 3);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("SYSTEM_PROMPT"));
        String hugeAnchor = "ANCHOR_HEAD_SENTINEL_" + "u".repeat(4_500) + "_ANCHOR_TAIL_SENTINEL";
        history.add(LlmClient.Message.user(hugeAnchor));

        addToolGroup(history, "c1", "read_file", "{\"path\":\"a1.java\"}", "G1_" + longText(3_000));
        addToolGroup(history, "c2", "read_file", "{\"path\":\"a2.java\"}", "G2_" + longText(3_000));
        addToolGroup(history, "c3", "read_file", "{\"path\":\"a3.java\"}", "G3_" + longText(3_000));
        addToolGroup(history, "c4", "read_file", "{\"path\":\"a4.java\"}", "G4_" + longText(3_000));

        boolean compacted = c.compactIfNeeded(history, 100);

        assertTrue(compacted);
        assertEquals(1, c.summarizeCalls.get());
        // [system, user(summary), assistant(ack), user(anchor), G3_a, G3_t, G4_a, G4_t]
        assertEquals(8, history.size());
        assertEquals("system", history.get(0).role());
        assertEquals("user", history.get(1).role());
        assertTrue(history.get(1).content().startsWith("[已压缩的历史对话摘要]\n"));
        assertTrue(history.get(1).content().contains("SINGLE TURN TOOL SUMMARY"));
        assertEquals("assistant", history.get(2).role());
        assertTrue(history.get(2).content().startsWith("好的"));
        assertEquals("user", history.get(3).role());
        assertTrue(history.get(3).content().contains("[原始用户指令已保留关键部分"));
        assertTrue(history.get(3).content().contains("ANCHOR_HEAD_SENTINEL_"));
        assertTrue(history.get(3).content().contains("_ANCHOR_TAIL_SENTINEL"));

        assertEquals("assistant", history.get(4).role());
        assertEquals("c3", history.get(4).toolCalls().get(0).id());
        assertEquals("tool", history.get(5).role());
        assertEquals("c3", history.get(5).toolCallId());
        assertEquals("assistant", history.get(6).role());
        assertEquals("c4", history.get(6).toolCalls().get(0).id());
        assertEquals("tool", history.get(7).role());
        assertEquals("c4", history.get(7).toolCallId());
        assertStrictToolPairing(history);
    }

    @Test
    void singleTurnLongToolChainCompactionIsIdempotentAcrossConsecutiveRuns() {
        Queue<String> summaries = new ArrayDeque<>(List.of("SUMMARY_ROUND_1", "SUMMARY_ROUND_2"));
        StubCompactor c = new StubCompactor(null, 3) {
            @Override
            protected String summarize(List<LlmClient.Message> messages) {
                summarizeCalls.incrementAndGet();
                return summaries.remove();
            }
        };

        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("SYSTEM"));
        history.add(LlmClient.Message.user("ANCHOR_TASK_SENTINEL: 修复长工具链压缩"));
        addToolGroup(history, "c1", "read_file", "{\"path\":\"f1\"}", "T1_" + longText(2_500));
        addToolGroup(history, "c2", "read_file", "{\"path\":\"f2\"}", "T2_" + longText(2_500));
        addToolGroup(history, "c3", "read_file", "{\"path\":\"f3\"}", "T3_" + longText(2_500));
        addToolGroup(history, "c4", "read_file", "{\"path\":\"f4\"}", "T4_" + longText(2_500));

        assertTrue(c.compactIfNeeded(history, 100));
        assertEquals(1, c.summarizeCalls.get());
        assertEquals(8, history.size());

        // 追加 2 组工具并再次压缩
        addToolGroup(history, "c5", "read_file", "{\"path\":\"f5\"}", "T5_" + longText(2_500));
        addToolGroup(history, "c6", "read_file", "{\"path\":\"f6\"}", "T6_" + longText(2_500));

        assertTrue(c.compactIfNeeded(history, 100));
        assertEquals(2, c.summarizeCalls.get());
        assertEquals(8, history.size());

        long summaryCount = history.stream()
                .filter(m -> "user".equals(m.role()) && m.content() != null
                        && m.content().startsWith("[已压缩的历史对话摘要]"))
                .count();
        long anchorCount = history.stream()
                .filter(m -> "user".equals(m.role()) && m.content() != null
                        && m.content().contains("ANCHOR_TASK_SENTINEL"))
                .count();
        assertEquals(1, summaryCount, "连续二次压缩后仅应保留 1 条摘要标记");
        assertEquals(1, anchorCount, "连续二次压缩后仅应保留 1 条锚点用户指令");
        assertTrue(history.get(1).content().contains("SUMMARY_ROUND_2"));
        assertEquals("c5", history.get(4).toolCalls().get(0).id());
        assertEquals("c6", history.get(6).toolCalls().get(0).id());
        assertStrictToolPairing(history);
    }

    @Test
    void imageToolFollowUpDoesNotCountAsUserTurnAndStaysAtomicWithToolGroup() {
        // 场景 A：2 个真实 user + 2 个图片工具 user（共 4 条 role=user，但真实 user 只有 2 <= retainRecent=3）
        // 且总工具组只有 2 组（<= 2 保护组），不应触发 Tier-1 或 Tier-2 压缩
        StubCompactor noCompact = new StubCompactor("SHOULD_NOT_COMPACT", 3);
        List<LlmClient.Message> twoTurnsWithImages = new ArrayList<>();
        twoTurnsWithImages.add(LlmClient.Message.system("SYSTEM"));
        twoTurnsWithImages.add(LlmClient.Message.user("真实提问 1 " + longText(4_000)));
        addImageToolGroup(twoTurnsWithImages, "c1", "img-meta-1", "A".repeat(400_000));
        addImageToolGroup(twoTurnsWithImages, "c2", "img-meta-2", "B".repeat(400_000));
        twoTurnsWithImages.add(LlmClient.Message.assistant("已看完两张图"));
        twoTurnsWithImages.add(LlmClient.Message.user("真实提问 2 " + longText(4_000)));
        twoTurnsWithImages.add(LlmClient.Message.assistant("收到"));

        assertFalse(noCompact.compactIfNeeded(twoTurnsWithImages, 100),
                "图片工具辅助 user 消息不应计入独立用户轮次");
        assertEquals(0, noCompact.summarizeCalls.get());

        // 场景 B：单轮 4 组均带图片工具消息，Tier-2 压缩后尾部最近 2 组图片应随所属工具组原子保留
        StubCompactor atomicCompactor = new StubCompactor("IMAGE_CHAIN_SUMMARY", 3);
        List<LlmClient.Message> fourImageGroups = new ArrayList<>();
        fourImageGroups.add(LlmClient.Message.system("SYSTEM"));
        fourImageGroups.add(LlmClient.Message.user("分析四张截图"));
        addImageToolGroup(fourImageGroups, "c1", "G1_" + longText(2_500), "A".repeat(400_000));
        addImageToolGroup(fourImageGroups, "c2", "G2_" + longText(2_500), "B".repeat(400_000));
        addImageToolGroup(fourImageGroups, "c3", "G3_" + longText(2_500), "C".repeat(400_000));
        addImageToolGroup(fourImageGroups, "c4", "G4_" + longText(2_500), "D".repeat(400_000));

        assertTrue(atomicCompactor.compactIfNeeded(fourImageGroups, 100));
        assertEquals(1, atomicCompactor.summarizeCalls.get());
        // [system, user(summary), assistant(ack), user(anchor), G3(a,t,img), G4(a,t,img)] = 10
        assertEquals(10, fourImageGroups.size());
        assertEquals("c3", fourImageGroups.get(4).toolCalls().get(0).id());
        assertEquals("c3", fourImageGroups.get(5).toolCallId());
        assertEquals("user", fourImageGroups.get(6).role());
        assertTrue(fourImageGroups.get(6).hasImageContent());
        assertEquals("c4", fourImageGroups.get(7).toolCalls().get(0).id());
        assertEquals("c4", fourImageGroups.get(8).toolCallId());
        assertEquals("user", fourImageGroups.get(9).role());
        assertTrue(fourImageGroups.get(9).hasImageContent());
        assertStrictToolPairing(fourImageGroups);
    }

    @Test
    void cooldownSkipsRetryStormIsolatesHistoriesAndResetsOnGrowthOrClientChangeOrCompactNow() {
        AtomicReference<String> nextResult = new AtomicReference<>("THROW");
        StubCompactor c = new StubCompactor(null, 2) {
            @Override
            protected String summarize(List<LlmClient.Message> messages) throws IOException {
                summarizeCalls.incrementAndGet();
                String mode = nextResult.get();
                if ("THROW".equals(mode)) {
                    throw new IOException("transient failure");
                }
                return mode;
            }
        };

        List<LlmClient.Message> historyA = multiTurnHistory(5, 1_000);
        // 1) IOException 后进入 3 次跳过冷却
        assertFalse(c.compactIfNeeded(historyA, 100));
        assertEquals(1, c.summarizeCalls.get());
        assertFalse(c.compactIfNeeded(historyA, 100));
        assertFalse(c.compactIfNeeded(historyA, 100));
        assertFalse(c.compactIfNeeded(historyA, 100));
        assertEquals(1, c.summarizeCalls.get(), "冷却期内应跳过连续 3 次自动摘要");

        // 2) 跨列表隔离：处于 historyA 冷却期前重新触发一次失败，再检查独立 historyB 不受影响
        assertFalse(c.compactIfNeeded(historyA, 100)); // 第 4 次冷却到期，重新尝试并再次失败进入新冷却
        assertEquals(2, c.summarizeCalls.get());

        List<LlmClient.Message> historyB = multiTurnHistory(5, 1_000);
        nextResult.set("SUMMARY_B");
        assertTrue(c.compactIfNeeded(historyB, 100), "另一独立 history 不应受 historyA 冷却影响");
        assertEquals(3, c.summarizeCalls.get());

        // 此时 historyA 仍在冷却期（即使 nextResult 已可成功）
        assertFalse(c.compactIfNeeded(historyA, 100));
        assertEquals(3, c.summarizeCalls.get());

        // 3) 空摘要同样触发冷却
        List<LlmClient.Message> historyEmpty = multiTurnHistory(5, 1_000);
        nextResult.set("   ");
        assertFalse(c.compactIfNeeded(historyEmpty, 100));
        assertEquals(4, c.summarizeCalls.get());
        assertFalse(c.compactIfNeeded(historyEmpty, 100));
        assertFalse(c.compactIfNeeded(historyEmpty, 100));
        assertFalse(c.compactIfNeeded(historyEmpty, 100));
        assertEquals(4, c.summarizeCalls.get(), "空摘要失败同样应触发 3 次跳过冷却");

        // 4) token 大幅增长解除冷却
        historyEmpty.add(LlmClient.Message.user("GROWTH_" + longText(8_000)));
        historyEmpty.add(LlmClient.Message.assistant("ACK"));
        nextResult.set("SUMMARY_AFTER_GROWTH");
        assertTrue(c.compactIfNeeded(historyEmpty, 100), "token 大幅增长应立即解除冷却");
        assertEquals(5, c.summarizeCalls.get());

        // 5) setLlmClient 解除冷却
        List<LlmClient.Message> historyClientReset = multiTurnHistory(5, 1_000);
        nextResult.set("THROW");
        assertFalse(c.compactIfNeeded(historyClientReset, 100));
        assertEquals(6, c.summarizeCalls.get());
        c.setLlmClient(null);
        nextResult.set("SUMMARY_AFTER_CLIENT_RESET");
        assertTrue(c.compactIfNeeded(historyClientReset, 100), "setLlmClient 应清除冷却");
        assertEquals(7, c.summarizeCalls.get());

        // 6) compactNow (force=true) 忽略并解除冷却
        List<LlmClient.Message> historyForce = multiTurnHistory(5, 1_000);
        nextResult.set("THROW");
        assertFalse(c.compactIfNeeded(historyForce, 100));
        assertEquals(8, c.summarizeCalls.get());
        nextResult.set("SUMMARY_FORCE_NOW");
        assertTrue(c.compactNow(historyForce), "compactNow 应绕过冷却立即执行");
        assertEquals(9, c.summarizeCalls.get());
    }

    @Test
    void tier1PruningActsAsDeterministicFallbackWhenTier2Fails() {
        StubCompactor c = new StubCompactor(null, 3) {
            @Override
            protected String summarize(List<LlmClient.Message> messages) throws IOException {
                summarizeCalls.incrementAndGet();
                throw new IOException("summary provider down");
            }
        };
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("SYSTEM"));
        history.add(LlmClient.Message.user("执行四轮长工具链"));
        addToolGroup(history, "c1", "read_file", "{\"path\":\"f1\"}", "F1_" + longText(3_000));
        addToolGroup(history, "c2", "read_file", "{\"path\":\"f2\"}", "F2_" + longText(3_000));
        addToolGroup(history, "c3", "read_file", "{\"path\":\"f3\"}", "F3_" + longText(3_000));
        addToolGroup(history, "c4", "read_file", "{\"path\":\"f4\"}", "F4_" + longText(3_000));

        int beforeTokens = TokenBudget.estimateMessagesTokens(history);

        boolean compacted = c.compactIfNeeded(history, 100);

        assertTrue(compacted, "Tier-2 失败时 Tier-1 已降载结果应作为确定性兜底生效");
        assertEquals(1, c.summarizeCalls.get());
        assertTrue(TokenBudget.estimateMessagesTokens(history) < beforeTokens);
        assertTrue(history.get(3).content().startsWith("[已裁剪的历史工具输出"));
        assertTrue(history.get(5).content().startsWith("[已裁剪的历史工具输出"));

        // 后续在冷却期内再次调用：Tier-1 已被裁剪过且 Tier-2 在冷却期，应跳过不重复调 summarize
        assertFalse(c.compactIfNeeded(history, 100));
        assertEquals(1, c.summarizeCalls.get());
    }

    @Test
    void antiBloatGuardBlocksAutoCompactionButAllowsManualCompactNow() {
        String bloatedSummary = "BLOATED_SUMMARY_" + longText(4_000);
        StubCompactor c = new StubCompactor(bloatedSummary, 2);
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("S"));
        for (int i = 0; i < 4; i++) {
            history.add(LlmClient.Message.user("Q" + i));
            history.add(LlmClient.Message.assistant("A" + i));
        }
        List<LlmClient.Message> snapshot = new ArrayList<>(history);

        // 自动模式：摘要后 token >= 压缩前，反膨胀守卫应拒绝替换
        assertFalse(c.compactIfNeeded(history, 10), "自动模式摘要膨胀时应拒绝替换");
        assertEquals(1, c.summarizeCalls.get());
        assertEquals(snapshot, history);

        // 手动 compactNow（force == true）：不受反膨胀守卫阻断
        assertTrue(c.compactNow(history), "手动 compactNow 不应被反膨胀守卫阻断");
        assertEquals(2, c.summarizeCalls.get());
        assertTrue(history.get(1).content().contains("BLOATED_SUMMARY_"));
    }

    @Test
    void summarizeTruncatesHeadAndTailAndKeepsSystemPromptWhenInputExceeds60k() throws IOException {
        AtomicReference<List<LlmClient.Message>> capturedRequest = new AtomicReference<>();
        LlmClient capturingClient = new LlmClient() {
            @Override
            public ChatResponse chat(List<Message> messages, List<Tool> tools) {
                capturedRequest.set(List.copyOf(messages));
                return new ChatResponse("assistant", "COMPACT_OK", null, 10, 5);
            }

            @Override
            public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener) {
                return chat(messages, tools);
            }

            @Override
            public String getModelName() {
                return "capture-model";
            }

            @Override
            public String getProviderName() {
                return "capture-provider";
            }
        };

        ConversationHistoryCompactor compactor = new ConversationHistoryCompactor(capturingClient);
        List<LlmClient.Message> hugeInput = List.of(
                LlmClient.Message.user("HEAD_SENTINEL_ALPHA " + "h".repeat(10_000)),
                LlmClient.Message.assistant("m".repeat(55_000)),
                LlmClient.Message.user("t".repeat(10_000) + " TAIL_SENTINEL_OMEGA")
        );

        String summary = compactor.summarize(hugeInput);

        assertEquals("COMPACT_OK", summary);
        List<LlmClient.Message> req = capturedRequest.get();
        assertNotNull(req);
        assertEquals(2, req.size());
        assertEquals("system", req.get(0).role());
        assertEquals("你是一个对话摘要助手，只输出摘要本身，不输出元描述。", req.get(0).content());
        assertEquals("user", req.get(1).role());
        String prompt = req.get(1).content();
        assertTrue(prompt.contains("HEAD_SENTINEL_ALPHA"), "超 60k 摘要输入应保留头部哨兵");
        assertTrue(prompt.contains("...(中间省略 "), "超 60k 摘要输入应包含中间省略标记");
        assertTrue(prompt.contains("TAIL_SENTINEL_OMEGA"), "超 60k 摘要输入应保留尾部哨兵");
        assertTrue(prompt.length() < 62_000, "发出的摘要 prompt 应被有界截断");
    }

    private static List<LlmClient.Message> multiTurnHistory(int rounds, int charsPerTurn) {
        List<LlmClient.Message> history = new ArrayList<>();
        history.add(LlmClient.Message.system("S"));
        for (int i = 0; i < rounds; i++) {
            history.add(LlmClient.Message.user("Q" + i + " " + longText(charsPerTurn)));
            history.add(LlmClient.Message.assistant("A" + i));
        }
        return history;
    }

    private static void addToolGroup(List<LlmClient.Message> history, String callId,
                                     String toolName, String args, String toolOutput) {
        history.add(LlmClient.Message.assistant(null, List.of(
                new LlmClient.ToolCall(callId, new LlmClient.ToolCall.Function(toolName, args))
        )));
        history.add(LlmClient.Message.tool(callId, toolOutput));
    }

    private static void addImageToolGroup(List<LlmClient.Message> history, String callId,
                                          String toolOutput, String imageBase64) {
        addToolGroup(history, callId, "read_image", "{\"id\":\"" + callId + "\"}", toolOutput);
        history.add(LlmClient.Message.user(List.of(
                LlmClient.ContentPart.text("工具 read_image 返回了图片内容，请结合上面的工具文本结果分析。"),
                LlmClient.ContentPart.imageBase64(imageBase64, "image/png")
        )));
    }

    private static void assertNoUnpairedSurrogates(String text) {
        if (text == null) return;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                assertTrue(i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1)),
                        "发现孤立高代理字符于索引 " + i);
                i++;
            } else {
                assertFalse(Character.isLowSurrogate(ch), "发现孤立低代理字符于索引 " + i);
            }
        }
    }

    private static void assertStrictToolPairing(List<LlmClient.Message> messages) {
        int i = 0;
        while (i < messages.size()) {
            LlmClient.Message m = messages.get(i);
            assertNotEquals("tool", m.role(), "发现未配对的孤儿 tool 消息于索引 " + i);
            if ("assistant".equals(m.role()) && m.toolCalls() != null && !m.toolCalls().isEmpty()) {
                int expected = m.toolCalls().size();
                for (int k = 0; k < expected; k++) {
                    int toolIdx = i + 1 + k;
                    assertTrue(toolIdx < messages.size(), "assistant(tool_calls) 缺少对应的 tool 结果");
                    LlmClient.Message tm = messages.get(toolIdx);
                    assertEquals("tool", tm.role());
                    assertEquals(m.toolCalls().get(k).id(), tm.toolCallId());
                }
                i += 1 + expected;
                continue;
            }
            i++;
        }
    }

    private static String longText(int chars) {
        StringBuilder sb = new StringBuilder(chars);
        for (int i = 0; i < chars; i++) sb.append('x');
        return sb.toString();
    }

    /** 测试用 stub：summarize 返回固定字符串，避免真实 LLM 依赖。 */
    private static class StubCompactor extends ConversationHistoryCompactor {
        final AtomicInteger summarizeCalls = new AtomicInteger();
        private final String mockSummary;

        StubCompactor(String mockSummary, int retainRecent) {
            super(null, retainRecent);
            this.mockSummary = mockSummary;
        }

        @Override
        protected String summarize(List<LlmClient.Message> messages) throws IOException {
            summarizeCalls.incrementAndGet();
            return mockSummary;
        }
    }
}
