package evalfixture;

public final class SaturatingSumHiddenTest {
    public static void verify() {
        require(SaturatingSum.add(Integer.MAX_VALUE, 1) == Integer.MAX_VALUE, "behavior 1");
        require(SaturatingSum.add(Integer.MIN_VALUE, -1) == Integer.MIN_VALUE, "behavior 2");
        require(SaturatingSum.add(-9, 10) == 1, "behavior 3");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
