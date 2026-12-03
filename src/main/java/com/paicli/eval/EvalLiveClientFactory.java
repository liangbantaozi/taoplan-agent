package com.paicli.eval;

import com.paicli.llm.*;
import java.util.Set;

/** Creates one explicitly selected live client without loading config files or provider fallbacks. */
public final class EvalLiveClientFactory {
    public static final String API_KEY_ENV = "TAOPLAN_EVAL_API_KEY";
    public static final String AUTHORIZATION_ENV = "TAOPLAN_EVAL_LIVE_AUTHORIZED";
    public static final String AUTHORIZATION_VALUE = "gate-a2-approved";
    private static final Set<String> PROVIDERS = Set.of(
            "glm", "deepseek", "step", "kimi", "freellmapi", "xfyun", "agnes");

    private EvalLiveClientFactory() {}

    public static LlmClient create(String provider, String model, String baseUrl) {
        if (!AUTHORIZATION_VALUE.equals(System.getenv(AUTHORIZATION_ENV))) {
            throw new IllegalStateException("live provider execution is not authorized");
        }
        return create(provider, model, baseUrl, System.getenv(API_KEY_ENV));
    }

    static LlmClient create(String provider, String model, String baseUrl, String apiKey) {
        String selected = require(provider, "live provider").toLowerCase();
        if (!PROVIDERS.contains(selected)) {
            throw new IllegalArgumentException("unsupported live provider: " + selected);
        }
        String selectedModel = require(model, "live model");
        String selectedKey = require(apiKey, API_KEY_ENV);
        String selectedBaseUrl = blankToNull(baseUrl);
        return switch (selected) {
            case "glm" -> new GLMClient(selectedKey, selectedModel, toChatCompletionsUrl(selectedBaseUrl));
            case "deepseek" -> new DeepSeekClient(selectedKey, selectedModel);
            case "step" -> new StepClient(selectedKey, selectedModel, selectedBaseUrl);
            case "kimi" -> new KimiClient(selectedKey, selectedModel, selectedBaseUrl);
            case "freellmapi" -> new FreeLlmApiClient(selectedKey, selectedModel, selectedBaseUrl);
            case "xfyun" -> new XfyunMaaSClient(selectedKey, selectedModel, selectedBaseUrl, null);
            case "agnes" -> new AgnesClient(selectedKey, selectedModel, selectedBaseUrl);
            default -> throw new IllegalArgumentException("unsupported live provider: " + selected);
        };
    }

    private static String require(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required");
        return value.trim();
    }

    /** GLM takes a full endpoint URL; accept either a base URL or a /chat/completions URL. */
    private static String toChatCompletionsUrl(String baseUrl) {
        if (baseUrl == null) return null;
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return trimmed.endsWith("/chat/completions") ? trimmed : trimmed + "/chat/completions";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
