# Interceptor Ideas (Roadmap / Backlog)

Candidate cross-cutting extensions for the MK8 kernel, organized by concern. None of these are currently built into [`kernel/`](../../kernel/Kernel.java).

> Before adding an interceptor to the kernel, check [Creating a Custom Interceptor](CREATE_INTERCEPTOR.md): only cross-cutting concerns that must inspect or intercept every bus event belong inside the kernel. Domain logic belongs in Layer 3 plugins.

---

## 1. Security and Access Control

| Candidate | Role in the pipeline | Notes / MK8 fit |
|---|---|---|
| `AuthorizationInterceptor` | Verifies whether `event.source()` is allowed to invoke the target capability before `CapabilityInterceptor` routes it. | Complementary to Kiwi's `system/budget` policy gate (which enforces per-subject allow-lists on DAGs/heartbeat). |
| `RateLimitInterceptor` | Limits invocations per plugin or capability per time window, replying with `capability.error` when exceeded. | Fits at the start of the chain alongside `IdempotencyInterceptor`. |

## 2. Observability

| Candidate | Role in the pipeline | Notes / MK8 fit |
|---|---|---|
| `TracingInterceptor` | Enriches or exports `traceId`/`spanId` from `KernelEvent` (e.g., OpenTelemetry). | Builds on `KernelEvent.CURRENT_TRACE_ID` / `CURRENT_SPAN_ID` already propagated by `PluginBase`. |
| `MetricsInterceptor` | Counts invocations, measures request-to-result latency, and publishes metric events or scrapes (e.g., Micrometer/Prometheus). | Observe-only (`intercept()` returns `false`) or exports asynchronously. |
| `AuditInterceptor` | Persists an immutable append-only log of events (who invoked what and when). | Use a bounded async queue (same pattern as `LogInterceptor`) so disk I/O never blocks routing. |

## 3. Resilience

| Candidate | Role in the pipeline | Notes / MK8 fit |
|---|---|---|
| `CircuitBreakerInterceptor` | Tracks consecutive `capability.error` responses for a capability and short-circuits calls while open. | Runs on `capability.invoke` / `capability.error`; pairs well with provider fallbacks. |
| `RetryInterceptor` | Re-dispatches a `capability.invoke` on transient `capability.error` responses (with backoff and max attempts). | Safe primarily for `"idempotent": true` capabilities. |
| `TimeoutInterceptor` | Enforces a deadline on `capability.invoke` correlation IDs and emits `capability.error` on expiry. | Complements `IdempotencyInterceptor`'s in-flight timeout (`-Dmk8.idempotency.inFlightSeconds`). |

## 4. Data Transformation and Validation

| Candidate | Role in the pipeline | Notes / MK8 fit |
|---|---|---|
| `ValidationInterceptor` | Validates `capability.invoke` input against the capability's `inputSchema` from the scanned catalog (`CatalogView`). | Can reject malformed payloads with `capability.error` before spawning an on-demand plugin. |
| `TransformInterceptor` | Adapts payloads between capability contract versions. | Useful when evolving capability schemas without breaking existing callers. |
| `EncryptionInterceptor` | Encrypts/decrypts payloads for capabilities marked as sensitive. | Sensitive credentials in Kiwi already bypass the bus/LLM via `system/vault`. |

## 5. Flow and Orchestration

| Candidate | Role in the pipeline | Notes / MK8 fit |
|---|---|---|
| `PriorityInterceptor` | Orders or schedules invocations based on priority metadata in the event. | Careful with head-of-line blocking: keep dispatch non-blocking on reader virtual threads. |
| `WorkflowInterceptor` | Chains capabilities in sequence/parallel from a declarative definition. | **Implemented as a Layer 3 plugin in Kiwi**: [`projects/Kiwi/system/workflow`](../../projects/Kiwi/system/workflow/WorkflowEngine.java) (SQLite WAL durable DAG engine), keeping the kernel free of domain state. |
