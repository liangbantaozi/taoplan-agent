package demo;

public final class StringSanitizer {
    private StringSanitizer() {
    }

    public static String normalizeSpaces(String input) {
        if (input == null) {
            return "";
        }
        return collapseWhitespace(input.trim());
    }

    private static String collapseWhitespace(String trimmed) {
        return trimmed.replaceAll("\\s+", " ");
    }
}
