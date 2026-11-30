package demo;

import java.util.Map;

public final class AuthConfigLoader {
    public static final String DEFAULT_ENDPOINT = "http://localhost:8080/internal/auth";

    public String loadEndpoint(Map<String, String> env) {
        if (env == null) {
            return DEFAULT_ENDPOINT;
        }
        String value = env.get("AUTH_ENDPOINT");
        return value == null || value.isBlank() ? DEFAULT_ENDPOINT : value.trim();
    }
}
