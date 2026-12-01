package evalfixture;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EmailNormalizerPublicTest {
    @Test void lowercasesDomain() {
        assertEquals("user@example.com", EmailNormalizer.normalize("user@EXAMPLE.COM"));
    }
}
