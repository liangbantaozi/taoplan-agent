package evalfixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class PricePublicTest {
    @Test void addsStandardTax() { assertEquals(1080, PriceCalculator.totalWithTax(1000, "standard")); }
}
