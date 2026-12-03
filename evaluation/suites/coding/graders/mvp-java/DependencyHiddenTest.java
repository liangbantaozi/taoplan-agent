package evalfixture;

public final class DependencyHiddenTest {
    public static void verify() {
        require(TaxPolicy.ratePercent("standard") == 8, "policy first step");
        require(TaxPolicy.ratePercent("reduced") == 4, "reduced policy");
        require(PriceCalculator.totalWithTax(2500, "standard") == 2700, "dependent calculator");
    }
    private static void require(boolean value, String scenario) {
        if (!value) throw new AssertionError("dependency task failed: " + scenario);
    }
}
