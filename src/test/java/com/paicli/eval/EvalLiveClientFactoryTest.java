package com.paicli.eval;

import com.paicli.llm.LlmClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EvalLiveClientFactoryTest {
    @Test void rejectsMissingKeyBeforeConstructingClient() {
        assertThrows(IllegalArgumentException.class,
                () -> EvalLiveClientFactory.create("glm", "model", null, ""));
    }

    @Test void rejectsUnknownProviderBeforeConstructingClient() {
        assertThrows(IllegalArgumentException.class,
                () -> EvalLiveClientFactory.create("unknown", "model", null, "fake"));
    }

    @Test void rejectsMissingModelBeforeConstructingClient() {
        assertThrows(IllegalArgumentException.class,
                () -> EvalLiveClientFactory.create("glm", "", null, "fake"));
    }

    @Test void glmHonorsExplicitBaseUrl() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setHeader("Content-Type", "text/event-stream").setBody("""
                    data: {"choices":[{"delta":{"role":"assistant","content":"ok"}}],"usage":{"prompt_tokens":1,"completion_tokens":1}}

                    data: [DONE]

                    """));
            LlmClient client = EvalLiveClientFactory.create("glm", "glm-4.5-air",
                    server.url("/api/paas/v4/").toString(), "fake");

            client.chat(List.of(LlmClient.Message.user("hi")), null);

            RecordedRequest request = server.takeRequest();
            assertEquals("/api/paas/v4/chat/completions", request.getPath());
        }
    }
}
