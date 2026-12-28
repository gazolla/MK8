# MK8 Command Manual

English · [Português](../pt/COMMANDS.md)

Every command of the MK8 ecosystem: what it does, its options and an example to copy. Day-to-day use of
Kiwi is in the [User Manual](USER_MANUAL.md); what to ask it, in the [Request Examples](PROMPTS.md); how
its capabilities combine, in the [Capability Map](CAPABILITY_MAP.md).

Checked on MK8 1.3.1. In the examples, `kiwi` is the name of your application under `projects/`.

| I want to… | Section |
|---|---|
| Install or update MK8 | [1](#1-install-and-update) |
| Create, set up, start and stop an application | [2](#2-the-mk8-command) |
| Test a capability without talking to the agent | [3](#3-mk8-dev-testing-without-the-screen) |
| Know the commands inside the conversation | [4](#4-commands-inside-the-conversation) |
| Run a small demo | [5](#5-demos) |
| Test and publish plugins | [6](#6-mk8-plugins-test-and-publish) |
| Run the platform's tests | [7](#7-mk8-tests) |
| Run the mk8.tools registry | [8](#8-mk8-tools-the-registry) |
| Use the Enterprise tools | [9](#9-mk8-enterprise) |

## 1. Install and update

The installer checks Java 26+, git and JBang, puts the platform in `~/.mk8/platform` and creates the
commands `mk8` and `kiwi`. Running it again updates to the latest version.

On Windows (PowerShell):

```powershell
irm https://mk8.tools/install.ps1 | iex
```

On Linux and macOS:

```bash
curl -fsSL https://mk8.tools/install.sh | bash
```

After that, `kiwi` is the same as `mk8 start kiwi`, and `mk8 <command>` is the same as `jbang mk8
<command>` on the installed platform.

| Variable (before installing) | What for | Default |
|---|---|---|
| `MK8_HOME` | installation folder | `~/.mk8` |
| `MK8_BIN` | folder of the `mk8` and `kiwi` commands | Windows `~/.kiwi/bin`; others `~/.local/bin` |
| `MK8_NO_PATH=1` | leave PATH alone | — |
| `MK8_REPO` | another source repository | the official one |

## 2. The `mk8` command

`jbang mk8 <command> [<app>] [options]` works in any folder inside MK8. Inside an application's folder
the name can be left out.

| Command | What it does |
|---|---|
| [`help`](#help-version-and-lists) | shows the help |
| [`version`](#help-version-and-lists) | shows the platform's version |
| [`apps`](#help-version-and-lists) | lists the applications under `projects/` |
| [`recipes`](#help-version-and-lists) | lists the recipes on mk8.tools |
| [`new`](#new-create-an-application) | creates an application from a recipe |
| [`onboard`](#onboard-keys-and-setup) | sets keys and variables |
| [`builder`](#builder-configure-in-a-window) | opens the configuration window |
| [`start`](#start-start-and-talk) | starts with the conversation screen |
| [`dev`](#3-mk8-dev-testing-without-the-screen) | starts without a screen and tests capabilities |
| [`stop`](#stop-stop) | stops the system |
| [`health`](#health-is-everything-up) | shows whether everything is up |
| [`report`](#report-how-the-team-worked) | indicators of the team of agents |
| [`inspect`](#inspect-what-each-plugin-declares) | capabilities and events of each plugin |

### Help, version and lists

```bash
jbang mk8 help
jbang mk8 version
jbang mk8 apps              # also: jbang mk8 list
jbang mk8 recipes           # all recipes
jbang mk8 recipes finance   # only those with the word
```

`apps` also shows the recipe and version each application came from.

### `new`: create an application

```bash
jbang mk8 new kiwi kiwi              # the kiwi recipe, in the application "kiwi"
jbang mk8 new kiwi@1.1.23 kiwi       # an exact version of the recipe
jbang mk8 new kiwi-base trial --offline --no-onboard
```

The name uses lowercase letters, digits and dashes, 2 to 49 characters. The application is assembled in
a temporary folder, compiled, booted in isolation and tested; only then does it appear in
`projects/<name>`. If something fails, nothing is left half done.

| Option | Effect |
|---|---|
| `--recipe-file <file>` | uses a local recipe |
| `--offline` | uses only what is in `~/.mk8/cache` (may be an earlier version of the recipe) |
| `--no-verify` | skips compiling and testing: seconds instead of minutes, without the guarantee |
| `--no-onboard` | does not offer the setup at the end |

### `onboard`: keys and setup

```bash
jbang mk8 onboard kiwi            # asks only what is missing
jbang mk8 onboard kiwi --all      # asks everything again
jbang mk8 onboard kiwi --check    # only checks; exits with 1 if something required is missing
```

It writes the application's `.env` and runs the setup step of each plugin that has one: Telegram, the
vault and the browser used to read pages and make PDFs.

### `builder`: configure in a window

```bash
jbang mk8 builder kiwi
```

Opens MK8Builder: the map of the plugins, the agents' models and texts, the system plugins' options, the
tools, the keys (never their value) and plugin installation. What you change counts at the next start;
installing, updating and removing need the application stopped. It needs a graphical screen.

### `start`: start and talk

```bash
jbang mk8 start kiwi
jbang mk8 start kiwi --clean     # clears the logs first
```

| Option | Effect |
|---|---|
| `--clean` | clears the logs |
| `--reset-memory` | **erases the conversation history** of every agent; what they saved in memory files stays |
| `--no-onboard` | does not offer the setup |
| `--strict-interceptors` | does not start if an interceptor fails to load |
| `--inherit-env` | plugins receive the whole environment, not only what they declare; for diagnosis only |

### `stop`: stop

```bash
jbang mk8 stop
```

Stops the system of the current `MK8_SOCKET`, with all its processes. **Mind this:** there is one socket
per machine unless you change `MK8_SOCKET`. The command stops whatever is running on it, even if you
write the name of another application.

It also works when the program that started the system crashed and the rest kept running. It ends only what
is known to belong to this socket: when in doubt about which process is the kernel, it ends nothing, names
the candidates and exits with 1.

### `health`: is everything up?

```bash
jbang mk8 health kiwi
```

Shows which keys are set (not their value), whether the kernel answers, the live capabilities and the
workspace files. It exits with 1 when the kernel does not answer.

### `report`: how the team worked

```bash
jbang mk8 report kiwi
jbang mk8 report kiwi --since 2026-12-20
```

Reads the logs and shows, per capability, calls, failures and times; per agent, who delegated. `--logs
<folder>` reads logs from elsewhere. With no delegations recorded, it says there are no `[TEAM]` lines.

### `inspect`: what each plugin declares

```bash
jbang mk8 inspect kiwi
```

Reads each `plugin.json`, starting nothing, and shows the capability table and who publishes and listens
to each event.

## 3. `mk8 dev`: testing without the screen

```bash
jbang mk8 dev kiwi                                                    # starts without a screen, until Ctrl+C
jbang mk8 dev kiwi --wait-ready --timeout 30                          # waits for a system already started
jbang mk8 dev kiwi --assert-capability chat.respond                   # does the capability exist?
jbang mk8 dev kiwi --invoke tool.datetime.now '{"timezone":"America/Sao_Paulo"}'
jbang mk8 dev kiwi --invoke tool.compute '{"code":"System.out.println(7*6);"}'
jbang mk8 dev kiwi --prompt "what is the capital of Peru?"            # the whole conversation; uses the model
```

If nothing is running, `--prompt`, `--invoke` and `--assert-capability` start the application and stop it
at the end. `--wait-ready` only waits.

| Option | Effect |
|---|---|
| `--timeout <s>` | longest wait: 600 s for `--prompt` and `--invoke`, 60 s for the others |
| `--clean` | clears the logs first |

It exits with 1 when time runs out with no answer, when there is no assistant for `--prompt`, or when the
capability answers with an error, such as `no provider for: nao.existe`. A flag without its value shows the
usage and exits with 2.
In PowerShell, keep the JSON in single quotes.

## 4. Commands inside the conversation

### In the Console

| Command | What it does | Example |
|---|---|---|
| `/help` | lists the commands | `/help` |
| `/status` | summary of the system now | `/status` |
| `/agents` · `/tools` · `/workflows` | agents, tools and background tasks | `/agents` |
| `/invoke <capability> [json]` | calls a capability without the agent (waits 15 s) | `/invoke tool.weather.get {"city":"Recife"}` |
| `/budget` | today's spending and limits | `/budget` |
| `/dashboard [open]` | the dashboard's address; `open` opens it in the browser | `/dashboard open` |
| `/multiline` (or `"""`) | a message of several lines; end with `"""` or `/send` | `/multiline` |
| `/mode <vi\|emacs>` | editing keys; without a value, toggles | `/mode vi` |
| `/theme <auto\|dark\|light>` | colors | `/theme dark` |
| `/history [term]` | the last 25 messages, or those with the term | `/history report` |
| `/clear` | clears the screen | `/clear` |
| `/reset` | starts a new conversation; the memory stays | `/reset` |
| `/cancel` | cancels a secret capture or the text being edited | `/cancel` |
| `/quit` (or `/exit`) | ends | `/quit` |

`Tab` completes commands, capabilities, `@agent` and workspace files. `Ctrl+R` searches the history.
`Ctrl+C` twice ends.

### On Telegram and the other channels

| Command | What it does |
|---|---|
| `/start` · `/help` | help |
| `/pair <code>` | links your account with the code Kiwi gave you |
| `/reset` | new conversation |
| `/cancel` | cancels a secret capture |
| `/seen <code>` (or `/visto`) | confirms you saw a note |

With the family plugins (recipe `family`) there are two more: `/join <code>` (or `/entrar`), in a private
chat, to join the house; and `/space <space>` (or `/espaco`), in a group, to link it to a space.

## 5. Demos

Small applications, one idea each. Run one at a time, with Kiwi stopped.

| Command | What it shows |
|---|---|
| `jbang projects/SimpleProject/Start.java` | the minimum: kernel and plugins exchanging events |
| `jbang projects/PluginProject/Start.java` | plugins started by the kernel |
| `jbang projects/InterceptorsProject/Start.java` | the full interceptor stack |
| `jbang projects/BlackboardProject/Start.java` | shared state |
| `jbang projects/SupervisorProject/Start.java` | supervision and restart |
| `jbang projects/ChatAI/Start.java` | a conversation with a model |
| `jbang projects/Agents/Start.java` | agents that call each other |
| `jbang projects/LogStorm/Start.java` | a high volume of events |

The first one also runs without downloading the project (with `--update` at the end, it refreshes the
copy kept in `~/.jbang/mk8`):

```bash
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/SimpleProject/Start.java
```

## 6. mk8-plugins: test and publish

Run at the root of the `mk8-plugins` repository, with MK8 beside it.

### Test

```bash
jbang scripts/Test.java --mk8 ../MK8
jbang scripts/Test.java --mk8 ../MK8 --plugin tool-weather,tool-datetime --skip-smoke
```

`--plugin a,b` tests only those; `--offline` does not use the network; `--skip-smoke` skips the full boot;
`--verify-recipes` also checks the recipes. There are tests of their own in `tests/`, such as
`jbang tests/NativeToolsTests.java`.

### Try it in an application

```bash
jbang scripts/Lab.java --app trial --plugin tool-weather --mk8 ../MK8
```

Packs as in publishing and replaces the plugin's folder in the application; its data stays. Use a test
application, stopped.

### Publish

```bash
jbang scripts/Publish.java --plugin tool-weather --dry-run   # simulates: always first
jbang scripts/Publish.java --plugin tool-weather
jbang scripts/Publish.java --changed --base origin/main
jbang scripts/Publish.java --recipe kiwi --dry-run
```

**A published version never changes.** Without `--dry-run` the package goes to mk8.tools. Other options:
`--token-file`, `--changelog`, `--dist`, `--registry`, `--repo-url`, `--skip-test`, `--offline`.
`Stage`, `StagedPublish` and `StagedVerify` are internal to `Publish`: do not call them directly.

## 7. MK8 tests

Run at the root of MK8. `Setup` comes first: it builds the test application `t-kiwi`.

```bash
jbang tests/Setup.java              # --offline: cache only; --force: build again
jbang tests/KernelTests.java        # any other tests/<Name>Tests.java
jbang tests/Smoke.java --offline    # the whole system
```

| To check | Tests |
|---|---|
| Kernel and security | `KernelTests`, `SecurityTests`, `AccessTests`, `PqTlsTests`, `PluginEnvTests`, `EnterpriseHooksTests` |
| The `mk8` tool | `RecipeTests`, `OnboardTests`, `DevTests`, `BuilderTests`, `InstallerTests`, `RegistryTests`, `GeneratorTests` |
| Agents and team | `AgentTests`, `AgentPluginsTests`, `ContextTests`, `DecideTests`, `EvolverTests` |
| System | `WorkflowTests`, `BudgetTests`, `HeartbeatTests`, `TriageTests`, `CareTests`, `VaultTests`, `VaultSetupTests`, `McpTests`, `WorkspaceTests` |
| Channels and family | `ChannelTests`, `TelegramTests`, `TelegramSetupTests`, `GmailWatchTests`, `FamilyTests`, `ListsTests` |
| Kiwi's tools | `ToolsTests`, `KiwiToolsTests`, `RenderTests`, `VisionTests`, `BrowserActTests`, `BrowserRoutineTests`, `BrowserSeeTests`, `ChromiumSetupTests` |
| Documentation | `DocExamplesTests` |

`Smoke` needs Kiwi stopped. `RoutingEval` and `LoadEval` call the real model and **cost money**; limit
them with `jbang tests/RoutingEval.java --only 3`.

## 8. mk8-tools: the registry

The mk8.tools server. Run at the root of `mk8-tools`, with Java 26 and Maven.

```bash
mvn -B test
mvn -B package
java -jar target/mk8-tools.jar
```

The PostgreSQL visibility tests only run with `MK8_TEST_DATABASE_URL`. Useful queries:

```bash
curl https://mk8.tools/api/health
curl https://mk8.tools/api/plugins
curl https://mk8.tools/api/plugins/tool-weather
curl https://mk8.tools/api/recipes/kiwi
```

## 9. mk8-enterprise

At the root of `mk8-enterprise`. The arguments between `<>` are yours.

| Command | What it does |
|---|---|
| `jbang tests/EnterpriseTests.java` | tests of the Enterprise interceptors |
| `jbang tests/HardeningTests.java` | protection tests |
| `jbang tests/bench/BenchRunner.java` | the bench with the four projects side by side; needs Maven and Kiwi stopped |
| `jbang scripts/SyncCore.java --mk8 ../MK8` | compares with MK8's core; `--apply` copies |
| `jbang scripts/LicenseGen.java keygen --out-dir <folder>` | generates the license keys; keep the private one outside the repository |
| `jbang scripts/LicenseGen.java issue --org=<org> --tier=pilot --features=<list> --days=90 --private-key=<file>` | issues a license (`pilot`, `enterprise` or `partner`) |
| `jbang scripts/VerifyAudit.java <log file or folder>` | checks that the audit was not altered |

## Variables that change behavior

| Variable | What for |
|---|---|
| `MK8_SOCKET` | another kernel address: allows a second instance |
| `MK8_DASHBOARD_PORT` | the dashboard's port |
| `MK8_STRICT_INTERCEPTORS` | the same as `--strict-interceptors` |

A second instance also needs the variables that separate its data, all of them together; MK8 refuses to
start with only some. The ready-made example is in the [launcher README](../../launcher/README.md) and the
full table in the [User Manual](USER_MANUAL.md).

## What was run for this manual

On 2026-12-27, on Windows: `help`, `version`, `apps`, `recipes`, `new` (with `--offline --no-verify
--no-onboard`), `onboard --check`, `dev` (without a screen, `--wait-ready`, `--assert-capability` and
`--invoke`), `health`, `report`, `inspect` and `stop`. The others were checked in the code, not run:
`start`, `builder`, the installers, `--prompt`, the demos, the tests of section 7, publishing and
Enterprise.
