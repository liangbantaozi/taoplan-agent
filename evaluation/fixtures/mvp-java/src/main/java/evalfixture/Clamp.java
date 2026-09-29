package evalfixture;

public final class Clamp {
    private Clamp() {}

    public static int clamp(int value, int minimum, int maximum) {
        return Math.min(minimum, Math.max(value, maximum));
    }
}
