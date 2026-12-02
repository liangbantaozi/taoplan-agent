package evalfixture;

public final class StableDistinctHiddenTest {
    public static void verify() {
        require(StableDistinct.unique(java.util.List.of("b", "a", "b")).equals(java.util.List.of("b", "a")), "behavior 1");
        require(StableDistinct.unique(java.util.Arrays.asList(null, "b", null)).equals(java.util.Arrays.asList(null, "b")), "behavior 2");
        require(StableDistinct.unique(java.util.List.of()).isEmpty(), "behavior 3");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
