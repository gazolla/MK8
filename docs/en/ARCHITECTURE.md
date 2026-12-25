# System Architecture

This document describes the architecture of the MK8 MicroKernel — its layers, components, responsibilities, and how they interact.

---

## The Central Idea

MK8 follows a **hub-and-spoke architecture**: the Kernel is the hub, and every plugin is a spoke. Nothing talks to anything else directly — all communication passes through the center.

```
Plugin A ───┐
Plugin B ────── KERNEL ──── Plugin D
Plugin C ───┘
```

The Kernel is intentionally dumb: it does not know what a capability is, what an agent does, or what any plugin contains. All intelligence lives in the interceptors and plugins.

---

## The Three Layers

The system is organized in three stacked layers, each built on top of the previous one:

```
┌──────────────────────────────────────────────────────────┐
│  LAYER 3 — PLUGINS                                       │
│  Independent OS processes with business logic.           │
│  Tools, agents, and UI plugins.                          │
├──────────────────────────────────────────────────────────┤
│  LAYER 2 — INTERCEPTORS                                  │
│  The intelligence pipeline: caching, capability          │
│  routing, bidding auctions, and process lifecycle.       │
├──────────────────────────────────────────────────────────┤
│  LAYER 1 — KERNEL                                        │
│  Pure event bus. Accepts UDS connections, reads          │
│  length-prefixed frames, routes by event type.           │
└──────────────────────────────────────────────────────────┘
```

**Layer 1** does not know what a capability is. It only routes events by type.  
**Layer 2** does not write to disk or manage processes directly. It only decides what to do with each event.  
**Layer 3** does not know how routing works. It only publishes and consumes events.

---

## Layer 1 — The Kernel

The Kernel is a **UDS server with a routing table**. Its logic fits in three steps:

```
1. Accept connection → create a Connection (reader thread + writeQueue + writer thread)
2. Read frame        → run the interceptor chain
3. Nothing consumed? → broadcast to all subscribers of that event type
```

Internally it maintains four routing tables:

```
exactRoutes    →  "data.item"   →  [consumer-1, consumer-2]
prefixRoutes   →  "logs."       →  [logger]
byPluginId     →  "word-count"  →  Connection
pendingRoutes  →  "corrId-abc"  →  "demo-runner"
```

### Key Classes in Layer 1

#### `Kernel`
The UDS server and connection manager. Accepts plugin connections, runs the interceptor chain for every incoming event, and broadcasts unhandled events to subscribers. Loads interceptors dynamically at boot from positional CLI arguments by class name — no registration or configuration required.

**Routing tables:**
- `exactRoutes` — maps event type strings to lists of `Connection` objects.
- `prefixRoutes` — `CopyOnWriteArrayList<PrefixRoute>` for wildcard prefix subscriptions (e.g. `logs.*`).
- `byPluginId` — maps plugin ID strings to their active `Connection`.
- `pendingRoutes` — maps `correlationId` to the source plugin ID for async reply routing.

**Key methods:**
- `start(interceptors)` — claims the socket path (`KernelSocket.claim`: refuses with `IllegalStateException` if a live kernel already listens there, removes a stale file left by a crash), binds it and enters the accept loop. `main` turns the refusal into exit code 1.
- `handleClient(channel)` — one virtual thread per plugin; reads frames, enforces `event.source()` from the connection's authenticated `pluginId`, and calls `route()`.
- `register(event, channel)` — validates `pluginId` (rejecting `"kernel"`, path characters, and empty IDs; optionally `--strict-ids` / `MK8_KERNEL_TOKEN`), creates a `Connection`, and registers routes.
- `unregister(connection)` — removes all routes for a dropped connection and announces `system.plugin.disconnected` through the normal routing path (naming no listener), letting any interceptor react to the loss. Uses `byPluginId.remove(id, conn)`: if the plugin already reconnected under the same id, the new connection stays routable and the stale drop is **not** announced (it would otherwise trigger a spurious auto-restart).
- `route(event, json, source)` — forwards non-private events (`--private-prefixes`, default `secret.`) to observers, runs the interceptor chain (containing command/control exceptions), then broadcasts if not consumed.
- `findProjectRoot()` — walks up from `user.dir` looking for a folder named `kernel` or a file named `Start.java` to locate the project root.

#### `Connection`
Manages a single plugin's socket channel and outbound write queue. One `Connection` is created per accepted UDS client.

