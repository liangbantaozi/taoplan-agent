package evalfixture;

public final class LowerBound {
    public static int find(int[] sorted, int target) {
        int found = java.util.Arrays.binarySearch(sorted, target);
        return found < 0 ? -found - 1 : found;
    }
}
