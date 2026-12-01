package demo;

public final class UserDiscountService {
    public record UserProfile(String id, String tier) {
    }

    public int discountPercent(UserProfile profile) {
        String tier = profile.tier().trim().toUpperCase();
        return switch (tier) {
            case "GOLD" -> 15;
            case "SILVER" -> 8;
            default -> 0;
        };
    }
}
