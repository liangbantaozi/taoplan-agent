package evalfixture;

public final class ChunkCount {
    public static int required(int size, int chunkSize) {
        return (size + chunkSize - 1) / chunkSize;
    }
}
