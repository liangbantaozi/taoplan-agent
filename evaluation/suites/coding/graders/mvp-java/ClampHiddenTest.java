package evalfixture;

public final class ClampHiddenTest {
    public static void verify() {
        require(Clamp.clamp(-1, 0, 10) == 0, "lower bound");
        require(Clamp.clamp(11, 0, 10) == 10, "upper bound");
        require(Clamp.clamp(0, 0, 10) == 0, "equal lower bound");
        require(Clamp.clamp(10, 0, 10) == 10, "equal upper bound");
    }
    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("clamp failed: " + scenario);
    }
}
