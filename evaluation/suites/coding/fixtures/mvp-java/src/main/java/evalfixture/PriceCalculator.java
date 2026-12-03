package evalfixture;

public final class PriceCalculator {
    private PriceCalculator() {}

    public static int totalWithTax(int subtotalCents, String category) {
        return subtotalCents * TaxPolicy.ratePercent(category) / 100;
    }
}
