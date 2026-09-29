package com.paicli.eval;

import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalThreeModeIsolationTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();

    @Test
    void markerWrittenToATrialRequestDoesNotReachBInAnyMode() throws Exception {
        for (EvalMode mode : EvalMode.values()) {
            String marker = "isolation-marker-" + mode.id() + "-" + UUID.randomUUID();
            EvalCase firstCase = readOnlyCase("A " + marker);
            EvalCase secondCase = readOnlyCase("B without prior marker");
            Path first = ROOT.resolve("target/eval-stage-2/isolation-a-" + mode.id() + "-" + UUID.randomUUID());
            Path second = ROOT.resolve("target/eval-stage-2/isolation-b-" + mode.id() + "-" + UUID.randomUUID());
            new EvalTrialRunner().run(firstCase, mode, ROOT, first);
            new EvalTrialRunner().run(secondCase, mode, ROOT, second);
            String firstRequests = Files.readString(first.resolve("results/requests.txt"));
            String secondRequests = Files.readString(second.resolve("results/requests.txt"));
            assertTrue(firstRequests.contains(marker), "A must prove the marker was injected");
            assertFalse(secondRequests.contains(marker), mode + " leaked A into B");
        }
    }

    @Test
    void negativeControlDetectsDeliberatelySharedRequestLedger() {
        EvalUsageLedger shared = new EvalUsageLedger();
        LlmClient.ChatResponse response = new LlmClient.ChatResponse("assistant", "ok", null, 1, 1);
        shared.record("react", List.of(LlmClient.Message.user("negative-leak-marker")), response);
        shared.record("react", List.of(LlmClient.Message.user(shared.requestsText())), response);
        assertTrue(shared.requestsText().lastIndexOf("negative-leak-marker")
                > shared.requestsText().indexOf("negative-leak-marker"));
    }

    private EvalCase readOnlyCase(String prefix) {
        return new EvalCase("isolation", "2.0", "evaluation/fixtures/tiny-java",
                prefix + "。只读定位 Adder.add，不要修改文件，也不要执行 shell 命令。",
                List.of(), List.of("pom.xml", "src"), "read-only-location",
                "no-side-effects", "read-only-locate");
    }
}
