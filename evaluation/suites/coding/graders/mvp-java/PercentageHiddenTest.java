package evalfixture;

public final class PercentageHiddenTest {
    public static void verify() {
        require(0L == Percentage.percentOf(0, 17), "zero");
        require(1L == Percentage.percentOf(5, 10), "half up");
        require(33L == Percentage.percentOf(99, 33), "round down");
        require(4_294_967_294L == Percentage.percentOf(Integer.MAX_VALUE, 200), "long intermediate");
    }

    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("percentage failed: " + scenario);
    }
}
