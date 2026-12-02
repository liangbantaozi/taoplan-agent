package evalfixture;

public final class LiteralTemplateHiddenTest {
    public static void verify() {
        require(LiteralTemplate.substitute("{item}/{item}", "v").equals("v/v"), "behavior 1");
        require(LiteralTemplate.substitute("y={item}", "$1\\path").equals("y=$1\\path"), "behavior 2");
        require(LiteralTemplate.substitute("text", "v").equals("text"), "behavior 3");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
