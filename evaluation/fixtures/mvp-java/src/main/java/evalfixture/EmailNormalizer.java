package evalfixture;

public final class EmailNormalizer {
    private EmailNormalizer() {}

    public static String normalize(String input) {
        return input.trim().toLowerCase();
    }
}
