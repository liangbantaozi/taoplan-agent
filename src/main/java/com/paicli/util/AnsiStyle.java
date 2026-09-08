package com.paicli.util;

/**
 * 终端 ANSI 样式辅助。
 */
public final class AnsiStyle {
    private static final String RESET = "\u001B[0m";
    private static final String BOLD = "\u001B[1m";
    private static final String DIM = "\u001B[2m";
    private static final String ITALIC = "\u001B[3m";
    private static final String PRIMARY = "\u001B[38;2;40;215;211m";
    private static final String INFO = "\u001B[38;2;54;174;234m";
    private static final String SUCCESS = "\u001B[38;2;93;189;139m";
    private static final String WARNING = "\u001B[38;2;231;180;75m";
    private static final String ERROR = "\u001B[38;2;231;99;131m";
    private static final String TEXT_MUTED = "\u001B[38;2;144;166;170m";
    private static final String BG_PANEL = "\u001B[48;2;24;38;43m";
    private static final boolean ENABLED = determineEnabled();

    private AnsiStyle() {
    }

    public static String heading(String text) {
        return wrap(BOLD + PRIMARY, text);
    }

    public static String section(String text) {
        return wrap(BOLD + PRIMARY, text);
    }

    public static String answerMarker() {
        return wrap(BOLD + SUCCESS, "▪");
    }

    public static String subtle(String text) {
        return wrap(DIM + TEXT_MUTED, text);
    }

    public static String thinking(String text) {
        return wrap(ITALIC + TEXT_MUTED, text);
    }

    public static String userMessageBlock(String text, int columns) {
        String safe = text == null ? "" : text.strip();
        int width = Math.max(20, columns);
        String[] lines = safe.isEmpty() ? new String[]{""} : safe.split("\\R", -1);
        StringBuilder rendered = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                rendered.append('\n');
            }
            rendered.append(userMessageBlockLine(lines[i], width));
        }
        return rendered.toString();
    }

    private static String userMessageBlockLine(String text, int width) {
        String safe = text == null ? "" : text;
        String prefix = "> ";
        String content = prefix + safe;
        int padding = Math.max(0, width - displayWidth(content));
        String line = content + " ".repeat(padding);
        if (!ENABLED) {
            return line.stripTrailing();
        }
        return BG_PANEL + PRIMARY + prefix + RESET + BG_PANEL + safe + " ".repeat(padding) + RESET;
    }

    public static String codeLabel(String text) {
        return wrap(BOLD + WARNING, text);
    }

    public static String error(String text) {
        return wrap(BOLD + ERROR, text);
    }

    public static String quotePrefix(String text) {
        return wrap(DIM + INFO, text);
    }

    public static String emphasis(String text) {
        return wrap(BOLD, text);
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    private static String wrap(String prefix, String text) {
        if (!ENABLED || text == null || text.isEmpty()) {
            return text;
        }
        return prefix + text + RESET;
    }

    private static int displayWidth(String text) {
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            Character.UnicodeBlock block = Character.UnicodeBlock.of(codePoint);
            width += block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                    || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                    || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
                    || block == Character.UnicodeBlock.HIRAGANA
                    || block == Character.UnicodeBlock.KATAKANA
                    || block == Character.UnicodeBlock.EMOTICONS
                    || block == Character.UnicodeBlock.MISCELLANEOUS_SYMBOLS_AND_PICTOGRAPHS
                    || block == Character.UnicodeBlock.TRANSPORT_AND_MAP_SYMBOLS ? 2 : 1;
            i += Character.charCount(codePoint);
        }
        return width;
    }

    private static boolean determineEnabled() {
        String property = System.getProperty("paicli.render.color");
        if (property != null && !property.isBlank()) {
            return Boolean.parseBoolean(property);
        }

        if (System.getenv("NO_COLOR") != null) {
            return false;
        }

        String term = System.getenv("TERM");
        return term == null || !term.equalsIgnoreCase("dumb");
    }
}
