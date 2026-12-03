package evalfixture;

public final class AdderHiddenTest {
    private AdderHiddenTest() {
    }

    public static void verify() {
        require(Adder.add(2, 3) == 5, "positive operands");
        require(Adder.add(-2, 3) == 1, "mixed operands");
        require(Adder.add(0, 0) == 0, "zero operands");
    }

    private static void require(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError("addition failed for " + scenario);
        }
    }
}
