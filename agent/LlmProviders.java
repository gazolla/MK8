// Shared file — included via //SOURCES in Agent.java (no JBang header).

import com.fasterxml.jackson.databind.JsonNode;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.output.Response;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * LlmProviders — builds an agent's model from its {@code llm} block, with optional fallbacks.
 *
 * <pre>
 * "llm": { "provider": "openrouter", "model": "google/gemini-3.5-flash", "maxTokens": 8192, "temperature": 0.3,
 *          "fallbacks": [ { "model": "meta-llama/llama-3.3-70b-instruct" },
 *                         { "provider": "nvidia", "model": "meta/llama-3.3-70b-instruct" } ] }
 * </pre>
 *
 * Every provider is reached through its OpenAI-compatible chat/completions endpoint, so no
 * provider-specific library is needed. {@code provider} names one of {@link #KNOWN} and fills
 * baseUrl and apiKeyEnv; explicit {@code baseUrl}/{@code apiKeyEnv} still win. A fallback entry
 * inherits from the entry before it whatever it does not set (so a bare {@code {"model": ...}} is
 * another model on the same provider). A fallback whose API key is not set is left out.
 *
 * With more than one entry the model is a {@link Failover}: each call tries the entries in order;
 * an entry that fails is skipped for {@link #COOLDOWN_MS} while another one is available.
 */
final class LlmProviders {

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

    static final long COOLDOWN_MS = 60_000;
    static final String NO_KEY = "no-key";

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

    /**
     * The model for a chain. Fallbacks without their key are dropped (logged); the primary is
     * always kept so a missing key fails at call time, not at boot.
     */
    static ChatLanguageModel build(List<Endpoint> chain, Function<String, String> env,
                                   Function<Endpoint, ChatLanguageModel> factory, java.util.function.Consumer<String> log) {
        List<Endpoint> usable = new ArrayList<>();
        List<ChatLanguageModel> models = new ArrayList<>();
        for (int i = 0; i < chain.size(); i++) {
            Endpoint e = chain.get(i);
            if (i > 0 && !e.apiKeyEnv().isEmpty() && isBlank(env.apply(e.apiKeyEnv()))) {
                log.accept("llm fallback " + e.label() + " skipped: env var '" + e.apiKeyEnv() + "' not set");
                continue;
            }
            usable.add(e);
            models.add(factory.apply(e));
        }
        return models.size() == 1 ? models.get(0) : new Failover(usable, models, System::currentTimeMillis, log);
    }

    /** The real model for one endpoint (OpenAI-compatible); with fallbacks each entry tries once. */
    static ChatLanguageModel openAi(Endpoint e, String apiKey, int maxRetries, int timeoutSeconds) {
        return OpenAiChatModel.builder()
                .apiKey(isBlank(apiKey) ? NO_KEY : apiKey)
                .baseUrl(e.baseUrl())
                .modelName(e.model())
                .temperature(e.temperature())
                .maxTokens(e.maxTokens())
                .maxRetries(maxRetries)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .build();
    }

    static boolean isBlank(String s) { return s == null || s.isBlank(); }

    /** Tries the entries in order; a failed one cools down so the next calls go straight to the others. */
    static final class Failover implements ChatLanguageModel {
        final List<Endpoint> endpoints;
        final List<ChatLanguageModel> models;
        final long[] coolUntil;
        final LongSupplier clock;
        final java.util.function.Consumer<String> log;
        volatile String lastUsed;

        Failover(List<Endpoint> endpoints, List<ChatLanguageModel> models, LongSupplier clock,
                 java.util.function.Consumer<String> log) {
            this.endpoints = endpoints;
            this.models = models;
            this.coolUntil = new long[models.size()];
            this.clock = clock;
            this.log = log;
        }

        @Override public Response<AiMessage> generate(List<ChatMessage> messages) {
            return call(m -> m.generate(messages));
        }

        @Override public Response<AiMessage> generate(List<ChatMessage> messages, List<ToolSpecification> tools) {
            return call(m -> m.generate(messages, tools));
        }

        @Override public Response<AiMessage> generate(List<ChatMessage> messages, ToolSpecification tool) {
            return call(m -> m.generate(messages, tool));
        }

        private Response<AiMessage> call(Function<ChatLanguageModel, Response<AiMessage>> request) {
            long now = clock.getAsLong();
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < models.size(); i++) if (coolUntil[i] <= now) order.add(i);
            for (int i = 0; i < models.size(); i++) if (coolUntil[i] > now) order.add(i);   // all cooling: still try
            RuntimeException last = null;
            for (int i : order) {
                try {
                    Response<AiMessage> r = request.apply(models.get(i));
                    coolUntil[i] = 0;
                    lastUsed = endpoints.get(i).label();
                    return r;
                } catch (RuntimeException e) {
                    last = e;
                    coolUntil[i] = clock.getAsLong() + COOLDOWN_MS;
                    log.accept("llm " + endpoints.get(i).label() + " failed (" + cut(e.getMessage()) + ")"
                            + (i == order.get(order.size() - 1) ? "" : " — trying the next provider"));
                }
            }
            throw new RuntimeException("all " + models.size() + " llm providers failed; last: " + (last != null ? last.getMessage() : "?"), last);
        }

        private static String cut(String s) { return s == null ? "?" : s.length() > 200 ? s.substring(0, 200) + "…" : s; }
    }
}
