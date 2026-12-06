# Kiwi Multi-Agent System

> **Using Kiwi?** Start with the User Manual ([en](../../docs/en/USER_MANUAL.md) · [pt](../../docs/pt/USER_MANUAL.md)). **Building plugins?** The Plugin Manual ([en](../../docs/en/PLUGIN_MANUAL.md) · [pt](../../docs/pt/PLUGIN_MANUAL.md)). This README is the reference for every Kiwi component.

Kiwi is a multi-agent system built on the MK8 event-driven microkernel. Components within the system communicate via JSON messages sent over a UNIX domain socket. The project is implemented in Java 21+ and executes using JBang.

## Directory Layout

* `Boot.java`: Orchestrates the system startup process, launching the kernel and configured plugins.
* `Start.java`: Serves as the interactive entry point, starting the system and handing control to the terminal console.
* `agents/`: Contains configuration files and instruction documents for autonomous agents.
* `data/`: Stores database files for sessions.
* `dev/`: Contains utilities for health checks, command-line invocation, and system shutdown.
* `helpers/`: Contains shared helper code, such as the vault client.
* `logs/`: Stores log outputs for each component.
* `mind/`: Kiwi's identity files (`Soul.md`, `User.md`, `Journal.md`, one file per goal in `goals/<pasta>.md` and its summary in `summaries/<pasta>.md`) and the journal's search index (`memory.db`), created at runtime by `system/context` and ignored by git (override with `MK8_MIND_DIR`).
* `system/`: Contains system-level plugins for budget, console, context, dashboard, heartbeat, telegram, vault, and workflows.
* `tools/`: Contains capability-providing tools for browser, search, weather, filesystem, and other utilities.
* `workspace/`: Represents the sandboxed directory where agents read and write output files.

## Architecture

Kiwi uses a microkernel architecture where all components communicate by publishing and subscribing to events over a UNIX domain socket located at `/tmp/mk8/kernel.sock`.

### Event Loop and Message Format

Messages are JSON frames serialized using the `KernelEvent` class. Each frame contains:
* `type`: The event identifier (e.g., `chat.prompt`, `capability.invoke`).
* `payload`: A JSON-encoded string containing the event data.
* `source`: The identifier of the publishing component.
* `correlationId`: A string to associate responses with requests.
* `sessionId`: A string representing the active chat or user session.
* `traceId`: An identifier for tracking event propagation.

### Core Interceptors

The kernel passes events through five interceptors:
1. `IdempotencyInterceptor`: Tracks message identifiers to prevent duplicate processing of the same request. Read-only tools (`wikipedia`, `search`, `rss-news-tool`, `weather-tool`) declare `"idempotent": true`, so equal requests from any agent share one execution and a cached answer (5–10 min).
2. `CapabilityInterceptor`: Manages capability registration and routes method calls to the registering provider.
3. `PluginInterceptor`: Controls the lifecycles of plugins, spawning on-demand instances when their capabilities are invoked.
4. `BlackboardInterceptor`: Provides a key-value store scoped by session, workflow, or globally.
5. `LogInterceptor`: Records events for diagnostics.

## System Services

System plugins are located in the `system/` directory and execute continuously in persistent mode:

