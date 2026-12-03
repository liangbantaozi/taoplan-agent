package evalfixture;

public final class ByteSnapshotHiddenTest {
    public static void verify() {
        byte[] original = {3, 7};
        byte[] snapshot = ByteSnapshot.copy(original);
        original[0] = 9;
        snapshot[1] = 2;
        require(snapshot[0] == 3 && original[1] == 7, "independent snapshot");
        byte[] empty = {};
        require(ByteSnapshot.copy(empty) != empty, "independent empty snapshot");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
