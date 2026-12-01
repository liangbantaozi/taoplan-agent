package evalfixture;

public final class ElapsedHoursHiddenTest {
    public static void verify() {
        var zone = java.time.ZoneId.of("America/New_York");
        var a = java.time.ZonedDateTime.of(2024, 3, 10, 1, 15, 0, 0, zone);
        var b = java.time.ZonedDateTime.of(2024, 3, 10, 3, 45, 0, 0, zone);
        require(ElapsedHours.between(a, b) == 1, "spring-forward duration");
        require(ElapsedHours.between(b, a) == -1, "negative duration");
        require(ElapsedHours.between(a, a.withZoneSameInstant(java.time.ZoneOffset.UTC)) == 0, "same instant");
    }

    private static void require(boolean condition, String assertion) {
        if (!condition) throw new AssertionError(assertion);
    }
}
