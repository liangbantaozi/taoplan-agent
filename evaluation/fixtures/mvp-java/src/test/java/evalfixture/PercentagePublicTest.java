package evalfixture;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PercentagePublicTest {
    @Test void calculatesExactPercentage() { assertEquals(100L, Percentage.percentOf(1000, 10)); }
}
