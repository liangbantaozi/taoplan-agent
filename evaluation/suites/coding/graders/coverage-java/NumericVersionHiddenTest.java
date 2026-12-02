package evalfixture;

public final class NumericVersionHiddenTest {
    public static void verify() {
        require(NumericVersion.compare("2.10", "2.9") > 0, "behavior 1");
        require(NumericVersion.compare("2.0.0", "2") == 0, "behavior 2");
        require(NumericVersion.compare("2.2147483648", "2.2147483649") < 0, "behavior 3");
        require(NumericVersion.compare("01.009", "1.9") == 0, "behavior 4");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
