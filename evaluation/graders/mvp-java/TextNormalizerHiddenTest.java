package evalfixture;

public final class TextNormalizerHiddenTest {
    public static void verify() {
        require("".equals(TextNormalizer.normalize(null)), "null");
        require("".equals(TextNormalizer.normalize("  \t ")), "blank");
        require("a b".equals(TextNormalizer.normalize("  a   b  ")), "internal whitespace");
    }
    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("normalization failed: " + scenario);
    }
}
