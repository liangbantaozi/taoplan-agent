package com.paicli.snapshot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotConfigTest {

    @Test
    void defaultExcludesSkipProjectRuntimeAndBuildCaches() {
        SnapshotConfig config = SnapshotConfig.fromEnvironment();

        assertTrue(config.excludes().contains(".home"));
        assertTrue(config.excludes().contains(".m2"));
        assertTrue(config.excludes().contains("tmp"));
    }
}
