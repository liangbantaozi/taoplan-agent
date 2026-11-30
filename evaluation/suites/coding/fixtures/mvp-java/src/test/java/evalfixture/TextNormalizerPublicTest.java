package evalfixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TextNormalizerPublicTest {
    @Test void trimsText() { assertEquals("hello", TextNormalizer.normalize(" hello ")); }
}
