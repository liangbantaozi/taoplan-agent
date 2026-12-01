package evalfixture;

public final class FloorDivisionHiddenTest {
    public static void verify() {
        require(FloorDivision.divide(-5, 2) == -3, "behavior 1");
        require(FloorDivision.divide(5, -2) == -3, "behavior 2");
        require(FloorDivision.divide(-6, -2) == 3, "behavior 3");
        try { FloorDivision.divide(1, 0); } catch (ArithmeticException expected) { return; }
        throw new AssertionError("division by zero");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
