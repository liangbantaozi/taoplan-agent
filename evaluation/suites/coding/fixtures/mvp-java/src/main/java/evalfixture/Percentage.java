package evalfixture;

public final class Percentage {
    private Percentage() {}

    public static long percentOf(int value, int percent) {
        return value * percent / 100;
    }
}
