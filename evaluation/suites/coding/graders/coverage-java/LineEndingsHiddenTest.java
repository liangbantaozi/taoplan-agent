package evalfixture;

public final class LineEndingsHiddenTest {
    public static void verify() {
        require(LineEndings.normalize("a\r\nb\r\nc").equals("a\nb\nc"), "behavior 1");
        require(LineEndings.normalize("\r\n\r\n\r").equals("\n\n\n"), "behavior 2");
        require(LineEndings.normalize("a\nb\n").equals("a\nb\n"), "behavior 3");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
