package com.paicli.util;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 为不支持 Emoji 字形的旧终端提供可读的纯文本标记。
 *
 * <p>Windows Terminal 等现代终端默认保留 Emoji；经典 Windows Console Host
 * 自动使用 ASCII 标签。可用 {@code -Dpaicli.render.emoji=true|false} 显式覆盖。
 */
public final class TerminalGlyphs {
    private static final Map<String, String> LEGACY_REPLACEMENTS = replacements();

    private TerminalGlyphs() {
    }

    public static PrintStream compatibleStream(PrintStream delegate) {
        if (delegate == null || supportsEmoji()) {
            return delegate;
        }
        return new LegacyConsolePrintStream(delegate);
    }

    /**
     * 在布局计算前取得终端最终会显示的文本，避免 Emoji 降级标签改变列宽。
     */
    public static String compatibleText(String text) {
        return supportsEmoji() ? text : legacySafe(text);
    }

    static String legacySafe(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String safe = text;
        for (Map.Entry<String, String> replacement : LEGACY_REPLACEMENTS.entrySet()) {
            safe = safe.replace(replacement.getKey(), replacement.getValue());
        }

        StringBuilder result = new StringBuilder(safe.length());
        for (int index = 0; index < safe.length(); ) {
            int codePoint = safe.codePointAt(index);
            if (codePoint == 0xFE0F) {
                index += Character.charCount(codePoint);
                continue;
            }
            if (codePoint >= 0x1F300 && codePoint <= 0x1FAFF) {
                result.append('*');
            } else {
                result.appendCodePoint(codePoint);
            }
            index += Character.charCount(codePoint);
        }
        return result.toString();
    }

    private static boolean supportsEmoji() {
        String override = System.getProperty("paicli.render.emoji");
        if (override != null && !override.isBlank()) {
            return Boolean.parseBoolean(override);
        }

        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("windows")) {
            return true;
        }
        return hasEnv("WT_SESSION")
                || hasEnv("WEZTERM_EXECUTABLE")
                || hasEnv("TERM_PROGRAM")
                || "ON".equalsIgnoreCase(System.getenv("ConEmuANSI"));
    }

    private static boolean hasEnv(String name) {
        String value = System.getenv(name);
        return value != null && !value.isBlank();
    }

    private static Map<String, String> replacements() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("📋", "[PLAN]");
        values.put("🧠", "[THINK]");
        values.put("❌", "[ERROR]");
        values.put("✅", "[OK]");
        values.put("⚠️", "[WARN]");
        values.put("⏳", "[WAIT]");
        values.put("▶️", "[RUN]");
        values.put("⏭️", "[SKIP]");
        values.put("⏹️", "[STOP]");
        values.put("🔄", "[RETRY]");
        values.put("🧪", "[CHECK]");
        values.put("📈", "[DAG]");
        values.put("🚀", "[RUN]");
        values.put("📦", "[CONTEXT]");
        values.put("📝", "[NOTE]");
        values.put("📖", "[READ]");
        values.put("✏️", "[WRITE]");
        values.put("📂", "[DIR]");
        values.put("📁", "[FILE]");
        values.put("🏗️", "[CREATE]");
        values.put("🔍", "[SEARCH]");
        values.put("🔎", "[SEARCH]");
        values.put("🌐", "[WEB]");
        values.put("📰", "[FETCH]");
        values.put("💾", "[SAVE]");
        values.put("🔧", "[TOOL]");
        values.put("🔌", "[MCP]");
        values.put("🤖", "[AGENT]");
        values.put("👥", "[TEAM]");
        values.put("🔒", "[LOCK]");
        values.put("🔓", "[UNLOCK]");
        values.put("💡", "[TIP]");
        values.put("🛡️", "[POLICY]");
        values.put("📸", "[SNAPSHOT]");
        values.put("📭", "[EMPTY]");
        values.put("🧹", "[CLEAR]");
        values.put("🗑️", "[DELETE]");
        values.put("ℹ️", "[INFO]");
        values.put("👋", "[BYE]");
        values.put("👆", "[OPEN]");
        values.put("↩️", "[BACK]");
        values.put("🕸️", "[GRAPH]");
        values.put("🔴", "[HIGH]");
        values.put("🟡", "[MEDIUM]");
        values.put("🟢", "[SAFE]");
        return values;
    }

    private static final class LegacyConsolePrintStream extends PrintStream {
        private final PrintStream delegate;

        private LegacyConsolePrintStream(PrintStream delegate) {
            super(delegate, true, StandardCharsets.UTF_8);
            this.delegate = delegate;
        }

        @Override
        public void write(byte[] buffer, int offset, int length) {
            if (length <= 0) {
                return;
            }
            byte[] safe = legacySafe(new String(buffer, offset, length, StandardCharsets.UTF_8))
                    .getBytes(StandardCharsets.UTF_8);
            delegate.write(safe, 0, safe.length);
        }

        @Override
        public void write(int value) {
            delegate.write(value);
        }

        @Override
        public void flush() {
            delegate.flush();
        }
    }
}
