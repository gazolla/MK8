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
 * provider-specific library is needed. Which endpoint and key an llm block means is
 * {@link LlmEndpoints} (no model library — Boot uses it to warn about missing keys). A fallback
 * whose API key is not set is left out.
 *
 * With more than one entry the model is a {@link Failover}: each call tries the entries in order;
 * an entry that fails is skipped for {@link #COOLDOWN_MS} while another one is available.
 */
final class LlmProviders {

    static final String NO_KEY = "no-key";
    static final long COOLDOWN_MS = 60_000;
    static final long MIN_RETRY_AFTER_MS = 10_000;
    static final long MAX_RETRY_AFTER_MS = 600_000;

    enum ErrorKind { IN_FLIGHT_BUDGET, CREDITS_EXHAUSTED, AUTH_REJECTED, OTHER }

    private static final java.util.regex.Pattern P_IN_FLIGHT = java.util.regex.Pattern.compile(
            "in_flight_budget_exhausted|in-flight credit limit", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern P_CREDITS = java.util.regex.Pattern.compile(
            "\\b402\\b|insufficient.?quota|exceed.*available credits|no available credits|out of credits|billing_hard_limit|credit balance is too low",
            java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern P_AUTH = java.util.regex.Pattern.compile(
            "\\b401\\b|unauthorized|invalid.?api.?key|incorrect api key", java.util.regex.Pattern.CASE_INSENSITIVE);
    private static final java.util.regex.Pattern P_RETRY_AFTER = java.util.regex.Pattern.compile(
            "retry-after[\"']?\\s*[:=]\\s*[\"']?(\\d{1,4})", java.util.regex.Pattern.CASE_INSENSITIVE);

    static ErrorKind classify(Throwable t) {
        String msg = t == null || t.getMessage() == null ? "" : t.getMessage();
        if (P_IN_FLIGHT.matcher(msg).find()) return ErrorKind.IN_FLIGHT_BUDGET;
        if (P_CREDITS.matcher(msg).find()) return ErrorKind.CREDITS_EXHAUSTED;
        if (P_AUTH.matcher(msg).find()) return ErrorKind.AUTH_REJECTED;
        return ErrorKind.OTHER;
    }

    static long retryAfterMs(String msg) {
        if (msg == null) return COOLDOWN_MS;
        var m = P_RETRY_AFTER.matcher(msg);
        if (!m.find()) return COOLDOWN_MS;
        try {
            long sec = Long.parseLong(m.group(1));
            return Math.max(MIN_RETRY_AFTER_MS, Math.min(MAX_RETRY_AFTER_MS, sec * 1_000L));
        } catch (NumberFormatException ignored) {
            return COOLDOWN_MS;
        }
    }

    static String providerKey(LlmEndpoints.Endpoint e) {
        return e.provider() != null && !e.provider().isBlank()
                ? e.provider().toLowerCase(Locale.ROOT)
                : String.valueOf(e.baseUrl());
    }

    static String friendlyError(ErrorKind kind, String provider, long cooldownMs, int total, Throwable last) {
        return switch (kind) {
            case IN_FLIGHT_BUDGET -> "LLM provider " + provider + " reached its in-flight credit limit (HTTP 402; retry after ~"
                    + (cooldownMs / 1_000L) + "s or add credits)";
            case CREDITS_EXHAUSTED -> "LLM provider " + provider + " has no available credits/quota (HTTP 402): add credits or switch provider";
            case AUTH_REJECTED -> "LLM provider " + provider + " rejected the API key (HTTP 401): check your API key";
            case OTHER -> "all " + total + " llm providers failed; last: " + (last != null ? last.getMessage() : "?");
        };
    }

    /**
     * The model for a chain. Fallbacks without their key are dropped (logged); the primary is
     * always kept so a missing key fails at call time, not at boot.
     */
    static ChatLanguageModel build(List<LlmEndpoints.Endpoint> chain, Function<String, String> env,
                                   Function<LlmEndpoints.Endpoint, ChatLanguageModel> factory, java.util.function.Consumer<String> log) {
        List<LlmEndpoints.Endpoint> usable = new ArrayList<>();
        List<ChatLanguageModel> models = new ArrayList<>();
        for (int i = 0; i < chain.size(); i++) {
            LlmEndpoints.Endpoint e = chain.get(i);
            if (i > 0 && !e.apiKeyEnv().isEmpty() && LlmEndpoints.isBlank(env.apply(e.apiKeyEnv()))) {
                log.accept("llm fallback " + e.label() + " skipped: env var '" + e.apiKeyEnv() + "' not set");
                continue;
            }
            usable.add(e);
            models.add(factory.apply(e));
        }
        return models.size() == 1 ? models.get(0) : new Failover(usable, models, System::currentTimeMillis, log);
    }

    /** The real model for one endpoint (OpenAI-compatible); with fallbacks each entry tries once. */
    static ChatLanguageModel openAi(LlmEndpoints.Endpoint e, String apiKey, int maxRetries, int timeoutSeconds) {
        return OpenAiChatModel.builder()
                .apiKey(LlmEndpoints.isBlank(apiKey) ? NO_KEY : apiKey)
                .baseUrl(e.baseUrl())
                .modelName(e.model())
                .temperature(e.temperature())
                .maxTokens(e.maxTokens())
                .maxRetries(maxRetries)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .build();
    }


    /** Tries the entries in order; a failed one cools down so the next calls go straight to the others. */
    static final class Failover implements ChatLanguageModel {
        final List<LlmEndpoints.Endpoint> endpoints;
        final List<ChatLanguageModel> models;
        final java.util.concurrent.atomic.AtomicLongArray coolUntil;
        final LongSupplier clock;
        final java.util.function.Consumer<String> log;
        volatile String lastUsed;

        Failover(List<LlmEndpoints.Endpoint> endpoints, List<ChatLanguageModel> models, LongSupplier clock,
                 java.util.function.Consumer<String> log) {
            this.endpoints = endpoints;
            this.models = models;
            this.coolUntil = new java.util.concurrent.atomic.AtomicLongArray(models.size());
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
            for (int i = 0; i < models.size(); i++) if (coolUntil.get(i) <= now) order.add(i);
            for (int i = 0; i < models.size(); i++) if (coolUntil.get(i) > now) order.add(i);   // all cooling: still try
            RuntimeException last = null;
            ErrorKind lastKind = ErrorKind.OTHER;
            String lastProvider = "?";
            long lastCooldown = COOLDOWN_MS;
            Set<String> skippedProviders = new HashSet<>();
            for (int idx = 0; idx < order.size(); idx++) {
                int i = order.get(idx);
                String pKey = providerKey(endpoints.get(i));
                if (skippedProviders.contains(pKey)) continue;
                try {
                    Response<AiMessage> r = request.apply(models.get(i));
                    coolUntil.set(i, 0L);
                    lastUsed = endpoints.get(i).label();
                    return r;
                } catch (RuntimeException e) {
                    last = e;
                    lastKind = classify(e);
                    lastProvider = pKey;
                    lastCooldown = retryAfterMs(e.getMessage());
                    long until = clock.getAsLong() + lastCooldown;
                    if (lastKind != ErrorKind.OTHER) {
                        skippedProviders.add(pKey);
                        for (int j = 0; j < endpoints.size(); j++) {
                            if (providerKey(endpoints.get(j)).equals(pKey)) coolUntil.set(j, until);
                        }
                    } else {
                        coolUntil.set(i, until);
                    }
                    boolean hasNext = false;
                    for (int k = idx + 1; k < order.size(); k++) {
                        if (!skippedProviders.contains(providerKey(endpoints.get(order.get(k))))) { hasNext = true; break; }
                    }
                    String err = e.getMessage() == null ? "?" : AgentCore.truncate(e.getMessage(), 200);
                    log.accept("llm " + endpoints.get(i).label() + " failed (" + err + ")"
                            + (hasNext ? " — trying the next provider" : ""));
                }
            }
            throw new RuntimeException(friendlyError(lastKind, lastProvider, lastCooldown, models.size(), last), last);
        }
    }
}