- `pluginId` — the plugin's declared ID.
- `channel` — the `SocketChannel` to the plugin process.
- `writeQueue` — a bounded `ArrayBlockingQueue<byte[]>` (`-Dmk8.maxWriteQueue`, default `4096`) acting as a FIFO outbound buffer; slow consumers that overflow it are disconnected cleanly.
- **Writer thread** — a dedicated **platform** thread (`writer-<pluginId>`) that blocks on `writeQueue.take()` and writes each byte frame to the socket. Started in the constructor; not started for the synthetic `KERNEL_SOURCE` connection. Not virtual on purpose: with the connection's reader also virtual, a socket waited on by two virtual threads at once can lose the writer's wake-up on Windows (a JDK wepoll issue), and that client stops receiving for good; `KernelTests` "big frames keep flowing" covers it.
- **`POISON` sentinel** — a static `byte[0]` constant. `shutdown()` enqueues it; when the writer thread dequeues it, it exits cleanly. Called by `unregister()` after all queued frames have been delivered.

#### `PrefixRoute`
A lightweight record pairing a prefix string with its target `Connection`. During broadcast, the Kernel iterates `prefixRoutes` and enqueues events whose `type` starts with the stored prefix.

#### `KernelConfig`
A record `(Path scanRoot, Path logsOverride, Set<String> scanExclude)` resolved at boot and passed to interceptor constructors. `scanRoot` is the project root for `plugin.json` discovery; `logsOverride` is an optional explicit log directory; `scanExclude` holds the directory names given with `--scan-exclude=a,b` (a two-argument constructor keeps it empty).

#### `KernelBus` / `KernelBusImpl`
The interface interceptors use to inject events back into the Kernel without accessing it directly:

```java
bus.route(event)                         // re-enters the full pipeline
bus.sendTo(pluginId, json)               // direct delivery, bypasses routing
bus.addPendingRoute(corrId, pluginId)    // register who is waiting for this reply
bus.removePendingRoute(corrId)           // retrieve and clean up
```

#### `KernelSocket`
The single rule for the socket path and its state, shared by the kernel, the SDK (`KernelEvent` includes it), every launcher (via `BootHelper`) and the platform launcher (`launcher/`). Dependency-free.

