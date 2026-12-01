package evalfixture;

public final class LowerBoundHiddenTest {
    public static void verify() {
        require(LowerBound.find(new int[]{1, 2, 2, 2, 7}, 2) == 1, "behavior 1");
        require(LowerBound.find(new int[]{1, 8}, 3) == 1, "behavior 2");
        require(LowerBound.find(new int[]{1, 8}, 9) == 2, "behavior 3");
        require(LowerBound.find(new int[0], 3) == 0, "behavior 4");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
