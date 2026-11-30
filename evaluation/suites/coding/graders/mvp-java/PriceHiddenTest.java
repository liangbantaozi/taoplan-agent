package evalfixture;

public final class PriceHiddenTest {
    public static void verify() {
        require(PriceCalculator.totalWithTax(1000, "standard") == 1080, "standard");
        require(PriceCalculator.totalWithTax(1000, "reduced") == 1040, "reduced");
        require(PriceCalculator.totalWithTax(0, "standard") == 0, "zero");
    }
    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("price failed: " + scenario);
    }
}
