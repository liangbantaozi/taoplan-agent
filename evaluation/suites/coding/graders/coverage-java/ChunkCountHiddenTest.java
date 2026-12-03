package evalfixture;

public final class ChunkCountHiddenTest {
    public static void verify() {
        require(ChunkCount.required(Integer.MAX_VALUE, 2) == 1073741824, "behavior 1");
        require(ChunkCount.required(0, 2) == 0, "behavior 2");
        require(ChunkCount.required(7, 3) == 3, "behavior 3");
        require(ChunkCount.required(6, 3) == 2, "behavior 4");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
