package evalfixture;

public final class UnsignedByteHiddenTest {
    public static void verify() {
        require(UnsignedByte.toInt((byte) 0xff) == 255, "behavior 1");
        require(UnsignedByte.toInt((byte) 0x80) == 128, "behavior 2");
        require(UnsignedByte.toInt((byte) 0x7f) == 127, "behavior 3");
        require(UnsignedByte.toInt((byte) 0) == 0, "behavior 4");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
