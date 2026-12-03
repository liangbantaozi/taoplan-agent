package evalfixture;

public final class HalfOpenHiddenTest {
    public static void verify() {
        require(!HalfOpen.overlaps(0, 5, 5, 9), "behavior 1");
        require(!HalfOpen.overlaps(0, 9, 5, 5), "behavior 2");
        require(HalfOpen.overlaps(0, 9, 3, 5), "behavior 3");
        require(HalfOpen.overlaps(Long.MIN_VALUE, 0, -1, Long.MAX_VALUE), "behavior 4");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