- **`PATH`** — `-Dmk8.socket`, then the environment variable `MK8_SOCKET`, then `/tmp/mk8/kernel.sock`. The environment variable is inherited by child processes, so a kernel started on a private socket hands it to every plugin it (or its launcher) starts.
- **`isAlive(path)`** — tells a kernel that accepts connections from a stale socket file.
- **`claim(path)`** — refuses a live kernel, removes a stale file. Every starter calls it before launching a kernel.
- **`awaitAlive(path, timeout)`** — waits until a kernel accepts connections.
- **`pidFile(path)`** — `<socket>.pid`, where a launcher records its own pid so a stop tool ends exactly the system on that socket (Kiwi's `Boot` / `jbang mk8 stop`); without it (or with Boot already dead) `Stop` matches Kiwi entry points in command lines, which on Windows it reads from WMI because the JDK cannot.

#### `ProcessTree`
Stops a process **with its descendants**: polite `destroy()` on the whole tree, a grace period, then `destroyForcibly()` on survivors. Launch commands go through a shim (`jbang`, or `jbang.cmd` → `cmd.exe` on Windows) that starts the real JVM as a child; stopping only the shim would orphan the JVM. Used by the `PluginInterceptor` (idle stop, `system.plugin.stop`, restart), the Kiwi `Boot` and every project launcher. On Windows `destroy()` is already forcible.

#### `KernelEvent`
The universal event envelope — an immutable Java record shared by all components. Defines the frame protocol, factory methods, and logging infrastructure.

- **Frame protocol** — `readFrame()` / `writeFrame()`: 4-byte big-endian length header followed by UTF-8 JSON payload. `readFrame()` rejects negative lengths or lengths above `MAX_FRAME_BYTES` (64 MB, `-Dmk8.maxFrameBytes`) with an `IOException`, which drops the offending connection.
- **Factory methods** — `of()`, `withCorrelation()`, `reply()` for constructing common event patterns.
- **`DEFAULT_SOCKET`** — `KernelSocket.PATH`; plugins connect there unless told otherwise.
- **`TimestampPrintStream`** — inner class that decorates `System.out` and `System.err` to prepend `[yyyy-MM-dd HH:mm:ss.SSS]` to every output line. Installed via `initLogging()`, guarded by a system property so it is safe to call multiple times.
- **`CURRENT_TRACE_ID` / `CURRENT_SPAN_ID`** — `ThreadLocal<String>` values set by `PluginBase` on every virtual thread dispatching an incoming event, and cleared after the handler returns.

#### `EventInterceptor`
The interface all interceptors implement:

```java
boolean intercept(KernelEvent event, String json) throws Exception;
default boolean handles(String eventType) { return true; }
default Set<String> publishes()  { return Set.of(); }
default Set<String> subscribes() { return Set.of(); }
```

Return `true` to consume the event (chain stops, no broadcast). Return `false` for side-effects only (chain continues, broadcast proceeds).

#### `InterceptorLifecycle`
Optional interface for interceptors that need to start background work after construction:

```java
interface InterceptorLifecycle {
    void onStart(); // called by Kernel immediately after instantiation
}
```

Events an interceptor publishes on the bus from `onStart()` are kept and delivered, in order, once every interceptor has started.

---

## Layer 2 — The Interceptors

Seven interceptors are built in (each project's launcher names the ones it loads; Kiwi loads all seven, with `SecurityInterceptor` first). `AccessInterceptor` is not among `Kernel.java`'s own sources: the launcher compiles it in (`jbang --sources`), the way any project adds an interceptor of its own. Each has a single responsibility:

```
Incoming event
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ SecurityInterceptor (optional / enabled in Kiwi)                     │
│ "Is the authenticated caller allowed to invoke this capability?"     │
│   Denied / outside ACL or internal=true → capability.error STOP      │
│   Allowed                               → CONTINUE (false)           │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ AccessInterceptor (optional / inert without an accessPolicy plugin)  │
│ "May this conversation call this guarded capability?"                │
│   guarded + session + policy says no   → capability.error STOP      │
│   session revoked by the policy        → capability.error STOP      │
│   access.policy not from the provider  → dropped STOP               │
│   invoke in a session the policy knows → stamped with "principal",  │
│     (a person in a group: reduced to the group's area)              │
│                                          re-routed once  STOP       │
│   otherwise                            → CONTINUE (false)           │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ IdempotencyInterceptor                                               │
│ "Have I seen this correlationId before?"                             │
│   Yes, result in cache     → serve instantly and STOP  (true)       │
│   Yes, currently in-flight → collapse and STOP         (true)       │
│   No                       → register in-flight, CONTINUE (false)   │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ CapabilityInterceptor                                                │
│ "Is anyone registered for this capability?"                          │
│   1 provider    → route directly and STOP              (true)       │
│   N providers   → run auction → route winner and STOP  (true)       │
│   0 providers   → check catalog → spawn or error STOP  (true)       │
│   not an invoke → update registry and CONTINUE         (false)      │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ PluginInterceptor                                                    │
│ "Is this a lifecycle event?"                                         │
│ system.plugin.spawn         → spawn process and STOP    (true)       │
│ system.plugin.usage         → update timestamp CONTINUE  (false)     │
│ system.plugin.list.req      → reply with list and STOP   (true)      │
│ system.catalog.refresh      → re-scan disk and CONTINUE  (false)     │
│ plugin.ready                → bind pid for supervision   (false)     │
│ system.plugin.disconnected  → auto-restart if crashed    (false)     │
│ system.plugin.restart.req   → restart + reply and STOP   (true)      │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ BlackboardInterceptor                                                │
│ "Is this a blackboard.* operation?"                                  │
│ blackboard.read   → reply read.result and STOP    (true)             │
│ blackboard.write  → store + notify updated.* STOP  (true)            │
│ blackboard.query  → reply query.result and STOP    (true)            │
│ blackboard.purge  → purge scope and STOP           (true)            │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ LogInterceptor                                                       │
│ "Is this a log.* event?"                                             │
│ log.<level>       → append to logs/system.log, STOP   (true)         │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
Broadcast to all subscribers
```

Their event types are disjoint, so the relative order in the chain does not
matter — each interceptor's `handles()` filters to its own events. The blackboard
and the log sit last only by convention.

### `IdempotencyInterceptor`

Sits at position 0 in the chain. Eliminates redundant processing with three mechanisms:

- **Sliding-window cache** — stores `capability.result` events by idempotency key. Results expire after a TTL (5 minutes, or the capability's `idempotentTtlSeconds`) managed by a daemon scheduler. `capability.error` events are delivered to every waiting caller but **not cached**, so a retry gets a fresh attempt.
- **Single-flight collapsing** — if an identical request arrives while the first is still in-flight, the duplicate is added to the in-flight callers list. When the single result arrives, all callers receive it simultaneously.
- **In-flight expiry** — if no outcome arrives within the in-flight timeout (default 600 s, `-Dmk8.idempotency.inFlightSeconds`), every waiting caller receives a `capability.error` and the key is released. A crashed provider can no longer leave a request collapsed forever.

**Idempotency key** — decided in the kernel, with no protocol change:

- by default the `correlationId` (a retry of the same request); callers use a fresh one for every logically distinct request;
- for capabilities whose `plugin.json` declares `"idempotent": true`, the request itself: `"cap:" + sha256(name + "|" + canonical JSON of input)` (object keys sorted at every level). Equal calls from different callers — different `correlationId`s — then share one execution and one cached result.

The interceptor learns which capabilities are idempotent from `system.catalog.entry` / `system.catalog.ready`, keeping its own `CatalogView` (the same staged-then-swapped helper the `CapabilityInterceptor` uses — the two interceptors share the helper, not each other). Every waiter receives the outcome re-stamped with **its own** `correlationId` (`KernelEvent.withCorrelationId`).

Uses `inFlight.compute(key, ...)` to atomically close the race window between a cache miss and an in-flight registration — no explicit locks; taking the flight and caching its result is one atomic step too.

### `CapabilityInterceptor`

Sits at position 1. Maintains the live capability registry and coordinates routing:

- **`registrations`** — `ConcurrentHashMap<String, CopyOnWriteArrayList<Registration>>`: maps capability names to live provider registrations. A `Registration` holds `pluginId`, `triggerEvent` (null for agents — the invoke then goes to `message.<pluginId>`), `bidWeight`, and the registration payload itself as its `contract`.
- **`builtins`** — `Map<String, BuiltInHandler>`: built-in capability handlers resolved before the live registry. Currently contains `"system.capability.list"` → `buildCapabilityList()`: one item per provider with `capability`, `provider`, `bidWeight`, `live` and — from the scanned catalog — the capability's public contract `type` (tool/agent/system), `description`, `inputSchema`, `tags`, `internal`, `idempotent`. A capability no scanned `plugin.json` declares — registered at runtime, e.g. bridged from an external tool server — is described by its own registration (`type`, `description`, `inputSchema`, `tags`, `internal`); a declared contract is never overridden by a registration. It is how agents and observers discover capabilities; nobody else reads `plugin.json` files.
- **`pendingInvokes`** — queues `capability.invoke` events while an on-demand plugin is starting up. Drained when the plugin registers. A queued invoke never waits forever: it fails with `capability.error` when the provider reports `system.plugin.died` before registering (spawn failure, early exit), or after the on-demand timeout (default 120 s, `-Dmk8.onDemandTimeoutSeconds`).
- **`localCatalog`** — local copy of the `PluginInterceptor` catalog. `system.catalog.entry` events fill a staging map that is swapped in on `system.catalog.ready`, so a refresh never exposes a half-built catalog and removed plugins disappear. Zero direct coupling to `PluginInterceptor`.
- **`auctions`** — tracks in-flight bidding auctions. Resolved after a 500ms window or when all candidates have bid.
- **`catalogReady`** — a `CompletableFuture<Void>` completed on `system.catalog.ready`. Used to wait briefly before declaring a capability unavailable.

Routing decision for `capability.invoke`:
1. Check `builtins` — handle internally if matched.
2. Check `registrations` — route directly (1 provider) or start auction (N providers).
3. Check `localCatalog` — queue for on-demand spawn, forward persistent trigger, or publish error.

The invoke reaches the provider as its `triggerEvent` (or `message.<id>`) with the same payload and `correlationId`, and with the **caller kept as `source`** — so a provider knows who asked (the workflow engine uses it to know which agent must report a DAG's outcome). Routing itself never depends on `source`.

#### `capability.query`

`handleQuery(event)` handles `capability.query` events. The payload is treated as a raw capability name. Returns a `capability.query.result` event with `{"capability": "<name>", "providers": ["id1", ...]}` — the list of currently registered provider plugin IDs.

### `PluginInterceptor`

Sits at position 2. Single source of truth for plugin discovery and process lifecycle:

- **`byCapName`** / **`byPluginId`** — indexes built into fresh maps during each directory scan and swapped in at the end (no half-cleared window). A capability may list several providers; `system.plugin.spawn` starts **every** on-demand provider of the capability so they can compete in an auction. A failed spawn publishes `system.plugin.died` with a `reason`.
- **`managed`** — `Map<String, ManagedProcess>`: tracks running child processes with their PID and `Process` handle.
- **`lastUsed`** — `Map<String, Long>`: timestamps updated on every `system.plugin.usage` event.
- **`spawning`** — `ConcurrentHashMap.newKeySet()`: guards against concurrent double-spawn of the same plugin. `spawning.add(pluginId)` is atomic; the entry is always removed in a `finally` block.
- **Scheduler** — daemon `ScheduledExecutorService` running `checkIdlePlugins()` every 60 seconds.

On `onStart()`, launches the initial catalog scan in a virtual thread. The scan walks the project tree (`findPluginFiles`) and never enters the `kernel/` directory, directories whose name starts with `.` or `_` (VCS, IDE, an installer's `_staging-*` / `_backup-*` copies) or the `--scan-exclude` names — generic rules only, no project layout is known to the kernel. It parses every `plugin.json`, publishes `system.catalog.entry` for each capability, registers `system.plugin.list` and `system.plugin.restart` as routable capabilities, and publishes `system.catalog.ready` on completion.

**Supervision (folded-in crash recovery).** The PluginInterceptor also owns plugin *resilience*, since it already owns process lifecycle:

- **`launchables`** — recorded during the scan for *every* `plugin.json` with a launch block, independent of capabilities, so even capability-less plugins are revivable.
- **`supervised`** — per-plugin state (pid learned from `plugin.ready`, restart count, last-restart timestamp, an intentional-stop flag).
- **Crash detection** — the Kernel emits `system.plugin.disconnected` whenever a connection drops (see Layer 1). The PluginInterceptor reacts: an intentional stop (idle reap / manual restart) is ignored; an unexpected drop of a `persistent` launchable triggers recovery.
- **Restart policy** — exponential backoff (`1s, 2s, 4s…`), capped at 3 restarts per 60s; exceeding the cap publishes `system.plugin.crashed` and gives up. On-demand plugins are never auto-restarted. A plugin opts out with `"lifecycle": { "restart": "never" }`.
- **Manual control** — the built-in `system.plugin.restart` capability (`{id}`, top level or in `input`) kills and respawns a named plugin on request; `system.plugin.list` reports each plugin's pid, liveness, and restart count; the `system.plugin.stop {pluginId}` event stops any plugin — spawned on demand or launched by a boot script (known by the pid from `plugin.ready`) — suppresses its auto-restart and publishes `system.plugin.stopped`. Processes are stopped as a tree (descendants first), so the JVM behind a `jbang.cmd` shell on Windows is not orphaned.

The Kernel and the PluginInterceptor stay fully decoupled: the Kernel only *announces* `system.plugin.disconnected` through the normal routing path, naming no listener; the PluginInterceptor subscribes like any other consumer.

### `BlackboardInterceptor`

A shared in-memory key-value store for inter-agent context passing — a "whiteboard" that plugins, which otherwise never talk to each other, use to leave facts for one another (conversation context, research caches, workflow flags). Because it lives inside the kernel, reads and writes resolve in-memory with zero extra network hops: the reply goes straight back to the requester via `bus.sendTo`, correlated by the original `correlationId` (preserved by `KernelEvent.reply`).

- **`store`** — `ConcurrentSkipListMap<String, Entry>` keyed by `"<scope>:<scopeId>:<key>"`. An `Entry` carries `value`, `author`, `tags`, `version`, `ttlSeconds`, and `created/updated` timestamps.
- **Scopes** — `session` (scopeId = sessionId), `workflow` (scopeId = workflowId), `global` (scopeId = null) bound the reach of each entry.
- **Optimistic locking** — an optional `expectedVersion` field. The check-and-set + version bump runs inside `store.compute()` so it is atomic under concurrent writers. A mismatch replies `blackboard.write.conflict`; a success (when `expectedVersion >= 0`) replies `blackboard.write.ok`.
- **TTL** — entries with `ttl > 0` expire after `ttl` seconds; a daemon cleaner sweeps every 60s.
- **Reactive notifications** — every write publishes `blackboard.updated.{scope}.{key}` via `bus.route()` for any prefix subscriber (e.g. a dashboard).

Events handled (all consumed — `intercept()` returns `true`): `blackboard.read` → `blackboard.read.result`, `blackboard.query` → `blackboard.query.result`, `blackboard.write` (store + notify), `blackboard.purge` (delete a scope). It needs no `pendingRoutes`: the direct `sendTo` reply makes return-routing unnecessary.

### `LogInterceptor`

A consolidated, asynchronous log sink. Plugins that use the `Log` API publish `log.{level}`
events; the interceptor appends them to one `logs/system.log`, giving a single chronological
view across every process. It never blocks routing: `intercept()` only enqueues a formatted line
on a bounded queue (8,192 lines) and a daemon thread writes the file; under a log storm new
lines are dropped and counted. Log events are consumed, never broadcast. Opt-in: active only
when named on the kernel command line.

### `AuditInterceptor` (optional)

A local audit trail that no default stack loads: an application adds it through its `app.json` or the
environment ([how](CREATE_INTERCEPTOR.md#loading-it-without-editing-the-platform)). It observes every
event that reaches it, consumes none, and writes one JSON object per line to `<logs>/audit.jsonl`
(`MK8_AUDIT_FILE` moves it). Payloads of `secret.*` events are left out, and fields whose names look like
a password, token or key are masked. Its queue (16,384 records) is never dropped: when the disk cannot
keep up, routing waits. Put it before `SecurityInterceptor` to record denied calls too.

### `SkillScopeInterceptor` (optional)

Tells which mission of which agent each capability call belongs to, asking nothing of the agent, and holds
a mission that received a **skill** (a procedure with the only tools it may use) to those tools. No
default stack loads it: an application declares it in its `app.json`, right after `AccessInterceptor`:

```json
{
  "kernel": {
    "extraSources": ["interceptors/skill/SkillScopeInterceptor.java"],
    "interceptors": ["after:AccessInterceptor:SkillScopeInterceptor"]
  }
}
```

**With no skill provider installed it only observes.** It knows no plugin by name; a provider (the
`skill-library` of mk8-plugins) follows this contract:

| Where | What |
|---|---|
| `plugin.json` | `"skillProvider": true`, and `"deliversSkill": true` on the capability agents ask. Two providers: neither is believed |
| Request | The kernel adds `"scopeGuard": true` to its payload when it knows the mission, and removes one sent by a caller. No mark, no skill |
| Answer | `result.skill: {id, version, sha256, allow: [{capability, pins?}]}`: from then on the mission calls only what `allow` lists. `pins` ties an input field to a value, or to what it starts with when it ends in `*` |
| Event `skill.changed` | `{id, version, status}`: with `suspended`, the missions using it call nothing more |

A refused call gets `capability.error` and never reaches the tool. A skill that arrives late (more than
`MK8_SKILL_SCOPE_DELIVERY_SECONDS`, default 9), unreadable or from another plugin is not delivered, and does
not limit. An agent may write a skill (the `skill-writer` of
mk8-plugins), but it waits as a candidate that nobody receives. The `skill-guard` of mk8-plugins has it tried by the
`tool-skill-trial`, on an isolated kernel and by this interceptor's own rule, and asks the owner before it is used. It also
reads `skill.mission.finished`: a skill that goes wrong in use is suspended.

An agent repeats the `traceId` it received in every call it makes, so its name and that `traceId` point
to the request it is working on (or, for a `chat.prompt`, to the conversation turn). When the agent
answers, the kernel publishes `skill.mission.finished`, with names and ids only, never an input, an
answer or a session:

| Field | Meaning |
|---|---|
| `agent`, `traceId` | Who worked, and the trace it carried |
| `mission` | The request's `correlationId`, or `turn:<traceId>` for a conversation turn (`turn` is then `true`) |
| `outcome` | `ok`, `error`, or `expired` when no answer was seen within `MK8_SKILL_SCOPE_TTL_SECONDS` (default 3600) |
| `calls` | The calls made: `[{capability, correlationId}]` |
| `skill`, `refused` | Only when a skill was delivered: which one (`id`, `version`, `sha256`), and the capabilities refused |
| `ambiguous` | Calls that could not be told apart, attributed to no mission |

**Limits.** Two missions of the same agent at once in the same trace cannot be told apart: their calls are
counted as `ambiguous`, and both are held to the skill of whichever has one. A call with no `traceId` cannot
be attributed, and is reported once per agent in the kernel's log; it is refused while a skill limits that
agent. The limit is on the tool and its pinned fields, not on whether the request makes sense. `jbang tests/SkillScopeTests.java` checks all this against a real system.

---

## Layer 3 — The Plugins

Every plugin is an independent JVM process. Agents are the exception in code only: they have no Java file of their own and run on the shared runtime `agent/` (see the [Plugin Manual](PLUGIN_MANUAL.md#13-tutorial-an-agent-step-by-step-summarizer)). All plugins built with `PluginBase` share the same three-method skeleton:

```java
main()  →  new Plugin().start()  →  PluginBase.run("plugin.json", socket, this::handle)
```

`PluginBase.run()` handles the entire connection lifecycle: opens the UDS socket, sends `plugin.register` (with the current PID injected by `PluginBoot`), sends `plugin.ready`, reads incoming frames, and dispatches each one to the handler in a dedicated virtual thread. The overload `run(config, socket, handler, onConnected)` also calls `onConnected(out)` once, on its own virtual thread, right after registration — the place for start-up work that talks to the kernel (the dashboard's first catalog query, the workflow engine's recovery).

### `PluginBoot`

Package-private companion class defined inside `PluginBase.java`. Handles the low-level boot sequence:

1. Opens a `SocketChannel` to the UDS path.
2. Reads the current PID via `ProcessHandle.current().pid()` and injects it into the config JSON.
3. Writes a `plugin.register` frame carrying the full `plugin.json` content (including `pid`).
4. Writes a `plugin.ready` frame with `{id, pid}`.
5. Delegates to the `PluginLogic` lambda — the event loop from `PluginBase.run()`.

### `PluginBase`

Public static utility class providing the connection framework for all plugins:

- **`run(configPath, socketPath, handler)`** — the single entry point. Loads `PluginConfig`, calls `PluginBoot.connectAndRun()`, registers capabilities, and starts the event loop.
- **`registerCapabilities(config, out)`** — publishes `capability.register` events for each capability declared in `plugin.json`.
- **`handleBidAuto(config, event, out)`** — automatically intercepts `capability.bid.request` events and replies with the configured `bidWeight` — no boilerplate required in plugin logic.
- **`publish(event, out)`** — thread-safe publish: `synchronized(out)` ensures concurrent virtual threads cannot interleave partial frames.
- **`publishSafe(event, out)`** — same as `publish()` but swallows exceptions; used in fire-and-forget telemetry paths.

### `PluginConfig`

Typed accessor for `plugin.json` fields. Loaded once at plugin startup via `PluginConfig.load("plugin.json")`. Provides `id()`, `llmModel()`, `llmBaseUrl()`, `llmApiKeyEnv()`, `llmMaxTokens()`, `llmTemperature()`, `thinkingBackground()`, `capabilities()`, and `raw()`.

### Plugin Profiles

Three distinct plugin profiles exist in the codebase:

| Profile | Delivery mechanism | Responds with |
|---|---|---|
| **Tool** | `triggerEvent` subscription | `capability.result` / `capability.error` |
| **Agent** | `message.<id>` direct frame | `capability.result` / `capability.error` |
| **System** | broadcast subscription (and `triggerEvent` for any capability it offers) | domain events; `capability.result` / `capability.error` for its capabilities |

---

## Decoupling Rules

Every component depends only on the **protocol** (`KernelEvent` + length-prefixed frames, shipped as the plugin SDK `KernelEvent`/`PluginBase`/`PluginConfig`/`Log`) and on **contracts** (capability names and event types, always exchanged through the kernel). Concretely:

| Rule | How it is enforced |
|---|---|
| The kernel knows no plugin and no project | No plugin id, project name or plugin-defined event appears in `kernel/`; the kernel does not even compile the plugin SDK `PluginBase`/`PluginConfig`. It only reacts to kernel-owned events (`system.*`, `capability.*`, `plugin.register/ready`). |
| No plugin includes another plugin's code | `//SOURCES` point only at the SDK, the shared runtime `agent/`, or a project helper (`projects/<App>/helpers/`). |
| No plugin reads another plugin's files | Capabilities are discovered through `system.capability.list`, never by walking `plugin.json` files. |
| No plugin controls another plugin's process | Stopping/restarting goes through `system.plugin.stop` / `system.plugin.restart`; only the `PluginInterceptor` touches processes. |
| Side effects are announced, not inferred | A plugin that produces a file publishes `workspace.file.updated`; consumers never watch a folder to guess what another plugin did. |
| Catalog changes are kernel events | Installers publish `system.catalog.refresh`; consumers react to `system.catalog.ready`. |

`tests/KernelTests.java` and `tests/AgentTests.java` cover the catalog contract, `system.plugin.stop` and the agent's catalog-based tool discovery.

---

## How the Layers Communicate

The only currency exchanged between all layers is `KernelEvent`. No method calls cross layer boundaries. No objects are shared between OS processes.

```
Plugin  ──[KernelEvent over UDS]──►  Kernel  ──[KernelEvent via KernelBus]──►  Interceptors
Plugin  ◄──[KernelEvent over UDS]──  Kernel  ◄──[KernelEvent via KernelBus]──  Interceptors
```

The `KernelBus` is the narrow interface that keeps the Kernel and its interceptors decoupled: interceptors receive events and re-inject new events through the bus, never by calling Kernel methods directly.

---

## End-to-End Invocation Flow

Here is the complete path of a `capability.invoke` from `DemoRunner` to `WordCountTool` and back:

```
① DemoRunner publishes:
   capability.invoke { name: "text.analyze", corrId: "abc", source: "demo-runner" }

② Kernel receives → runs interceptor chain:

③ IdempotencyInterceptor:
   corrId "abc" is new → register inFlight["abc"] = ["demo-runner"]
   return false → continue

④ CapabilityInterceptor:
   "text.analyze" is registered → summary-agent
   store pendingRoutes["abc"] = "demo-runner"
   re-publish as message.summary-agent
   return true → stop chain

⑤ SummaryAgent receives message.summary-agent:
   create innerCorrId "xyz"
   store pending["xyz"] = { outerCorrId: "abc", ... }
   publish capability.invoke { name: "text.wordcount", corrId: "xyz" }

⑥ IdempotencyInterceptor: corrId "xyz" is new → pass
   CapabilityInterceptor: "text.wordcount" has no live provider
   check localCatalog → on-demand plugin found
   queue in pendingInvokes["text.wordcount"]
   publish system.plugin.spawn { capabilityName: "text.wordcount" }

⑦ PluginInterceptor receives system.plugin.spawn:
   spawn WordCountTool via ProcessBuilder
   WordCountTool connects, registers, drains pendingInvokes queue

⑧ WordCountTool receives capability.tool.text.wordcount:
   counts words
   publish capability.result { corrId: "xyz", result: {...} }

⑨ IdempotencyInterceptor receives capability.result corrId "xyz":
   cache result, deliver to summary-agent (was in inFlight["xyz"])

⑩ SummaryAgent receives capability.result corrId "xyz":
   look up pending["xyz"] → outerCorrId = "abc"
   build report
   publish capability.result { corrId: "abc", result: "report" }

⑪ IdempotencyInterceptor receives capability.result corrId "abc":
   cache result, deliver to demo-runner (was in inFlight["abc"])

⑫ DemoRunner receives the report.
```

---

## Directory Structure Maps to Architecture

```
MK8/
├── kernel/                          ← Layer 1 + Layer 2
│   ├── Kernel.java                  ← UDS server, routing tables, core interfaces
│   ├── KernelEvent.java             ← universal envelope, frame protocol (plugin SDK)
│   ├── KernelSocket.java            ← socket path, liveness, claim, pid file
│   ├── ProcessTree.java / Jbang.java← stopping process trees, portable jbang command
│   ├── Log.java                     ← logging API (plugin SDK)
│   └── interceptors/
│       ├── CatalogView.java             ← staged/swapped view of the scanned catalog (shared helper)
│       ├── CatalogEntry.java            ← shared capability catalog record (Plugin → Capability)
│       ├── PluginScanner.java           ← shared plugin.json walker (Plugin + Security)
│       ├── capability/CapabilityInterceptor.java   ← registry, auctions, routing
│       ├── idempotency/IdempotencyInterceptor.java ← cache, single-flight collapsing
│       ├── blackboard/BlackboardInterceptor.java   ← shared KV store, scopes, TTL, versioning
│       ├── log/LogInterceptor.java                 ← consolidated system.log
│       ├── security/SecurityInterceptor.java       ← declarative capability ACL enforcement
│       ├── access/AccessInterceptor.java           ← per-conversation policy for "guarded" capabilities
│       ├── skill/SkillScopeInterceptor.java        ← optional: each agent call's mission, and the limit of its skill
│       └── plugin/
│           ├── PluginBase.java          ← plugin connection framework (plugin SDK)
│           ├── PluginConfig.java        ← plugin.json typed accessor (plugin SDK)
│           ├── PluginEnv.java           ← the variables a plugin gets, for the boot and the kernel
│           └── PluginInterceptor.java   ← discovery, catalog, process lifecycle, supervision
│
├── agent/                           ← shared agent runtime (Layer 3 library): Agent, AgentCore,
│                                       MissionRunner, SkillLoader, CapabilityRouter, LlmProviders…
├── helpers/BootHelper.java          ← shared launcher logic for the projects
│
└── projects/                        ← Layer 3
    ├── SimpleProject/               ← raw UDS plugins (no PluginBase)
    ├── PluginProject/               ← PluginBase plugins, simple pub/sub
    ├── InterceptorsProject/         ← tool + agent + transient client demo
    ├── BlackboardProject/           ← writer/reader demo for the shared blackboard
    ├── SupervisorProject/           ← crash-detection + auto-restart demo
    ├── ChatAI/                      ← LLM agent + interactive console UI
    ├── Agents/                      ← one agent on the shared runtime + console
    ├── LogStorm/                    ← JavaFX load-test dashboard
    └── Kiwi/                        ← the full multi-agent system (agents/, tools/, system/, helpers/)
```

`kernel/` never imports anything from `projects/` or `agent/`. Projects import from `kernel/` (and agents from `agent/`) via `//SOURCES` JBang directives. The dependency arrow always points downward, never up.

---

## Component Responsibility Summary

| Component | Single Responsibility |
|---|---|
| `Kernel` | Accept UDS connections and route frames by event type |
| `KernelEvent` | Define the universal envelope and the frame protocol |
| `Connection` | Own the write queue and writer thread for one plugin connection |
| `KernelBus` | Give interceptors a safe surface to re-inject events |
| `IdempotencyInterceptor` | Ensure each request is processed exactly once |
| `CapabilityInterceptor` | Know who offers each capability and route to them |
| `PluginInterceptor` | Know what exists on disk, manage process lifecycle, and supervise (crash detection + restart) |
| `BlackboardInterceptor` | Store and serve shared key-value state across plugins |
| `LogInterceptor` | Collect every plugin's `log.*` events into one log file |
| `PluginBase` | Abstract the UDS connection so plugins only write business logic |
| `PluginBoot` | Handle the low-level UDS boot handshake for plugins |
| `PluginConfig` | Read `plugin.json` and expose typed configuration |
| `agent/` runtime | Run every agent's reasoning loop from its configuration |
| Plugins | Implement the business logic of each capability |

Each component does exactly one thing. None knows the internals of any other.
