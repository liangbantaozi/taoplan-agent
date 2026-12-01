package demo;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

public final class TokenCache {
    private final Map<String, String> cache = new HashMap<>();

    public String getOrCreate(String key, Supplier<String> loader) {
        String existing = cache.get(key);
        if (existing != null) {
            return existing;
        }
        String created = loader.get();
        cache.put(key, created);
        return created;
    }
}
