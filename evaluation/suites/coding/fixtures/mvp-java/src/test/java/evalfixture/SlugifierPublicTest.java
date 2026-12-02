package evalfixture;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SlugifierPublicTest {
    @Test void joinsWords() { assertEquals("hello-world", Slugifier.slugify("Hello World")); }
}
