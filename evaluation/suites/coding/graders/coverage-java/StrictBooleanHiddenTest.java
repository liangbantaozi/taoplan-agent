package evalfixture;

public final class StrictBooleanHiddenTest {
    public static void verify() {
        require(StrictBoolean.parse(" TrUe "), "behavior 1");
        require(!StrictBoolean.parse("\tFALSE\n"), "behavior 2");
        for (String invalid : new String[]{"yes", "falsey", ""}) {
            try { StrictBoolean.parse(invalid); }
            catch (IllegalArgumentException expected) { continue; }
            throw new AssertionError("accepted an invalid boolean");
        }
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
