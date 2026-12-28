# The MK8 launcher

The platform's launcher for its applications — a folder under `projects/` with its plugins in
`agents/`, `system/` and `tools/` (Kiwi is one). One command, `jbang mk8`, named by
`jbang-catalog.json` at the MK8 root, works from anywhere inside MK8:

```bash
jbang mk8 apps                     # the applications under projects/ (and the recipe each came from)
jbang mk8 new <recipe>[@v] <name> [--recipe-file f] [--offline] [--no-onboard]   # a new application
jbang mk8 recipes [search]         # the recipes on mk8.tools
jbang mk8 start  <app> [--clean] [--reset-memory] [--no-onboard]   # with the interactive Console
jbang mk8 dev    <app> [flags]     # headless, and the test client (below)
jbang mk8 onboard <app> [--check]  # first-run setup: keys, variables, the plugins' setup steps
jbang mk8 builder <app>            # MK8Builder: the application in a window
jbang mk8 stop   [<app>]           # the system on this MK8_SOCKET
jbang mk8 health <app>
jbang mk8 report <app> [--since YYYY-MM-DD]
jbang mk8 inspect <app>
jbang mk8 version                  # the platform's version (VERSION)
```

Inside an application's folder the name can be left out. Each tool also runs on its own with
`--app <name>` (e.g. `jbang launcher/Boot.java --app Kiwi --dev`); an application may keep its own
`Start.java` that calls `Boot` for its folder (Kiwi does). The tools act on the system of the
current `MK8_SOCKET` (default `/tmp/mk8/kernel.sock`). Day-to-day use is in the User Manual
([en](../docs/en/USER_MANUAL.md#16-monitoring-dashboard-health-logs) ·
[pt](../docs/pt/USER_MANUAL.md#16-monitoramento-dashboard-health-logs)).

| Tool | What it does |
|---|---|
| `mk8.java` | The command above: names the application and hands over to the tool |
| `Boot.java` | The single boot: the kernel with the interceptor stack, then every plugin of the application with a `launch` block, tier by tier; offers the onboarding (`Onboard.java`) on a first unconfigured interactive start |
| `New.java` | A new application from a recipe (`jbang mk8 new <recipe> <name>`): checks the name and the recipe, gets each plugin's exact version through the package cache (`~/.mk8/cache`, SHA-256 checked; `--offline` uses only the cache) with what their `requires` add, assembles in `projects/_new-<name>/` (the `template/`, each plugin in its type's folder, `app.json` with each plugin's origin), verifies it — every plugin compiles, an isolated boot (own socket and state, safe beside a running application) registers every declared capability and the front door, every `regression.json` case passes — then renames it to `projects/<name>` (all or nothing) and offers the onboarding. The recipe comes from mk8.tools (`<recipe>`: its latest version, `<recipe>@<v>` an exact one), kept in the cache (`--offline` uses it); one the registry does not have falls back to `recipes/<recipe>.json`; `--recipe-file` uses a local file. `app.json` records the recipe and where it came from (`recipeFrom`). `jbang mk8 recipes [search]` lists the registry's recipes |
| `template/` | What every application has besides its plugins: `Start.java` and the four helpers a published plugin may count on |
| `Onboard.java` | First-run setup (`jbang mk8 onboard <app> [--check]`): the LLM keys (tested against the provider), the `envFrom` variables, the `.env` (owner-only), then each plugin's own `setup` step (see the Plugin Manual, §21) |
| `Builder.java` · `BuilderModel.java` · `i18n/` | MK8Builder (`jbang mk8 builder <app>`), in a process of its own (JavaFX): the plugins as boxes with what each uses — an agent's tools by the rule the agent itself uses, and what `requires` names —, the agents' models and prompts, the system plugins' options, the tools, and where each key is, never its value. It reads the application's files, running or not. It changes the keys and variables of the application's `.env` (and tests an LLM key), one at a time, leaving the other lines as they are; an agent's model, fallback models, token limit and `.md` files; and the system plugins' options, each of the author's type, with the README beside. These are written in the plugin's folder with the author's values kept in `projects/<app>/config/<plugin>.json` (`Overrides.java`). When an update brings the author's values back, `Boot` says so and the window offers to reapply the choice. All of it counts at the next start. With the application stopped, it installs, updates and removes plugins (`PluginSwap.java`). In English and Portuguese |
| `PluginSwap.java` | One plugin of a stopped application installed, updated or removed, for MK8Builder: the package and what it `requires` come as in `New.java` (SHA-256 checked), are compiled and tested in `projects/_new-<app>/` — a copy without `.env`, data and memory, booted isolated —, then the folders are exchanged and `app.json` written, all or nothing. A running application does it by its `plugin-installer` |
| `Dev.java` | Boots the application headless when no kernel is up (and tears it down when it exits), or connects to the running one; sends prompts and invokes capabilities |
| `Health.java` | Environment variables, kernel socket, live capabilities (`system.capability.list`), workspace contents; exits with 1 when no kernel answers |
| `Stop.java` | Stops the system on this socket — Boot's recorded pid with its whole process tree; a pid the system gave to another program since is left alone. If Boot is gone, the kernel listening on this socket and the plugins it names; when the kernel cannot be told for sure, nothing — and removes the socket |
| `TeamReport.java` | The team's indicators from the logs: per capability (calls, ok, rejected, failure reports, errors, timeouts, average and longest time), per agent (who delegates, in the chat, in the background), and for the team (time the owner's chat was held, share of failed delegations). Flags a capability with half of 3+ calls failed — changing its model or prompt is the owner's decision. `--since YYYY-MM-DD`, `--logs <dir>` |
| `InspectSchemas.java` | Static report of every `plugin.json`: the capability table and the publish/subscribe matrix |
| `DevClient.java` · `App.java` | The small kernel client the tools share, and which application a command acts on (not entry points) |

## `mk8 dev`

```bash
jbang mk8 dev kiwi                                   # start headless and stay up
jbang mk8 dev kiwi --clean                           # … clearing the logs first
jbang mk8 dev kiwi --wait-ready [--timeout 30]       # wait until a system started elsewhere accepts connections (never boots one)
jbang mk8 dev kiwi --prompt "qual a capital do Peru?"                  # full assistant flow
jbang mk8 dev kiwi --invoke tool.weather.get '{"city":"São Paulo"}'    # one capability, no agent
jbang mk8 dev kiwi --assert-capability chat.respond                    # is it registered? (a tool: only after its first use)
```

`--timeout <s>` overrides the wait of `--prompt` / `--invoke`. `--prompt` first waits (up to 60 s)
for the assistant to register — a chat message sent before it is up reaches no one. `--invoke`
prints the `result`: text as is, objects and arrays as JSON; an error exits with code 1.

## Typical workflows

**A dev session** — `jbang mk8 dev kiwi --clean` in one terminal; in another, `jbang mk8
health Kiwi`, then `--prompt` or `--invoke` what you are working on; read
`logs/<Component>.log` or `logs/system.log`; `jbang mk8 stop` at the end.

**After changing a persona, a `plugin.json` or `agent/`** — agents and tools that are on-demand
pick up the change the next time they start (after their idle timeout, or a restart:
`system.plugin.restart`); persistent ones need a restart of the application.

**A second, isolated instance** (tests that must not touch your real data):

```bash
export MK8_SOCKET=/tmp/kiwi-test.sock MK8_MIND_DIR=/tmp/kiwi-test/mind \
       MK8_WORKFLOW_DB=/tmp/kiwi-test/workflows.db MK8_BUDGET_FILE=/tmp/kiwi-test/budget.json \
       MK8_WORKSPACE_DIR=/tmp/kiwi-test/workspace MK8_SCRATCH_DIR=/tmp/kiwi-test/scratch \
       MK8_SESSIONS_DIR=/tmp/kiwi-test/sessions MK8_VAULT_DIR=/tmp/kiwi-test/vault \
       MK8_LOGS_DIR=/tmp/kiwi-test/logs MK8_TRIAGE_FILE=/tmp/kiwi-test/triage.json \
       MK8_MCP_CONFIG=/tmp/kiwi-test/mcp.json MK8_DASHBOARD_PORT=18080
jbang mk8 dev kiwi
```

All or none: an instance on its own `MK8_SOCKET` must set every state variable
(`Boot.INSTANCE_VARS`), and Boot refuses a partial set and names what is missing. Otherwise a
forgotten one (say `MK8_TRIAGE_FILE`) makes the test instance write into your real files, with
no lock between the two instances.

On Windows keep the socket path short (Unix-domain socket paths have a length limit).
