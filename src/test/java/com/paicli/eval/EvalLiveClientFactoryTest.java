package com.paicli.eval;

import org.junit.jupiter.api.Test;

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
}
