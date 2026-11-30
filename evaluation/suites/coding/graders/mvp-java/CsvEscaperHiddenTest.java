package evalfixture;

public final class CsvEscaperHiddenTest {
    public static void verify() {
        require("".equals(CsvEscaper.escape(null)), "null");
        require("plain".equals(CsvEscaper.escape("plain")), "plain");
        require("\"a,b\"".equals(CsvEscaper.escape("a,b")), "comma");
        require("\"a\"\"b\"".equals(CsvEscaper.escape("a\"b")), "quote");
        require("\"a\nb\"".equals(CsvEscaper.escape("a\nb")), "newline");
    }

    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("csv escaping failed: " + scenario);
    }
}
