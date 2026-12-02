package evalfixture;

public final class HalfOpen {
    public static boolean overlaps(long aStart, long aEnd, long bStart, long bEnd) {
        return Math.max(aStart, bStart) <= Math.min(aEnd, bEnd);
    }
}
