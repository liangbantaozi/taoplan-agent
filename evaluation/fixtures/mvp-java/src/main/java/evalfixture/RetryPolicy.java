package evalfixture;

public final class RetryPolicy {
    private RetryPolicy() {}

    public static int delayMillis(int attempt) {
        return 100 << attempt;
    }
}
