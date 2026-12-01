package evalfixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ClampPublicTest {
    @Test void keepsInteriorValue() { assertEquals(5, Clamp.clamp(5, 0, 10)); }
}
