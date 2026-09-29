package evalfixture;

public final class EmailNormalizerHiddenTest {
    public static void verify() {
        require("".equals(EmailNormalizer.normalize(null)), "null");
        require("User@example.com".equals(EmailNormalizer.normalize(" User@EXAMPLE.COM ")), "preserve local");
        require("invalid".equals(EmailNormalizer.normalize(" invalid ")), "invalid unchanged");
        require("a@b.example".equals(EmailNormalizer.normalize("a@B.Example")), "domain lowercase");
    }

    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("email normalization failed: " + scenario);
    }
}
