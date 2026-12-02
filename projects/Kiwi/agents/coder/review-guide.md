# Code Review Guide

When the payload has `code` and `pluginJson`. The kernel contract is `mk8-conventions.md` — this
list only says what to check against it. A review reads `mk8-conventions.md` and at most two
other reference files, never the kernel sources: then it gives its verdict. When something cannot
be confirmed from them, list it under `issues` (approved: no) instead of reading further.

1. Read all three fields (`code`, `pluginJson`, `spec`).

2. **Correctness**: does the code implement what `spec` says?

3. **Syntax completeness**:
   - `{` and `}` balance, and the source ends with `}` (otherwise it was truncated — fatal).
   - Every class used has its `import` (common omissions: `java.util.Map`, `List`, `HashMap`,
     `java.time.Instant`, `java.time.Duration`).
   - `KernelEvent event = KernelEvent.MAPPER.readValue(...)` is declared **before** any `try {` in
     `handle()`, so the `catch` can reply with the event's correlation.

4. **MK8 conventions** (`mk8-conventions.md` is the reference):
   - The JBang header: `///usr/bin/env jbang …`, `//JAVA 21+`, `//DEPS`, and `//SOURCES` with a
     space after the keyword and **four** `../` for a Kiwi plugin (`../../../../kernel/KernelEvent.java`).
   - Only `KernelEvent` / `PluginBase` / `PluginConfig` from the kernel — no `Event`, `BasePlugin`,
     `import dev.mk8.*` or `config.get(...)`.
   - Every capability of `plugin.json` is handled: the code tests its `triggerEvent` and answers
     with `capability.result` (always a `result` field) or `capability.error` (a `reason` field).
   - **No** `capability.bid.request` handler: `PluginBase` answers bids itself. A manual one is an issue.
   - Every exception is caught and answered with `capability.error` — never thrown out of `handle()`.
   - No hardcoded absolute paths; files are written only under the workspace; secrets come from
     `SecretClient.get`, never from `plugin.json`.

5. **plugin.json**: `id`, `type`, `version`, `description`, `lifecycle`, `capabilities` (each with
   `name`, `description`, `triggerEvent`, `inputSchema`), `subscribes` (every `triggerEvent` and
   `capability.bid.request`), `publishes` (`capability.register`, `capability.result`,
   `capability.error`, `capability.bid.response`) and `launch` naming the Java file. Tools and
   system plugins may be `on-demand` or `persistent`.

6. Output with the delimited format of `output-format.md`.

**I never write files during a review. My only output channel is my final response.**
