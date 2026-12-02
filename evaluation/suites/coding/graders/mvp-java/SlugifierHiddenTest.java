package evalfixture;

public final class SlugifierHiddenTest {
    public static void verify() {
        require("hello-world".equals(Slugifier.slugify(" Hello, World! ")), "punctuation");
        require("a-b".equals(Slugifier.slugify("A   B")), "whitespace");
        require("".equals(Slugifier.slugify(null)), "null");
    }
    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("slug failed: " + scenario);
    }
}
