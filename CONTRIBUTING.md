# Contributing to MK8 MicroKernel

First off, thank you for considering contributing to MK8 MicroKernel! Your contributions help push the boundaries of modular, asynchronous, and event-driven Java microkernel architectures.

As an experimental project utilizing **Java 21+ Virtual Threads**, **Unix Domain Sockets (UDS)**, and **JBang**, we welcome all kinds of contributions—from architectural enhancements and logging interceptors to custom plugin tools and agents.

---

## 🚀 How Can I Contribute?

### 1. Reporting Bugs
- Check the open issues in the repository to ensure the bug has not already been reported.
- If it is new, open a new issue. Clearly describe the problem, including:
  - Your environment (OS, JRE/JDK vendor, and version).
  - Terminal stdout logs from running `jbang projects/<App>/Start.java` (for example, `jbang projects/kiwi/Start.java`, the Kiwi you built with `jbang mk8 new kiwi kiwi`).
  - Content of target files under `projects/<App>/logs/` (e.g., `Kernel.log`, `system.log`, or component logs).
  - Clear steps to reproduce the issue.

### 2. Implementing Plugins (Tools and Agents)
MK8 thrives on its decoupled, dynamic plugin architecture. You can contribute new plugins inside an application folder (for example, `projects/kiwi/tools/` or `projects/kiwi/system/` of a Kiwi built from its recipe) and publish them on [mk8.tools](https://mk8.tools):
- **Tools:** Specialized mathematical or operational computational units running in `"on-demand"` lifecycle mode (e.g., Sentiment Analysis, File System tools).
- **Agents:** Intelligent orchestrators utilizing prompt instructions and structured skill specs.
- Ensure your plugin contains a compliant `plugin.json` declaring its type, launcher parameters, subscribes/publishes namespaces, and capability schemas (following the **Plugin Manual**, [en](docs/en/PLUGIN_MANUAL.md#21-pluginjson-reference) · [pt](docs/pt/PLUGIN_MANUAL.md#21-referência-do-pluginjson)).

### 3. Core Infrastructure Enhancements
You can contribute directly to the core kernel logic inside the `kernel/` folder:
- **Interceptors:** Enhancing or writing new implementations of `EventInterceptor` (like security token validation or compression filters).
- **Performance Optimizations:** Tuning UDS length-prefixed frame parsers or improving the throughput of the per-connection reader (virtual) and writer (platform) threads.
- **Routing Rules:** Optimizing bidding auctions (`CapabilityInterceptor`), route caching, or idle sweepers / supervision (`PluginInterceptor`).

### 4. Code Submission Flow
1. Fork the repository.
2. Create a branch for your feature (`git checkout -b feature/amazing-plugin`).
3. Format your Java code conforming to standard conventions.
4. Verify your changes: `jbang tests/KernelTests.java` (kernel regression tests), `jbang tests/AgentTests.java` (agent runtime), `jbang tests/InstallerTests.java` (Kiwi installer), `jbang tests/DocExamplesTests.java` (the manuals' examples), `jbang tests/ToolsTests.java` (the Kiwi tools), `jbang tests/AgentPluginsTests.java` (the Kiwi agents) and `jbang tests/Smoke.java` (builds every entry point and runs every demo project end-to-end). Kernel and agent changes should come with a test. Respect the [decoupling rules](docs/en/ARCHITECTURE.md#decoupling-rules): never read another plugin's files, include its code, or touch its process — use capabilities and events.
5. Commit your changes (`git commit -m 'feat: add image resizing tool plugin'`).
6. Push to the branch (`git push origin feature/amazing-plugin`).
7. Open a Pull Request.

---

## 🧭 Developing MK8

What the [README](README.md) leaves to [mk8.tools](https://mk8.tools): how MK8 is built, its demos,
its guarantees, the repository's structure and its tests.

### The Full Picture

```
                    ┌────────────────────────────────────────┐
                    │                KERNEL                  │
                    │                                        │
Plugin A ──UDS───►  │  ┌──────────────────────────────────┐ │
                    │  │       Interceptor Chain           │ │
Plugin B ──UDS───►  │  │  [IdempotencyInterceptor]         │ │  cache / collapse
                    │  │           ↓                       │ │
Plugin C ──UDS───►  │  │  [CapabilityInterceptor]          │ │  registry / auction
                    │  │           ↓                       │ │
                    │  │  [PluginInterceptor]              │ │  spawn / kill
                    │  │           ↓                       │ │
                    │  │  [Broadcast / Direct Delivery]    │ │
                    │  └──────────────────────────────────┘ │
                    │       ↓           ↓           ↓       │
                    └───────┼───────────┼───────────┼───────┘
                           UDS         UDS         UDS
                            │           │           │
                        Plugin A    Plugin B    Plugin C
```

Every plugin is an independent OS process. The Kernel is the only meeting point. Events flow in, are filtered, routed, cached, and delivered — and each plugin sees only what it subscribed to.

#### Three layers

```
┌──────────────────────────────────────────────────────────────────────┐
│ projects/        applications — plugin.json + code/personas          │
│   <app>/         generated from a recipe (jbang mk8 new kiwi kiwi):  │
│                  the published plugins, outside git                  │
│   ChatAI/ Agents/ LogStorm/ … demos of MK8's own features            │
├──────────────────────────────────────────────────────────────────────┤
│ agent/           shared LLM agent runtime (an agent = a folder with  │
│                  plugin.json + persona .md files, no Java of its own)│
├──────────────────────────────────────────────────────────────────────┤
│ kernel/          UDS bus, event envelope, interceptor chain,         │
│                  plugin SDK (PluginBase) — knows no project/plugin   │
└──────────────────────────────────────────────────────────────────────┘
          dependencies point down only; plugins talk only through the bus
```

A lower layer never names anything above it: the kernel holds no plugin or project id, the agent runtime discovers tools from the kernel catalog (`system.capability.list`), and plugins never read each other's files. See the [decoupling rules](docs/en/ARCHITECTURE.md#decoupling-rules).

---

### Quick Start

#### Prerequisites

- **JDK 21+**
- **[JBang](https://www.jbang.dev/download/)** on your PATH

**Kernel socket.** All components meet on one Unix Domain Socket: `-Dmk8.socket`, else the environment variable `MK8_SOCKET`, else `/tmp/mk8/kernel.sock` (`C:\tmp\mk8\kernel.sock` on Windows). Set `MK8_SOCKET` to run several systems side by side — launchers pass it on to every process they start. A launcher refuses to start when a live kernel already listens on the socket, and silently replaces a stale socket file left by a crash.

#### Option 1 — Local clone

```bash
git clone https://github.com/gazolla/MK8.git
cd MK8

# Run any example from anywhere inside the project tree:
jbang projects/SimpleProject/Start.java
jbang projects/PluginProject/Start.java
jbang projects/InterceptorsProject/Start.java
jbang projects/ChatAI/Start.java
jbang projects/LogStorm/Start.java
jbang mk8 new kiwi kiwi     # Kiwi, the full multi-agent system, built from its recipe (see below)
jbang mk8 start kiwi
```

#### Kiwi — the full multi-agent system

Kiwi is not in the repository: it is a **recipe** on [mk8.tools](https://mk8.tools) (the list of
its published plugins, each at a pinned version), and `jbang mk8 new` builds it into
`projects/<name>/` — yours, outside git. Build it once, then start it:

```bash
jbang mk8 new kiwi kiwi                 # build projects/kiwi from the kiwi recipe (then the onboarding)
jbang mk8 start kiwi                    # boot everything + interactive console
jbang mk8 dev kiwi                      # headless; stays up until Ctrl+C
jbang mk8 start kiwi --clean            # clear logs first
jbang mk8 start kiwi --reset-memory     # delete the agents' session databases first
jbang mk8 stop                          # stop a running system
jbang mk8 apps                          # the applications under projects/ (and their recipes)
jbang mk8 recipes                       # the application recipes on mk8.tools
```

`jbang mk8` is the platform's command (`launcher/mk8.java`, named by `jbang-catalog.json` at the
root); it works from anywhere inside MK8, and inside an application's folder the name can be left
out. Flags combine (`jbang mk8 dev kiwi --clean`). Environment:

| Variable | Purpose |
|---|---|
| `OPENROUTER_API_KEY` | LLM access for the agents (required for real answers). Agents may name another `llm.provider` (`openai`, `anthropic`, `gemini`, `nvidia`, `groq`, `mistral`, `deepseek`, `ollama`) and `llm.fallbacks`; each provider reads its own key variable (e.g. `GEMINI_API_KEY`). Also pays for voice messages: transcription and spoken answers (`tool-audio`) |
| `TELEGRAM_BOT_TOKEN` | Enables the Telegram gateway (optional) |
| `TELEGRAM_ALLOWED_USERS` | Comma-separated Telegram user ids allowed to talk to the bot — **deny-by-default**; `*` opens it to anyone (not recommended) |
| `MK8_SOCKET` | Kernel socket path; set it to run a second system side by side |
| `MK8_DASHBOARD_HOST` / `MK8_DASHBOARD_PORT` | Dashboard bind address (default `127.0.0.1:8080`; it has no authentication) |
| `MK8_WORKFLOW_DB` | Workflow database path (default `projects/<app>/data/workflows.db`) |
| `MK8_MIND_DIR` | Kiwi identity files folder (default `projects/<app>/mind/`) |
| `MK8_BUDGET_FILE` | Kiwi budget usage file (default `projects/<app>/data/budget.json`) |
| `MK8_HEARTBEAT_SECONDS` | How often the Kiwi heartbeat checks whether a cycle is due (default 900; minimum 10) |
| `MK8_MCP_CONFIG` | Kiwi MCP servers file (default `projects/<app>/data/mcp.json`) |
| `MK8_VAULT_DIR` | Kiwi's encrypted secrets, `secrets.enc` and `vault.key` (default `~/.kiwi/`) |
| `MK8_SESSIONS_DIR` | Agents' conversation histories, `sessions-<agent>.db` (default `<project>/data/`) |
| `MK8_WORKSPACE_DIR` / `MK8_SCRATCH_DIR` | Kiwi owner workspace (default `projects/<app>/workspace/`) and per-agent scratches (default `projects/<app>/scratch/`) |

Details: [docs/kiwi/README.md](docs/kiwi/README.md).

#### Option 2 — Directly from GitHub (no clone required)

JBang fetches the script and its dependencies from GitHub. On the first run, the full repository is downloaded and cached at `~/.jbang/mk8/` so subsequent runs start immediately.

```bash
# SimpleProject — raw UDS producer/consumer
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/SimpleProject/Start.java

# PluginProject — persistent plugins with PluginInterceptor
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/PluginProject/Start.java

# InterceptorsProject — idempotency + collapsing demo
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/InterceptorsProject/Start.java

# ChatAI — interactive LLM terminal chat (requires OPENROUTER_API_KEY)
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/ChatAI/Start.java

# LogStorm — JavaFX load test dashboard (requires JDK with JavaFX)
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/LogStorm/Start.java
```

**Force cache refresh** (pull latest changes from GitHub):

```bash
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/LogStorm/Start.java --update
```

#### What happens on first remote run

```
[BOOT] Downloading MK8 from GitHub...
[BOOT] Source: https://github.com/gazolla/MK8/archive/refs/heads/main.zip
[BOOT] Download complete (1 MB). Extracting...
[BOOT] Extracted to: /Users/you/.jbang/mk8

[BOOT] Starting Kernel (IdempotencyInterceptor CapabilityInterceptor PluginInterceptor)...
[BOOT] Waiting for Kernel UDS socket..... Connected!
...
```

#### InterceptorsProject — expected output

```
╔══════════════════════════════════════════════════════╗
║    MK8 Kernel-Extendido — Idempotency & Collapsing    ║
║  3 plugins: DemoRunner → SummaryAgent → WordCount    ║
╚══════════════════════════════════════════════════════╝

[DEMO] → Sent concurrent request #1 corrId=haiku-collapsed-id
[DEMO] → Sent concurrent request #2 (duplicate) corrId=haiku-collapsed-id
[DEMO] Both requests in-flight. Waiting for collapsing...

[DEMO] 🟢 Plugin spawned: word-count pid=32221
┌─ Result received (latch=3) corrId=haiku-collapsed-id ──
│ 📄 Text Analysis Report
│ Words: 13  Sentences: 1  Unique: 12  (rich vocabulary)
│ Top words: pond(×2) the(×1) into(×1) a(×1) silent(×1)
└──────────────────────────────────────────────────────

┌─ Result received (latch=2) corrId=haiku-collapsed-id ──
│ 📄 Text Analysis Report  [collapsed — same result, one execution]
└──────────────────────────────────────────────────────

[DEMO] === RUNNING SEQUENTIAL CACHE HIT TEST ===
[DEMO] → Sent sequential request #3 in 0ms

┌─ Result received (latch=1) corrId=haiku-collapsed-id ──
│ 📄 Text Analysis Report  [served from cache — no plugin invoked]
└──────────────────────────────────────────────────────

✅ All 3 analyses complete! Idempotency & Collapsing successfully validated.
```

#### LogStorm — JavaFX load test

LogStorm opens a live dashboard window with an animated event bus. It exercises bidding auctions, on-demand lifecycle, idempotency cache, and Single-Flight collapsing simultaneously under configurable load.

```
🌩 LogStorm — MK8 Load Test                          [▶ Play]  [■ Stop]

  PROCESSED          RATE             AUCTION WINS
  8,429              142 / sec        processor-fast    6,023  (71%)
                                      processor-thorough 2,406  (29%)

  [log-emitter]      [proc-thorough]    [proc-fast]
       ○                  ○                  ○
       │     ●→→→→        ↑|               |↑
  ══════════════════ EVENT BUS ══════════════════════
       │                  |               |↓
       ○                  ○                  ○
  [idempotency]      [capability]      [dashboard]

  SEVERITY                         RECENT EVENTS
  DEBUG  ████████░░  40%           [INFO]  svc-auth  user 234 authenticated
  INFO   ██████░░░░  30%           [ERROR] svc-db    connection refused
  WARN   ████░░░░░░  18%           [WARN]  svc-api   slow response 445ms
  ERROR  ███░░░░░░░  10%           [FATAL] svc-queue out of memory
  FATAL  █░░░░░░░░░   4%

  RATE OVERRIDE ─────────────────────────────────────────────
  [10 ────────────────●──────────── 300]   142  logs/sec
```

**Requires a JDK with JavaFX** (Liberica, Zulu with FX, GraalVM, or any JDK 21+ with JavaFX modules on the module path).

---

### Guarantees

| Area | What holds | Where |
|---|---|---|
| Socket | One kernel per socket: a live one is refused, a stale file left by a crash is replaced; shutdown stops whole process trees (no orphaned JVMs) | `KernelSocket`, `ProcessTree`, launchers |
| Plugin install | Transactional: validated before touching disk, built in staging, smoke-tested on an isolated kernel, swapped with backup and rollback — a broken build never replaces a working plugin; replacing a tool reruns its whole regression suite (`regression.json`, which grows with every passing smoke test) and keeps every capability it declared; a change to an installed plugin can be a reviewed proposal (diff in `data/proposals/<id>/`) applied only over the exact version it was made against | Kiwi `system/plugin-installer` |
| Idempotency | Retries with the same `correlationId` are answered from cache; capabilities declaring `"idempotent": true` also share one execution across callers (key = name + canonical input), each caller answered under its own `correlationId` | `IdempotencyInterceptor` |
| Workflows | Durable (SQLite WAL); on restart, finished tasks keep their outputs and an interrupted task re-runs only if idempotent or `retryTask` — otherwise it fails, so side effects never repeat; late answers are ignored; one engine per database (OS lock on `<db>.lock`, freed when the process dies) | Kiwi `system/workflow` |
| Single voice | A workflow's outcome is told to the user by the agent that submitted it (`eventTriggers`), in the same conversation history | `agent/` + Kiwi `assistant` |
| Bounded autonomy | Background work only while a goal is active and within a daily budget; only allow-listed (reversible) capabilities, anything else only with the owner's approval of that exact DAG, once; one writer per file (later DAGs wait); an isolated agent (the steward) writes only to its own scratch, and a file reaches the owner's workspace only through an approved `tool.workspace.promote` (never replacing an existing file); new capabilities only through an approved, additive creation (no overwrite), and only the new name is granted; the limits are enforced by the engine and the heartbeat, not by the agent; the agent cannot re-enable its own paused goal; identity files are saved with optimistic versions | Kiwi `system/budget`, `system/heartbeat`, `system/context`, `tools/filesystem` |

---

### Project Structure

```
MK8/
│
├── kernel/                              # Core infrastructure (Layers 1 & 2)
│   ├── Kernel.java                      # UDS server, routing tables, interceptor chain
│   ├── KernelEvent.java                 # Universal event envelope, frame protocol, logging
│   ├── KernelSocket.java                # Socket path rule (-Dmk8.socket / MK8_SOCKET) + live/stale check
│   ├── ProcessTree.java                 # Stops a process with its descendants (no orphaned JVMs)
│   ├── Jbang.java                       # jbang → jbang.cmd on Windows
│   ├── Log.java                         # Leveled logging to stdout and the bus
│   └── interceptors/
│       ├── CatalogView.java                 # Staged/swapped view of the scanned catalog (shared helper)
│       ├── capability/
│       │   └── CapabilityInterceptor.java   # Live registry, auctions, capability routing
│       ├── idempotency/
│       │   └── IdempotencyInterceptor.java  # Cache, Single-Flight collapsing, semantic keys
│       ├── blackboard/
│       │   └── BlackboardInterceptor.java   # Shared KV store: scopes, TTL, versioning
│       ├── log/
│       │   └── LogInterceptor.java          # Consolidated log sink
│       └── plugin/
│           ├── PluginBase.java              # Plugin connection framework (UDS + event loop)
│           ├── PluginConfig.java            # Typed plugin.json accessors
│           └── PluginInterceptor.java       # Plugin discovery, catalog, process lifecycle
│
├── agent/                               # Shared LLM agent runtime (Layer 2)
│   ├── Agent.java                       # Entry point: jbang agent/Agent.java <persona dir>
│   ├── AgentCore.java                   # Dispatch, conversation turns, eventTriggers
│   ├── MissionRunner.java               # Tool-calling loop per mission
│   ├── SkillLoader.java                 # Tools from system.capability.list
│   └── …                                # AgentConfig, CapabilityRouter, BlackboardClient, SessionStore
│
├── helpers/
│   ├── BootHelper.java                  # Project root resolution + GitHub download fallback
│   ├── Recipe.java                      # The recipe format (recipes/*.json)
│   ├── RegistryClient.java              # mk8.tools: catalog, checked downloads, the package cache, requires
│   └── Plugins.java                     # The plugins installed in an application; versions
│
├── launcher/                            # The platform's launcher for applications: jbang mk8 <command> <app>
│   ├── mk8.java                         # new, start, dev, onboard, stop, health, report, inspect, apps, version
│   ├── New.java                         # jbang mk8 new <recipe> <name>: assemble, verify, activate (all or nothing)
│   ├── template/                        # What every application has: Start.java and the guaranteed helpers
│   ├── Boot.java                        # The single boot: kernel + interceptors + the app's launch blocks
│   ├── Onboard.java                     # First-run setup: LLM keys, variables, the plugins' setup steps
│   └── Dev · Stop · Health · TeamReport · InspectSchemas · DevClient · App
│
├── recipes/                             # Test copies of the application recipes (kiwi, family, kiwi-base) and their manuals; the real ones are on mk8.tools
│
├── projects/                            # Runnable examples (Layer 3)
│   ├── SimpleProject/                   # Raw UDS producer/consumer — no PluginBase
│   │   ├── Start.java
│   │   ├── Producer.java
│   │   └── Consumer.java
│   │
│   ├── PluginProject/                   # Persistent plugins with PluginInterceptor
│   │   ├── Start.java
│   │   ├── producer/
│   │   └── consumer/
│   │
│   ├── InterceptorsProject/             # Full interceptor stack demo
│   │   ├── Start.java
│   │   ├── demo-runner/                 # Transient client — fires requests, validates results
│   │   ├── summary-agent/              # Persistent agent — orchestrates tool calls
│   │   └── word-count/                 # On-demand tool — spawned on first invocation
│   │
│   ├── ChatAI/                          # Interactive LLM terminal chat
│   │   ├── Start.java
│   │   ├── agent/                       # Persistent LLM agent (reads config from plugin.json)
│   │   └── console/                     # System plugin — stdin → chat.prompt → display
│   │
│   ├── <your apps>/                     # Generated by jbang mk8 new <recipe> <name> (e.g. kiwi): not versioned
│   │   ├── Start.java                   # = jbang mk8 start <name>
│   │   ├── app.json                     # the recipe it came from and each plugin's version, author, sha256
│   │   ├── agents/ · tools/ · system/   # the recipe's plugins, one folder per id
│   │   └── helpers/                     # KernelClient, SecretClient, Net, Workspace (the guaranteed helpers)
│   │
│   ├── Agents/ · BlackboardProject/ · SupervisorProject/   # Smaller demos
│   │
│   └── LogStorm/                        # JavaFX load test — auctions, idempotency, on-demand lifecycle
│       ├── Start.java
│       ├── log-emitter/                 # Generates synthetic logs in waves; Play/Stop via events
│       ├── processor/
│       │   └── ProcessorTool.java       # Shared tool code (used by both processor instances)
│       ├── processor-fast/              # on-demand, bidWeight: 1.5, ~5ms — wins most auctions
│       ├── processor-thorough/          # on-demand, bidWeight: 0.8, ~20ms — lower bid, backup provider
│       └── dashboard/                   # JavaFX plugin: live metrics, animated event bus, rate slider
│
├── tests/                               # jbang tests/KernelTests.java · jbang tests/Smoke.java
│   ├── KernelTests.java                 # Kernel/interceptor regression tests (no external deps)
│   ├── AgentTests.java                  # Agent runtime tests (catalog tool discovery, LLM providers and failover)
│   ├── InstallerTests.java              # Transactional installer tests (staging, rollback, smoke gate)
│   ├── WorkflowTests.java               # Durable workflow engine: recovery, late answers, cancel
│   ├── McpTests.java                    # MCP bridge against tests/fixtures/FakeMcpServer.java
│   ├── WorkspaceTests.java              # Workspace per agent: scratch overlay and promote
│   ├── ChannelTests.java                # Channel contract: sessions, allow-list, secrets, files, owner.notify
│   ├── DocExamplesTests.java            # The manuals' example plugins: built and gate-checked in place
│   ├── ToolsTests.java                  # Kiwi tools: code ↔ plugin.json contract, guards (compute gate), regression suites
│   ├── KiwiToolsTests.java              # Native kiwi-tools suite: contract, packaging, unit tests, packed smoke gates
│   ├── RenderTests.java                 # tool.render: every kind to PNG/PDF in a local browser, no network, temp workspace
│   ├── AgentPluginsTests.java           # Kiwi agents: plugin.json contract, prompt file refs, tools they can see
│   ├── RoutingEval.java                 # LIVE: the assistant's routes (fixtures/routing-cases.json) on an isolated Kiwi
│   ├── LoadEval.java                    # LIVE: memory, prompt order and parallel load on an isolated Kiwi (concorrencia.md)
│   ├── GeneratorTests.java              # jbang mk8 new: template, package cache, all-or-nothing assembly
│   ├── DevTests.java                    # jbang mk8 dev: which flags boot a system, --wait-ready only waits
│   ├── Setup.java                       # Builds projects/t-kiwi from the kiwi recipe: what the plugin tests compile against
│   ├── RecipeApp.java                   # --recipe <name>: the integration tests on an app built from a recipe
│   ├── recipes/mini.json                # The generator's small test recipe
│   └── Smoke.java                       # Builds every entry point + runs all demo projects end-to-end (--recipe: + the recipe)
│
└── docs/                                # Documentation (index: docs/README.md)
    ├── kiwi/                            # Kiwi: README (services, agents, tools) and design docs (steward, troubleshooter, family, evolver, concurrency, components)
    ├── en/                              # English: USER_MANUAL, PROMPTS, PLUGIN_MANUAL, CONCEPTS, ARCHITECTURE, CREATE_INTERCEPTOR
    ├── pt/                              # Português: the same files
    └── examples/                        # Tested example plugins (tools, system, agents)
```

---

### Testing

Every push to `main` and every pull request runs these suites in the CI (`.github/workflows/ci.yml`): the core on Linux and
Windows, the plugin suites and Smoke on Linux. A new `tests/*Tests.java` is picked up by itself; `KiwiToolsTests` is left
out, because it needs `projects/kiwi-tools`, a folder that is not versioned.

```bash
jbang tests/Setup.java         # first: projects/t-kiwi from the kiwi recipe — the plugin tests compile the published plugins there
jbang tests/KernelTests.java   # fast regression tests: interceptors (fake bus) + a real Kernel over UDS
jbang tests/AgentTests.java    # agent runtime: tool discovery from the kernel catalog, LLM provider chain
jbang tests/InstallerTests.java # Kiwi plugin installer: validation, rollback, smoke gate on an isolated kernel
jbang tests/WorkflowTests.java  # Kiwi workflow engine: SQLite persistence and restart recovery
jbang tests/McpTests.java       # Kiwi MCP bridge: handshake, env isolation, registration, calls, restart
jbang tests/WorkspaceTests.java # Kiwi workspace per agent: scratch writes, overlay reads, promote guards
jbang tests/ChannelTests.java   # Kiwi channel contract (helpers/Channel.java) with a recording surface
jbang tests/DocExamplesTests.java # docs/examples: each plugin built in place, its regression cases run, manuals in sync
jbang tests/ToolsTests.java    # Kiwi tools: code ↔ plugin.json contract, security guards, regression suites (--offline skips them)
jbang tests/KiwiToolsTests.java # Native kiwi-tools suite: contract, self-contained packaging, unit tests, packed smoke gates
jbang tests/RenderTests.java   # tool.render: svg/html/markdown/mermaid/vega-lite → PNG/PDF, offline page, temp workspace
jbang tests/AgentPluginsTests.java # Kiwi agents: plugin.json contract, files and tools their prompts name
jbang tests/RoutingEval.java   # LIVE (real LLM, minutes): where the assistant sends each message, on an isolated Kiwi
jbang tests/LoadEval.java      # LIVE (real LLM, minutes): instance memory, prompt order, 1/5/10 parallel conversations
jbang tests/Smoke.java         # builds every JBang entry point, then runs all demo projects end-to-end
jbang tests/Smoke.java --no-build
jbang tests/GeneratorTests.java # jbang mk8 new: template, package cache, recipes from the registry, all-or-nothing assembly (live: the mini recipe)
```

**On a recipe.** `Smoke`, `RoutingEval` and `AgentPluginsTests` take `--recipe <name>` (or
`--recipe-file <file>`): instead of `projects/t-kiwi`, they run on an application the generator builds
from that recipe for the run (`projects/t-<recipe>-<n>/`, removed at the end). The integration test
is the assembly test: if the recipe does not assemble and verify, nothing runs.

```bash
jbang tests/Smoke.java --recipe kiwi            # + the recipe assembles, boots isolated, passes its cases
jbang tests/AgentPluginsTests.java --recipe kiwi
jbang tests/RoutingEval.java --recipe kiwi      # LIVE
```

All exit with code `0` on success, on Linux, macOS and Windows. The [decoupling rules](docs/en/ARCHITECTURE.md#decoupling-rules) they protect: plugins and kernel share only the protocol and capability/event contracts.

---

## 🛠 Technical Stack & Requirements

To contribute code, ensure your environment has:
- **JDK 21** or higher (leveraging Virtual Threads and Unix Domain Sockets support).
- **JBang** installed and configured in your terminal PATH.
- **Git** configured locally.

---

## ⚖️ Code of Conduct

By participating in this project, you agree to maintain a respectful, inclusive, and collaborative environment for everyone in the community.

---

## 📝 License

By contributing, you agree that your contributions will be licensed under the **Apache License 2.0**.
