package evalfixture;

public final class UnicodePrefixHiddenTest {
    public static void verify() {
        require(UnicodePrefix.take("😀A中", 1).equals("😀"), "behavior 1");
        require(UnicodePrefix.take("x😀z", 2).equals("x😀"), "behavior 2");
        require(UnicodePrefix.take("x😀", 8).equals("x😀"), "behavior 3");
        require(UnicodePrefix.take("x", -1).isEmpty(), "behavior 4");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
