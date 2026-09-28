package com.paicli.eval;

import com.paicli.llm.LlmClient;
import com.paicli.trace.RunTraceCollector;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrialIsolationTest {
    @Test
    void separateCollectorsAndMockClientsDoNotLeakAcrossTrials() throws Exception {
        TrialHarness first = new TrialHarness();
        first.run("marker-A");
        TrialHarness second = new TrialHarness();
        second.run("marker-B");

        assertNotEquals(first.collector.latestSnapshot().runId(), second.collector.latestSnapshot().runId());
        assertEquals(1, first.collector.latestSnapshot().llmCallCount());
        assertEquals(1, second.collector.latestSnapshot().llmCallCount());
        assertTrue(first.client.joinedRequests().contains("marker-A"));
        assertFalse(second.client.joinedRequests().contains("marker-A"));
    }

    @Test
    void negativeControlDetectsLeakWhenStateIsDeliberatelyShared() throws Exception {
        List<LlmClient.Message> sharedHistory = new ArrayList<>();
        CapturingMockLlm first = new CapturingMockLlm();
        sharedHistory.add(LlmClient.Message.user("leak-marker-42"));
        first.chat(sharedHistory, List.of());

        CapturingMockLlm second = new CapturingMockLlm();
        sharedHistory.add(LlmClient.Message.user("second trial"));
        second.chat(sharedHistory, List.of());

        assertTrue(second.joinedRequests().contains("leak-marker-42"),
                "负对照应检出故意共享的历史状态");
    }

    private static final class TrialHarness {
        private final RunTraceCollector collector = new RunTraceCollector();
        private final CapturingMockLlm client = new CapturingMockLlm();

        private void run(String marker) throws IOException {
            collector.startRun("eval-mock", marker);
            LlmClient.ChatResponse response = client.chat(List.of(LlmClient.Message.user(marker)), List.of());
            collector.recordLlmCall("eval-mock", response.inputTokens(), response.outputTokens(), 0);
            collector.finishRun(true, null);
        }
    }

    private static final class CapturingMockLlm implements LlmClient {
        private final List<List<Message>> requests = new ArrayList<>();

        @Override
        public ChatResponse chat(List<Message> messages, List<Tool> tools) {
            requests.add(List.copyOf(messages));
            return new ChatResponse("assistant", "mock", null, 7, 1);
        }

        @Override
        public ChatResponse chat(List<Message> messages, List<Tool> tools, StreamListener listener) {
            return chat(messages, tools);
        }

        @Override public String getModelName() { return "deterministic-mock"; }
        @Override public String getProviderName() { return "mock"; }

        private String joinedRequests() {
            return requests.stream().flatMap(List::stream).map(Message::content)
                    .reduce("", (left, right) -> left + "\n" + right);
        }
    }
}
