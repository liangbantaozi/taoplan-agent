package evalfixture;

public final class RetryPolicyHiddenTest {
    public static void verify() {
        require(100 == RetryPolicy.delayMillis(-1), "negative");
        require(100 == RetryPolicy.delayMillis(0), "initial");
        require(200 == RetryPolicy.delayMillis(1), "first retry");
        require(800 == RetryPolicy.delayMillis(3), "growth");
        require(1000 == RetryPolicy.delayMillis(4), "cap");
        require(1000 == RetryPolicy.delayMillis(1000), "large attempt");
    }

    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("retry policy failed: " + scenario);
    }
}
