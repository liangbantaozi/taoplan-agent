package com.paicli.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TerminalGlyphsTest {

    @Test
    void replacesUnsupportedEmojiWithReadableLegacyLabels() {
        assertEquals(
                "[PLAN] 计划 [THINK] 思考 [ERROR] 失败 [OK] 完成 [DAG] Mermaid",
                TerminalGlyphs.legacySafe("📋 计划 🧠 思考 ❌ 失败 ✅ 完成 📈 Mermaid")
        );
    }
}
