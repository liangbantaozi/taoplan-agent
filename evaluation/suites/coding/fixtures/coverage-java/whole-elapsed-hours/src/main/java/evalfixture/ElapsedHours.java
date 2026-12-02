package evalfixture;

public final class ElapsedHours {
    public static long between(java.time.ZonedDateTime start, java.time.ZonedDateTime end) {
        return java.time.Duration.between(start.toLocalDateTime(), end.toLocalDateTime()).toHours();
    }
}
