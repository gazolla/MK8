// Shared file — included via //SOURCES in Agent.java and in a project's boot launcher (no JBang header).
// Depends only on Jackson and PluginConfig: no model library, so a launcher can use it.

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/**
 * LlmEndpoints — which OpenAI-compatible endpoint and API-key variable an {@code llm} block means.
 * {@code provider} names one of {@link #KNOWN} and fills baseUrl and apiKeyEnv; explicit
 * {@code baseUrl}/{@code apiKeyEnv} still win. A fallback entry inherits from the entry before it
 * whatever it does not set (so a bare {@code {"model": ...}} is another model on the same provider).
 * LlmProviders builds the models from these endpoints.
 */
class LlmEndpoints {

    /** An OpenAI-compatible endpoint: base URL and the environment variable holding its key ("" = no key). */
    record Known(String baseUrl, String apiKeyEnv) {}

    static final Map<String, Known> KNOWN = Map.of(
            "openrouter", new Known("https://openrouter.ai/api/v1",                          "OPENROUTER_API_KEY"),
            "openai",     new Known("https://api.openai.com/v1",                             "OPENAI_API_KEY"),
            "anthropic",  new Known("https://api.anthropic.com/v1",                          "ANTHROPIC_API_KEY"),
            "gemini",     new Known("https://generativelanguage.googleapis.com/v1beta/openai", "GEMINI_API_KEY"),
            "nvidia",     new Known("https://integrate.api.nvidia.com/v1",                   "NVIDIA_API_KEY"),
            "groq",       new Known("https://api.groq.com/openai/v1",                        "GROQ_API_KEY"),
            "mistral",    new Known("https://api.mistral.ai/v1",                             "MISTRAL_API_KEY"),
            "deepseek",   new Known("https://api.deepseek.com/v1",                           "DEEPSEEK_API_KEY"),
            "ollama",     new Known("http://localhost:11434/v1",                             ""));


    /** One resolved entry of the chain. */
    record Endpoint(String provider, String model, String baseUrl, String apiKeyEnv, int maxTokens, double temperature) {
        String label() { return (provider != null ? provider : baseUrl) + "/" + model; }
    }

    /** The chain from an llm block: the primary entry (over the platform defaults), then each fallback. */
    static List<Endpoint> endpoints(JsonNode llm, PluginConfig defaults) {
        var base = new Endpoint(null, defaults.llmModel(), defaults.llmBaseUrl(), defaults.llmApiKeyEnv(),
                defaults.llmMaxTokens(), defaults.llmTemperature());
        List<Endpoint> chain = new ArrayList<>();
        Endpoint primary = resolve(llm, base);
        chain.add(primary);
        Endpoint previous = primary;
        for (JsonNode f : llm.path("fallbacks")) {
            if (!f.isObject()) continue;
            previous = resolve(f, previous);
            chain.add(previous);
        }
        return chain;
    }

    static Endpoint resolve(JsonNode n, Endpoint inherit) {
        String provider = text(n, "provider");
        if (provider != null) provider = provider.toLowerCase(Locale.ROOT);
        Known known = provider != null ? KNOWN.get(provider) : null;
        if (provider != null && known == null)
            throw new IllegalArgumentException("unknown llm provider '" + provider + "' (known: " + new TreeSet<>(KNOWN.keySet())
                    + "; or give baseUrl and apiKeyEnv)");
        String baseUrl = Optional.ofNullable(text(n, "baseUrl")).orElse(known != null ? known.baseUrl() : inherit.baseUrl());
        String keyEnv  = n.has("apiKeyEnv") ? n.path("apiKeyEnv").asText("") : known != null ? known.apiKeyEnv() : inherit.apiKeyEnv();
        return new Endpoint(provider != null ? provider : known == null && text(n, "baseUrl") == null ? inherit.provider() : null,
                Optional.ofNullable(text(n, "model")).orElse(inherit.model()), baseUrl, keyEnv,
                n.path("maxTokens").asInt(inherit.maxTokens()), n.path("temperature").asDouble(inherit.temperature()));
    }

    private static String text(JsonNode n, String field) {
        String v = n.path(field).asText(null);
        return v == null || v.isBlank() ? null : v;
    }

    static boolean isBlank(String s) { return s == null || s.isBlank(); }

    /** The primary key variable of an llm block that is not set in {@code env}, or null (set, or no key needed). */
    static String missingPrimaryKey(JsonNode llm, PluginConfig defaults, java.util.function.Function<String, String> env) {
        String keyEnv = endpoints(llm, defaults).get(0).apiKeyEnv();
        return !keyEnv.isEmpty() && isBlank(env.apply(keyEnv)) ? keyEnv : null;
    }
}
