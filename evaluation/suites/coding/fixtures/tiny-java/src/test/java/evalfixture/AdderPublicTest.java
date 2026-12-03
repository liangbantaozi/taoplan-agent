package evalfixture;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdderPublicTest {
    @Test
    void addsPositiveNumbers() {
        assertEquals(5, Adder.add(2, 3));
    }
}
