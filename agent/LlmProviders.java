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
            for (int i : order) {
                try {
                    Response<AiMessage> r = request.apply(models.get(i));
                    coolUntil.set(i, 0L);
                    lastUsed = endpoints.get(i).label();
                    return r;
                } catch (RuntimeException e) {
                    last = e;
                    coolUntil.set(i, clock.getAsLong() + COOLDOWN_MS);
                    String err = e.getMessage() == null ? "?" : AgentCore.truncate(e.getMessage(), 200);
                    log.accept("llm " + endpoints.get(i).label() + " failed (" + err + ")"
                            + (i == order.get(order.size() - 1) ? "" : " — trying the next provider"));
                }
            }
            throw new RuntimeException("all " + models.size() + " llm providers failed; last: " + (last != null ? last.getMessage() : "?"), last);
        }
    }
}