* **Channel contract (`helpers/Channel.java`)**: A channel connects the owner's conversations somewhere (a chat app, a terminal) to the bus. It implements only a small `Channel.Surface` (text, status, typing, answer, file, erase a message) and feeds what the user types to `Channel.inbound(conversation, user, text, ref)`; the rest is the contract, the same for every channel: one session per conversation (`<prefix>-<conversation>`, a new one after `/reset`), and a channel shows only events of its own sessions; **deny-by-default** access through `<CHANNEL>_ALLOWED_USERS` (comma-separated, `*` opens it); built-in `/help`, `/reset`, `/cancel` (any other `/…` goes to the assistant as text); answers come as `chat.thinking`/`chat.typing`/`chat.response`; files announced through `workspace.file.updated` during a request are sent with its answer; `secret.elicit` makes the next message go straight to the vault (`secret.set`, erased from the chat, never seen by the model); `owner.notify {text}` (e.g. a pending approval) is shown in every owner conversation. Approvals need no channel code: the owner answers in any channel and the assistant records it, so every channel inherits the same gate. A new channel (WhatsApp, Discord, …) is a system plugin with `//SOURCES ../../helpers/Channel.java`, a Surface and its own receive loop.
* **Console (`system/console`)**: The terminal channel. The local user is the owner; one conversation, session `console-local`; `/quit` exits.
* **Budget (`system/budget`, on-demand)**: Daily limits and capability allow-lists per subject (`plugin.json` → `budget.policies`; a subject without a policy is unlimited). `budget.authorize {subject, spend:{resource:n}, capabilities}` checks and records the spend atomically (a refusal spends nothing); `budget.status` shows limits, today's usage and the allow-list, with each allowed capability's input fields from the catalog (`inputs`, `*` = required) so an agent that sees them only by name can write a DAG task. Usage is kept per local day in `data/budget.json` (`MK8_BUDGET_FILE`). The steward's policy: 12 cycles, 4 workflows, 16 tasks and 3 notes a day, only reversible capabilities (research, search, Wikipedia, RSS, weather, date, crypto quote). The gates are the components that act — the workflow engine and the heartbeat — not the agent, so the limits hold whatever an LLM decides. **Approvals** (owner in the loop): a DAG with a capability outside the subject's allow-list (send, write, install, spend) passes only with `approvalId` of a granted approval of that exact DAG (canonical hash) — once, within `grantedHours` (24), still inside the daily limits. `budget.approval.request {dag, summary}` stores the request (expires after `pendingHours`, 48) and tells the owner through `owner.notify`; `budget.approval.decide` is allowed only for `approvals.grantors` (the assistant, relaying the owner's words), so the agent that asks can never approve itself; `approval.decided` tells the asker. Requests are kept in `data/approvals.json` (next to the budget file). A DAG another subject asked approval for (pending or granted) can only be run by that subject, so whoever relays the owner's answer cannot run it as well. **Creating capabilities** (D3): `budget.approval.request` takes `grants` — the new capability name(s) an `agent.create` DAG will add (only in a DAG with a task from `approvals.creators`, only `tool.*`/`agent.*` names the catalog does not list yet; an unreadable catalog refuses them). The owner's notice says what will be granted; once the approval is used the subject may use those capabilities on its own (`budget.status` lists them under `created` once the catalog has them, and under `notCreated` while the creation failed or has not finished). A policy with `additiveOnly` (the steward's) refuses any task with `overwrite: true`, so creation never replaces an installed plugin. **Standing agreements** (combinado): `budget.approval.request {summary, standing: [{capability, pins}], until}` with no DAG asks the owner once for what the subject may do on its own until a date (at most `maxStandingDays`, 180); granted, a DAG passes without an `approvalId` when every task of an off-list capability matches one item's pins (each pinned input equal, or a prefix when the pin ends in `*`, never with `..`) and none has `overwrite`. It runs nothing by itself, expires after `until`, and `budget.approval.revoke` (grantors only) ends it at once; `approvals.neverStanding` (creating, proposing or applying a capability) is always approved per DAG. `budget.status` lists the subject's agreements under `standing`. **Short notes:** `owner.inform {text}` (≤ 500 chars) lets a background agent tell the owner something that cannot wait; each note spends one `notify` of the caller's day (the same counting as `authorize`) and is published as `owner.notify` prefixed `📌 <caller>:`.
* **Context (`system/context`, on-demand)**: The only owner of `mind/`. `context.status` (which files exist, whether the Soul was ratified, whether the goal is active and its next cycle, journal size, and the owner's profile), `context.load {scope}` (a missing file returns its template from `system/context/templates/`; the journal returns only its last entries) `context.save {scope, content}` and `context.search {query, k, kind, pasta}` (with `kind`, only that kind of entry — the best matches, topped up with its latest ones — so `kind: reflexao` finds earlier goals' learnings whatever words they used). Each file has its writers (`plugin.json` → `context.owners`: Soul and User by the `assistant`, Goal, Journal and Summary by the `steward`, checked against the caller); the Soul is saved only with `ratified: true`, which the assistant sets only after the user approved the text, and is stamped with the template version it was ratified against (`<!-- soul-template: N -->`): when the template gains rules, `context.status` reports `soul.templateNewer` and `context.load {scope: soul, template: true}` returns the template for review — the owner's Soul never changes on its own; the journal is append-only (one dated entry per save). **Memory:** every journal entry is also indexed in SQLite FTS5 (`mind/memory.db`; accents folded, words match as prefixes, bm25 ranking) in the same locked step, and the index is rebuilt from `Journal.md` whenever their counts differ, so the two never diverge. The journal is never loaded whole: readers get the last entries, a search, and `Summary.md` — the steward's own condensed reflection, capped at 4000 characters; `context.status` reports how many entries are newer than it (`journal.unsummarized`). **Concurrency:** `context.load` returns a `version` (content hash) and a whole-file save must carry the version it was based on, so an edit made in between — by the owner or another turn — is refused instead of overwritten; journal entries with a `ref` (e.g. a workflow id) are recorded once per kind. **On/off switch:** the goal's `Status:` line (`ativo`/`pausado`/`concluido`) never changes through a goal save once set; only `context.goal.status`, allowed for `context.statusOwners` (the assistant, on the owner's request), flips it — the agent that pursues the goal cannot re-enable itself. **Closing:** `context.goal.archive` (the goal's writer, only for a `concluido` goal) moves that goal's file and summary to `mind/arquivo/<date>-<Pasta>/` (as `Goal.md`, `Summary.md`; `-2`, `-3` on a clash); the journal and its index stay, one and searchable. **Several goals (Fase 14):** each goal is named by its `Pasta` and lives in `mind/goals/<pasta>.md` (summary in `mind/summaries/<pasta>.md`); `load`, `save`, `search`, `goal.status` and `goal.archive` take `pasta`. With one goal it is implied; with several, a call without it is refused, naming them. A goal save cannot change its Pasta. `context.status` lists every goal under `goals` (`pasta`, `active`, `status`, `nextCycle`, `unsummarized`). Journal entries carry their goal (`- [ts] kind @pasta — …`, a `goal` column in the index) — still **one** journal, so learnings cross goals. An old `mind/Goal.md` (and its `Summary.md`) moves to `goals/` by itself; an index without the `goal` column is rebuilt from the journal. Files are written via temp file + atomic move.
* **MCP bridge (`system/mcp`)**: External [MCP](https://modelcontextprotocol.io) servers as capabilities. The owner lists servers in `data/mcp.json` (`MK8_MCP_CONFIG`) in the usual client shape — `{"mcpServers": {"<name>": {"command", "args", "env", "envFrom", "tools", "tags", "cwd", "disabled"}}}`; names are lowercase letters, digits, `-`, `_`. The bridge starts each server over stdio (on Windows a `.cmd` such as `npx` runs through `cmd /c`), completes the handshake, lists its tools (all pages) and registers each one as `mcp.<server>.<tool>` — type `tool`, the tool's own description (prefixed `[MCP <server>]`) and input schema, tags `mcp`, `mcp-<server>` plus the configured ones — then asks for a catalog refresh so running agents see them. `tools` restricts which tools are bridged. An invoke reaches the bridge as `message.mcp` and becomes `tools/call`; the text content is the result, `isError` becomes `capability.error`. **Isolation:** a server is a child process with a minimal environment — the OS basics a program needs (PATH, temp and profile folders) plus its `env` and the `envFrom` variables copied from Kiwi's environment; it never gets the kernel socket or the vault, and it only answers `ping` from the client side (no sampling, no roots). Its capabilities are not on any budget allow-list, so the steward needs the owner's approval to use one. A server that exits is unregistered and restarted up to `maxRestarts` (3) times; `system.mcp.status` shows each server's state, capabilities and last error. The assistant (no tag filter) and the planner (`mcp` tag) see the bridged tools.
* **Workspace per agent (`tools/filesystem`)**: Agents listed in the filesystem tool's `workspace.isolated` (Kiwi: the steward) never write the owner's `workspace/`. Their writes, appends, touches and deletes land in their own scratch, `scratch/<agent>/` (`MK8_SCRATCH_DIR`); their reads see that scratch over the owner's workspace (an append to an owner file first copies it into the scratch; an owner file cannot be deleted); scratch writes are not announced. The caller is the invoke's `onBehalfOf` — the workflow engine sets it to the DAG's submitter — or else its source. `op: pending` lists what waits in each scratch. **Merge:** `tool.workspace.promote {path, agent?, target?, overwrite?}` moves a scratch file into the workspace and announces it (`workspace.file.updated`); an existing file is never replaced without `overwrite` (which the steward's additive-only policy refuses). An isolated agent promotes only its own files and only from a DAG; the capability is off its budget allow-list, so that DAG needs the owner's approval. The assistant may promote when the owner asks directly (naming the agent). Because scratch writes are reversible, `tool.filesystem.op` is on the steward's allow-list and its tool tags.
* **Heartbeat (`system/heartbeat`)**: Periodic attention without a resident agent. Every `intervalSeconds` (900; `MK8_HEARTBEAT_SECONDS`) it asks `context.status` — no active goal, nothing happens; a goal's next cycle (`nextCycle`, from its goal file's `Próximo ciclo:` line, which the steward rewrites at the end of each cycle from the goal's Ritmo) not reached yet, nothing happens; a goal that names no newer time than the last cycle gets cycles `fallbackSeconds` (3600) apart — then `budget.authorize` one `cycle` for the target's subject — refused or unavailable, no cycle — and only then invokes the configured target (`agent.steward {action: cycle}`), which the kernel starts on demand like any capability call. With several goals (`status.goals`) the most overdue due one gets the cycle and its Pasta goes in the input (`pasta`); the fallback spacing is kept per goal. A cycle never overlaps the previous one. The target is configuration: the heartbeat knows nothing about the steward.
* **Dashboard (`system/dashboard`)**: Starts an HTTP server on `127.0.0.1:8080` (loopback only — it has no authentication; set `MK8_DASHBOARD_HOST=0.0.0.0` to deliberately expose it on the network). It serves an HTML interface and uses Server-Sent Events to show status updates, logs, blackboard entries, trace spans, and performance metrics. The kernel keeps `log.*` and `blackboard.write` to itself, so the Logs tab follows `logs/system.log` (its last 500 lines, then live; Boot and the kernel pass the folder as `MK8_LOGS_DIR`), and the Blackboard tab queries the board again on each `blackboard.updated.*`. It registers with `"observe": true`, so the kernel hands it a copy of all other traffic (invocations, results, agent status, workflows): the Overview and the Traces waterfall follow missions live, an agent's chat turn counts as a mission, and a delegated mission stays in its caller's trace.
* **Plugin Installer (`system/plugin-installer`)**: Provides the `tool.plugin.install` capability, transactionally. It validates the request (plugin name `^[a-z0-9][a-z0-9-]{1,48}$`, `javaFilePath` inside `workspace/`), writes the plugin into a staging directory next to its destination (`tools/_staging-<name>-<ts>/`, ignored by the kernel scan), builds it there and — for tools — runs a **smoke gate** on a real, isolated kernel (private socket via `MK8_SOCKET`): the tool must start and register its capability and, when `smokeTest` is given, answer it with a non-empty result. Only then is the installed version replaced: the old one is stopped (`system.plugin.stop`) and kept as `_backup-…` until the new one is in place, and restored if anything fails. The workspace source file is deleted only after success, and `system.catalog.refresh` makes the kernel pick the plugin up. Tools that need a vault secret can omit `smokeTest` (start-and-register check only); `skipSmokeTest` + `skipReason` dispenses the gate. **Regression suite:** each tool keeps the cases it passed in its own `regression.json` (`{"cases":[{"capability","input","contains"?}]}`; every passing `smokeTest` joins it, and a `smokeTest` may carry `contains` — strings the answer must have). Replacing an installed tool runs **all** its old cases plus the new one on the isolated kernel, refuses a version that drops a declared capability, refuses to skip an existing suite, and needs at least one case to run. **Proposals (D4):** `tool.plugin.propose` takes the same input for an installed plugin, runs the same build and gates, and keeps the change as `data/proposals/<id>/` (`diff.txt` — a unified diff —, `request.json`, `meta.json` with the installed version's hash) without installing anything; `tool.plugin.apply {proposalId}` installs it only if the installed version is still the one the proposal was made against, reruns the gates, keeps the replaced version in `previous/` and marks the proposal `applied` (or `failed`, the installed version unchanged). `tool.datetime` ships with a regression suite.
* **Telegram (`system/telegram`)**: The Telegram channel (Bot API, long-polling). Each chat is a session `tg-<chatId>`; the status message is edited into the answer, a typing indicator runs while the request does, files go as photos or documents, a captured secret's message is deleted. Access: `TELEGRAM_ALLOWED_USERS` (deny-by-default; a denied user receives their own id so the owner can add it; `*` opens the bot to anyone — not recommended, the agents can install plugins and read vault secrets). `system.telegram.send {message, sessionId?}` sends to one session or every conversation.
* **Vault (`system/vault`)**: Manages credentials. It stores and retrieves credentials from an AES-256-GCM encrypted file (`~/.kiwi/secrets.enc`). Requesters can invoke `secret.request` to prompt the user for input without exposing credentials to large language models.
* **Workflow Engine (`system/workflow`)**: Parses and executes Directed Acyclic Graphs (DAGs) of tasks. It supports parallel task execution, data binding of outputs to inputs, retries, and task-skipping policies. At submit it refuses a DAG naming a capability the kernel catalog does not list (`no provider for …`), before the budget spends anything. A task input may use `{{now}}` (dispatch time, to the minute). **Routines (Fase 15):** `system.workflow.routine.save {name, dag, at | everyHours}` keeps a named DAG that the engine itself runs on schedule — daily at `at` (HH:MM, local) or every `everyHours` (1–168; the first run at once) — with **no LLM per run**; `routine.list {owner?}` shows schedule, next run and the last run (status, workflow id, summary), `routine.run {name}` runs it now, `routine.delete {name}` removes it. Only the owner (the plugin that saved it) or a `routines.managers` entry (the assistant) may run or delete one. Each run passes the same gate as a submit, **as the owner** (its budget, allow-list and standing agreements; never an approval id) and is stored like any workflow; it is announced with `routine` and `owner` and an empty `originAgent`, so it wakes no agent, and it never counts as a pattern. `maxFailures` (3) failed or refused runs in a row suspend a routine; saving it again resumes it. A scheduler thread checks every `tickSeconds` (60); a run missed while Kiwi was off happens once, at the next tick. Routines live in `workflows.db` (`routines` table).
  * **Durable:** every workflow and task state is stored in SQLite (`data/workflows.db`, WAL; override with `MK8_WORKFLOW_DB`) before the task's invoke is sent. Finished workflows are kept for 7 days, so `system.workflow.status` answers across restarts. **One engine per database:** the store holds an OS lock on `workflows.db.lock`; a second engine on the same file is refused (a restart waits up to 10 s for the old process to exit). The OS frees the lock when the process dies, even on a kill, so a crash never leaves a stale lock.
  * **Recovery:** when the engine starts (or the kernel restarts it), `RUNNING` workflows resume. Finished tasks keep their outputs (re-written to the blackboard). A task that was in flight is sent again only if its capability is `idempotent` in the kernel catalog or the DAG set `onFailure: {"action":"retryTask"}`; otherwise it fails with `interrupted by workflow engine restart` — a mail is never sent twice.
  * **Late answers** (a `correlationId` that is not the task's current one) are ignored.
  * **Single voice:** the outcome (`workflow.dag.result|partial|error`) names the `originAgent` that submitted the DAG. The `assistant` reacts to its own workflows through `eventTriggers` and tells the user in the same conversation (so a follow-up question can use the result). The engine only writes to the chat itself when the submitter is not an agent (e.g. `dev/Dev.java`).
  * **Budget gate:** before accepting a DAG, the engine asks `budget.authorize` (when the catalog lists it) to spend one workflow and the DAG's task count for the submitter and to check its capabilities against the submitter's allow-list; a refusal reaches the caller as `capability.error` and nothing starts. A budget that cannot be asked refuses (fail closed).
  * **Single writer per resource:** a DAG's resources are its explicit `resources` plus task input fields named `path`, `file`, `filename`, `target` or `dest` (normalized: slashes, case, a leading `./` or `workspace/`). A DAG that needs a resource a RUNNING workflow holds is stored as `WAITING` (the caller is told it is queued) and starts, oldest first, when that one finishes or is cancelled — also after an engine restart. A file an agent names on its own, outside the DAG's inputs, is not covered: declare it in `resources`.
  * **Status:** `system.workflow.status {workflowId}` returns the workflow's status, submitter and each task's status and output (up to 2000 chars per task), so an on-demand agent that missed the `workflow.dag.*` event still learns the outcome.
  * **Patterns:** `system.workflow.patterns {originAgent?, minCount?}` lists the capability sequences (DAGs of 2+ tasks) that finished DONE at least `minCount` times (default 3) in the retained 7 days, most repeated first, with the submitters, workflow ids and the latest DAG as an example — the steward's cue to turn repeated work into one capability.
  * **Cancel:** `system.workflow.cancel {workflowId}` (or the `workflow.cancel` event) skips the unfinished tasks and publishes `workflow.dag.cancelled`.

## Agents

Agents are configured via `plugin.json` and driven by LLMs. They run using the shared `agent/Agent.java` runtime and are located in the `agents/` directory:

* **Assistant (`agents/assistant`)**: Serves as the default conversational agent. It manages conversations and delegates tasks to other agents. Every message takes one route (persona, "Where each message goes"): R0 conversation, R1 quick fact (a tool), R2 research or document, R3 multi-step task (planner → workflow), R4 capability (reuse, or create), R5 long-running work (the steward); between R3 and R5 it asks first; between R2 and R3, quick facts and then a file stay R2 (a plan only when the pieces are real work, or the user says "in parallel"). The routes name roles, never agents: each specialist is found by its catalog description (the goal keeper is the capability tagged `goal`). `tests/RoutingEval.java` measures the routes live on an isolated Kiwi, reading each route from the catalog tags and type of the first capability called.
* **Coder (`agents/coder`)**: Generates and reviews Java plugin code based on specifications.
* **Creator (`agents/creator`)**: Coordinates the generation, review, installation, and execution of new plugins.
* **Planner (`agents/planner`)**: Converts requests into Directed Acyclic Graphs (DAGs) representing sequential and parallel tasks.
* **Researcher (`agents/researcher`)**: Inspects topics by querying search, Wikipedia, and browser tools, returning findings.
* **Writer (`agents/writer`)**: Composes Markdown reports and articles using structural templates.
* **Steward (`agents/steward`, on-demand)**: Keeps the owner's long-term goals, each as a **work contract** — `goals/<Pasta>.md` with `Pasta`, `Prazo`, `Ritmo`, Entregáveis, Vigiar and dated Marcos — and a **workbench** in its draft (`scratch/steward/<Pasta>/`: `observacoes.csv`, one line per observation, and `entregavel.md`, the deliverable as it stands; "traga o entregável" promotes it). Its cycle works on the most urgent milestone first: update the deliverable, observe what Vigiar names once per Ritmo period, then research. A fixed lookup (a quote, a price, the weather) becomes a **routine** (`<Pasta>-<item>`, appending `{{now}};item;value;source` to `observacoes.csv`): from then on the cycle only evaluates what it collected; closing the goal deletes it. Evolution plan: [`docs/steward-trabalhos.md`](docs/steward-trabalhos.md). `agent.steward {action: set_goal|status|propose|reflect|cycle}` writes `Goal.md` and the journal, reports progress (and recalls a topic from the journal by search), asks the planner for a next-step plan, and condenses the journal into `Summary.md`. Every action starts from the same bounded read — goal, summary, the last 5 entries and a search — and reflects first when 10 or more entries are unsummarized, so what it sends to the LLM does not grow with the journal. Autonomy level **D3**: asked by the owner it only proposes; in its own `cycle` (started by the heartbeat while the goal is active) it may submit one small workflow of reversible capabilities, within its budget; an irreversible step it turns into an approval request and submits — unchanged, with the `approvalId` — only once the owner granted it (`approval.decided` trigger or the next cycle); anything else the engine refuses. It also creates **new capabilities**: when the planner or a blocked step shows a missing tool, or `system.workflow.patterns` shows the same sequence done 3+ times, it asks approval for an `agent.create` DAG with `grants` = the new name; after it runs, the new capability is in its allow-list and the next cycle uses it. **Improving an existing capability (D4)** takes two approvals: first an `agent.create {modify: true, type, name, spec}` DAG — the creator reads the installed version, generates the changed one and only *proposes* it (`tool.plugin.propose`, gated by the tool's regression suite) —, then a `tool.plugin.apply {proposalId}` DAG whose summary carries the diff; a failed apply leaves the installed version as it was and is journaled as a block. It then evaluates the result (`workflow.dag.*` triggers, silent, or `system.workflow.status` in the next cycle when it was not running) and journals it. It never speaks to the user and never flips its own on/off switch; the assistant voices its answers, pauses or resumes the goal on request, and runs any irreversible step only after the owner approves it.

The assistant reads `mind/` through `context_*` (see `agents/assistant/mind.md`): at the start of each conversation `context_status` tells it whether guided setup is still needed (User profile + ratified Soul) and hands over the owner's preferences; it answers identity questions from the Soul, records durable preferences in `User.md`, and routes goals to the steward. Design and roadmap: [`docs/steward-design.md`](docs/steward-design.md).

## Tools

Tools are plugins that run on-demand to provide specific capabilities. They compile and execute when their trigger events are received:

* **Browser (`tools/browser`)**: Performs browser automation to extract page text and data.
* **Crypto Quote (`tools/crypto-quote-tool`)**: Retrieves market pricing for cryptocurrencies.
* **DateTime (`tools/datetime`)**: Returns the ISO-8601 date and time for a given timezone.
* **Email Sender (`tools/email-sender-tool`)**: Sends an email via SMTP to one recipient, optionally attaching a file from `workspace/`; the sender address and app password come from the vault.
* **Filesystem (`tools/filesystem`)**: Performs file operations (read, write, append, list, exists, touch, delete). One path, one place: a relative path is the `workspace/` for every op, so what an agent writes it reads back with the same path. The MK8 repository is read-only with the `mk8/` prefix (`mk8/kernel/KernelEvent.java`, `mk8/projects/Kiwi/agents/writer/templates/…`); runtime state (`mind/`, `data/` except proposals, `logs/`, `scratch/`, `.git`, `.env`) stays unreadable. A not-found error names where it looked and hints at the prefix.
* **RSS News (`tools/rss-news-tool`)**: Parses RSS feeds to extract headlines and content. A feed whose newest item is over 7 days old is reported `stale` (some big outlets froze theirs — CNN's stopped in 2023), so agents turn to the news search instead of presenting old items as the latest news.
* **Search (`tools/search`)**: Queries search engines via API to find web pages.
* **Weather (`tools/weather-tool`)**: Retrieves forecasts from the Open-Meteo API.
* **Wikipedia (`tools/wikipedia`)**: Queries the Wikipedia search API and extracts summaries.

## Operational Guide

### Requirements

* Java 21 or higher
* JBang installation
* OpenRouter API key configured in the environment (`OPENROUTER_API_KEY`) — the agents use `"provider": "openrouter"`; any agent can switch to another OpenAI-compatible provider (`openai`, `anthropic`, `gemini`, `nvidia`, `groq`, `mistral`, `deepseek`, `ollama`) or add `llm.fallbacks`, tried in order when one fails (a failed provider is skipped for 60 s; a fallback whose key is not set is left out)
* Brave API key (`BRAVE_API_KEY`, environment or vault) for web search
* Telegram Token (`TELEGRAM_BOT_TOKEN`) for Telegram bot functionality (optional), plus `TELEGRAM_ALLOWED_USERS` with your Telegram user id

### Booting the System

To start the system with the interactive terminal console:
```bash
jbang Start.java
```

To start the system in headless mode (no console UI, remains active until stopped):
```bash
jbang Boot.java --dev
```

To clear logs before starting:
```bash
jbang Start.java --clean
```

To delete session databases before starting:
```bash
jbang Start.java --reset-memory
```

### Boot behaviour

* **One instance per socket.** If a live kernel already listens on the socket, `Boot` exits with code 1 ("run `dev/Stop.java` first"). A socket file left behind by a crash is removed and the boot continues.
* **Socket and ports.** The socket follows `MK8_SOCKET` (default `/tmp/mk8/kernel.sock`); every component inherits it. The dashboard listens on `127.0.0.1:8080`; override with `MK8_DASHBOARD_PORT` (and `MK8_DASHBOARD_HOST`).
* **Reliable start.** Each tier's entry scripts are pre-compiled one at a time (output in `logs/prebuild.log`) before the tier starts, plugins are launched at least 750 ms apart, and a plugin that dies within a few seconds of starting is relaunched (one at a time) up to twice — concurrent `jbang` runs can collide on JBang's cache, notably on Windows.
* **Scan rules.** Both the kernel catalog and Boot's launch list skip `workspace/`, `data/`, `logs/` and any folder starting with `.` or `_` (e.g. the installer's `_staging-…`/`_backup-…`), so agent drafts and leftovers of an interrupted install are never loaded.
* **Supervision.** `Boot` only ends when the kernel dies (exit 1) or, in interactive mode, when the Console exits (exit 0). Other plugins that crash are restarted by the kernel's `PluginInterceptor`.
* **Shutdown.** Plugins are stopped first, then the kernel — each with its whole process tree (no orphaned JVMs), politely and then forcibly after a grace period — and the socket is removed.

### Stopping the System

To stop active processes and delete the kernel socket file:
```bash
jbang dev/Stop.java
```

`Boot` records its pid next to the socket (`<socket>.pid`); `Stop` ends that process with its whole tree (kernel, plugins, on-demand children) — only the system on this `MK8_SOCKET`, on any OS. Without a pid file it falls back to matching command lines (not available on Windows). The socket is removed only when no kernel listens on it any more.

## Diagnostics and Testing

* **Health Status**: To verify environment variables, socket connectivity, live registered capabilities, and workspace contents:
  ```bash
  jbang dev/Health.java
  ```

* **Transient Prompts**: To send a message to the assistant and print the response from the command line:
  ```bash
  jbang dev/Dev.java --prompt "message"
  ```

* **Direct Capability Invocation**: To execute a capability without using an agent:
  ```bash
  jbang dev/Dev.java --invoke <capability_name> '<input_json>'
  ```
  Example:
  ```bash
  jbang dev/Dev.java --invoke tool.weather.get '{"city":"London"}'
  ```

* **Capability Verification**: To test if a capability is registered:
  ```bash
  jbang dev/Dev.java --assert-capability <capability_name>
  ```
