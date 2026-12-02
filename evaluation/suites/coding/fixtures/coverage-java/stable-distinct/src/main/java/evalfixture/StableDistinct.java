package evalfixture;

public final class StableDistinct {
    public static java.util.List<String> unique(java.util.List<String> values) {
        return new java.util.ArrayList<>(new java.util.TreeSet<>(values));
    }
}
