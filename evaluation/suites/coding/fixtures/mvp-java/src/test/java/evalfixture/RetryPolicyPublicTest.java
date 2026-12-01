package evalfixture;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RetryPolicyPublicTest {
    @Test void startsAtOneHundredMillis() { assertEquals(100, RetryPolicy.delayMillis(0)); }
}
