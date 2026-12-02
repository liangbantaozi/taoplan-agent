package evalfixture;

public final class LineEndings {
    public static String normalize(String value) {
        return value.replace('\r', '\n');
    }
}
