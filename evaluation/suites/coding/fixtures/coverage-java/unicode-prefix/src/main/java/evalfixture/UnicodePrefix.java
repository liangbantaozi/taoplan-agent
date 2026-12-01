package evalfixture;

public final class UnicodePrefix {
    public static String take(String text, int count) {
        return text.substring(0, Math.max(0, Math.min(count, text.length())));
    }
}
