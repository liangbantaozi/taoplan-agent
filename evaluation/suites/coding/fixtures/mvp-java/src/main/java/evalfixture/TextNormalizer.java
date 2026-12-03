package evalfixture;

public final class TextNormalizer {
    private TextNormalizer() {}

    public static String normalize(String input) {
        return input.trim();
    }
}
