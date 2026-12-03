package evalfixture;

public final class Slugifier {
    private Slugifier() {}

    public static String slugify(String input) {
        return input.toLowerCase();
    }
}
