# User Manual

How to install, run and use MK8 and Kiwi — its multi-agent assistant — day to day.
No programming needed. To build your own plugins, see the [Plugin Manual](PLUGIN_MANUAL.md).

**Contents**

1. [What MK8 and Kiwi are](#1-what-mk8-and-kiwi-are)
2. [Installation](#2-installation)
3. [The demo projects](#3-the-demo-projects)
4. [Starting and stopping Kiwi](#4-starting-and-stopping-kiwi)
5. [Talking to Kiwi](#5-talking-to-kiwi)
6. [First conversation: guided setup](#6-first-conversation-guided-setup)
7. [What you can ask](#7-what-you-can-ask)
8. [Files and the workspace](#8-files-and-the-workspace)
9. [Secrets (API keys, passwords)](#9-secrets-api-keys-passwords)
10. [Long-term goals and the steward](#10-long-term-goals-and-the-steward)
11. [Approvals: you stay in control](#11-approvals-you-stay-in-control)
12. [Budget](#12-budget)
13. [New and improved capabilities](#13-new-and-improved-capabilities)
14. [External tools (MCP servers)](#14-external-tools-mcp-servers)
15. [Choosing the LLM provider](#15-choosing-the-llm-provider)
16. [Monitoring: dashboard, health, logs](#16-monitoring-dashboard-health-logs)
17. [Where Kiwi keeps its data](#17-where-kiwi-keeps-its-data)
18. [Environment variables](#18-environment-variables)
19. [Troubleshooting](#19-troubleshooting)

---

## 1. What MK8 and Kiwi are

**MK8** is a microkernel: one small process (the *kernel*) through which many independent
processes (*plugins*) talk, using events over a local socket. Plugins are of three kinds:

| Kind | What it is | Examples |
|---|---|---|
| **tool** | Does one thing and answers; no reasoning | weather, web search, files, date/time |
| **agent** | Reasons with an LLM, calls tools, delegates to other agents | assistant, researcher, writer |
| **system** | Infrastructure | console, Telegram, workflows, budget, vault |

**Kiwi** is the complete assistant built on MK8, assembled from published plugins (section 2): you chat with the
**assistant**, which researches, writes, plans, creates new tools when one is missing, and —
through the **steward** — keeps track of your long-term goals. Anything irreversible waits for
your approval.

## 2. Installation

### In one command

The installer of [mk8.tools](https://mk8.tools/install) does everything below: JDK 26+, git and
JBang when missing, the MK8 platform at its latest release in `~/.mk8/platform`, Kiwi built from
its recipe (`~/.mk8/platform/projects/kiwi`) and the onboarding, and two commands:

```powershell
irm https://mk8.tools/install.ps1 | iex             # Windows (PowerShell)
```
```bash
curl -fsSL https://mk8.tools/install.sh | bash      # macOS / Linux
```

- `kiwi` starts Kiwi (the same as `jbang mk8 start kiwi` inside `~/.mk8/platform`);
- `mk8 <command>` is `jbang mk8 <command>` from any folder: `mk8 onboard kiwi`, `mk8 apps`,
  `mk8 recipes`, `mk8 health kiwi`…

Running the installer again updates MK8 to the newest release and keeps Kiwi. With it, the
commands in this manual are `kiwi` and `mk8 …` instead of `jbang mk8 …`. An older installation in
`~/.mk8` (MK8 and Kiwi in one folder) is not migrated: move it away, keeping what you want from its
`projects/Kiwi`, and run the installer again.

### By hand (a clone of MK8)

You need:

- **JDK 26 or newer** (`java -version`).
- **[JBang](https://www.jbang.dev/download/)** on your `PATH` (`jbang version`).
- For Kiwi's real answers: an **LLM API key**. Kiwi's agents use OpenRouter by default
  (`OPENROUTER_API_KEY`); any OpenAI-compatible provider works (see [section 15](#15-choosing-the-llm-provider)).
- Optional: `BRAVE_API_KEY` (web search), a Telegram bot token (see [section 5](#telegram)).

```bash
git clone https://github.com/gazolla/MK8.git
cd MK8
```

### Building your Kiwi

Kiwi is not in the repository: it is a **recipe** on [mk8.tools](https://mk8.tools/recipes) — which
plugins, each at a pinned version. `jbang mk8 new` builds it into a folder of yours under
`projects/` (outside git); every plugin comes from mk8.tools, its SHA-256 checked:

```bash
jbang mk8 new kiwi kiwi            # builds projects/kiwi from kiwi's latest version, verifies it, offers the onboarding
jbang mk8 start kiwi
```

Before it exists, the new application is checked: every plugin compiles, it starts on its own
(beside any Kiwi already running), every capability registers and every plugin's regression cases
pass. If anything fails, nothing is left in `projects/`. The first build downloads dependencies and
compiles (a few minutes); later starts are fast.

```bash
jbang mk8 recipes                  # the recipes on mk8.tools (jbang mk8 recipes <search>)
jbang mk8 new kiwi@1.0.0 my-kiwi   # an exact version of the recipe, under another name
jbang mk8 apps                     # the applications, and the recipe each came from
```

Recipes and packages are kept in `~/.mk8/cache`, so the next time `--offline` builds it without the
network. `--recipe-file <file>` uses a recipe of your own; a recipe not on mk8.tools yet falls back
to the repository's copy (`recipes/<recipe>.json`).

The official recipes: `kiwi` (the whole team, mail and the tools), `family` (Kiwi for a
household) and `kiwi-base` (a clean Kiwi: the assistant and the researcher, web search, Telegram,
the vault and the plugin installer — everything else is installed from the chat when needed). Each
has its manual beside it, `recipes/<recipe>.md`. Google Calendar comes in none of them: ask in the chat
"Install the google-calendar plugin" and then "Connect my calendar".

### The onboarding

Run the onboarding (the platform's; it reads Kiwi's plugins): the LLM key, tested with the
provider; the plugins' variables; then each plugin's own setup step — Telegram (token checked, your
user id detected from a message you send the bot), the vault's secrets (optional: Kiwi can also ask
for them in the chat) and a browser (Edge/Chrome, or Playwright's Chromium downloaded). It writes
`projects/kiwi/.env` (owner-only) and the vault in `~/.kiwi/`. `jbang mk8 new` offers it at the end;
to run it again:

```bash
jbang mk8 onboard kiwi             # interactive (--all: every plugin's vault secrets without asking per plugin)
jbang mk8 onboard kiwi --check     # only what is set and what is missing
```

Or set the key directly in your shell (never write it into a tracked file):

```bash
export OPENROUTER_API_KEY=sk-or-...          # Linux / macOS
```
```powershell
$env:OPENROUTER_API_KEY = "sk-or-..."        # Windows PowerShell
```

When running `jbang mk8 start kiwi` interactively with no `.env` file and missing LLM keys, Kiwi also offers to run the onboarding before booting (`--no-onboard` skips the prompt).

## 3. The demo projects

Each folder in `projects/` is a self-contained system. They are a good way to see MK8 work
before using Kiwi:

| Command | What you see |
|---|---|
| `jbang projects/SimpleProject/Start.java` | Two raw plugins exchanging events |
| `jbang projects/PluginProject/Start.java` | Plugins built on the SDK |
| `jbang projects/InterceptorsProject/Start.java` | A tool, an agent and caching/collapsing of duplicate requests |
| `jbang projects/BlackboardProject/Start.java` | Plugins sharing data through the blackboard |
| `jbang projects/SupervisorProject/Start.java` | A crashing plugin being restarted |
| `jbang projects/ChatAI/Start.java` | A terminal chat with an LLM (needs a key) |
| `jbang projects/Agents/Start.java` | One assistant agent on the shared agent runtime, with a console (needs a key) |
| `jbang projects/LogStorm/Start.java` | A JavaFX load-test dashboard |

They also run straight from GitHub, without cloning:
`jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/SimpleProject/Start.java`.

## 4. Starting and stopping Kiwi

```bash
jbang mk8 start kiwi                  # everything + the terminal console
jbang mk8 dev kiwi                    # headless (no console); stays up until Ctrl+C
jbang mk8 start kiwi --clean          # clear the logs first
jbang mk8 start kiwi --reset-memory   # forget all conversations first
jbang mk8 stop                        # stop the running system
```

`jbang mk8` is the platform's command (`launcher/`): it works from anywhere inside MK8 and takes the
application's name (`jbang mk8 apps` lists them); `jbang projects/kiwi/Start.java` does the same as
`jbang mk8 start kiwi`.

Flags combine (`--dev --clean`). What happens at boot:

- The kernel starts, then the plugins in tiers (system → tools → agents → console). Each tier
  is compiled first; progress is in `projects/kiwi/logs/prebuild.log`.
- **Tools and most agents are not started at boot**: they start on first use and stop after
  some idle minutes. So the first question to a specialist takes a little longer.
- Only one Kiwi runs per socket. To run a second one side by side (e.g. for tests), give it its
  own socket: `MK8_SOCKET=/tmp/kiwi2.sock`.
- `Stop.java` stops exactly the system on the current `MK8_SOCKET`, with all its processes.

## 5. Talking to Kiwi

Kiwi has two **channels**. Both follow the same rules: each conversation has its own session
(its own history), and a channel only shows its own conversations.

### Console

`jbang mk8 start kiwi` opens it. Type and press Enter.

| Command | Effect |
|---|---|
| `/help` | List the commands |
| `/reset` | Start a new conversation (the assistant forgets this one's history) |
| `/cancel` | Cancel a pending secret capture |
| `/quit` | Exit (and stop Kiwi) |

These are the most used. The others, such as `/status`, `/budget`, `/history` and `/dashboard`, are in the
[Command Manual](COMMANDS.md#in-the-console).

Text that starts with `/` and is not a command goes to the assistant as a normal message.

### Telegram

1. Create a bot with **@BotFather** (`/newbot`) and copy its token.
2. Start Kiwi with the token and **your** Telegram user id:
   ```bash
   export TELEGRAM_BOT_TOKEN=123456:ABC...
   export TELEGRAM_ALLOWED_USERS=123456789        # comma-separated ids
   ```
   Don't know your id? Start without `TELEGRAM_ALLOWED_USERS` and tell Kiwi, in the console,
   *"connect Telegram"*: it gives you a link that links your account, with no restart. Or send the bot
   any message: it answers 🔒 with your id, for you to add to the list and restart.
3. Talk to the bot. The same `/help`, `/reset`, `/cancel` work there.

Access is **deny-by-default**: only listed ids reach Kiwi. `TELEGRAM_ALLOWED_USERS=*` opens the
bot to anyone — don't: the agents can install plugins and read your vault.

Files Kiwi produces during your request arrive in Telegram with the answer (images as photos). What Telegram cannot show as it is arrives converted by `tool.render`: a chart or diagram (`.svg`, `.mmd`, `.vl.json`) as an image, a document (`.md`, `.html`) as a PDF plus the original. The converted copies stay in `workspace/.chat/`; if a conversion fails, the original goes.

> Keep the token secret. If it leaks, `/revoke` it in @BotFather and use the new one.

## 6. First conversation: guided setup

On your first message the assistant offers a short **guided setup** (you may decline; ask for
it later with "/config" or "quero mudar minhas preferências"):

1. **About you** (`User.md`): name, context, how you like answers (language, length, style),
   what to avoid. From then on every answer follows these preferences.
2. **Kiwi's identity** (`Soul.md`): mission, values and hard rules. The assistant shows you a
   draft; it is saved only when **you** explicitly approve it ("aprovo", "ratifico").
   When a new Kiwi version brings new Soul rules, yours stays in force; the assistant offers to
   show only what changed, and the new rules apply after your "aprovo".
3. **A long-term goal** (optional) — handed to the steward ([section 10](#10-long-term-goals-and-the-steward)).

Later, tell it durable facts ("prefiro respostas curtas", "moro em Curitiba") and it records
them; one-off requests are not recorded.

## 7. What you can ask

Just ask in your own words. The assistant decides whom to involve. [Request Examples](PROMPTS.md)
lists ready-to-use requests for every part of Kiwi, with what each one should do.

| You ask | Who works |
|---|---|
| A quick fact, the time, the weather, a crypto price | the assistant with a tool |
| "Me avise daqui a 20 minutos para …" [remind me in 20 minutes to …], "me lembre amanhã às 8h de …" | the assistant schedules a **one-time reminder**: at that time a "⏰ Lembrete: …" note reaches every conversation, and the reminder deletes itself |
| "Research X and give me sources" | the **researcher** (search, browser) |
| "Write an article/report about X" | the **writer** (saves a Markdown file in the workspace) |
| A task with several steps | the **planner** turns it into a workflow (a DAG of steps, some in parallel) |
| "Create a tool that …" | the **creator** generates, reviews, tests and installs a new plugin ([section 13](#13-new-and-improved-capabilities)) |
| "Read my notes in …" | an external MCP server, when configured ([section 14](#14-external-tools-mcp-servers)) |
| Work that lasts weeks or months: "keep an eye on X until …", "let me know when …" | the **steward**, as a goal ([section 10](#10-long-term-goals-and-the-steward)); if it is unclear whether you want ongoing follow-up, the assistant asks first |

Long tasks continue in the background: you get a "still working" message, and the answer arrives
in the same conversation when ready, so you can ask follow-up questions about it.

While a request runs, its status line shows who is working on it — "🔄 assistant →
agent.research", "🔄 creator → agent.code.generate" — one line per hand-off between agents, edited
in place (no extra messages). When something fails, the answer says what failed and why, in the
words of the agent that refused, and what it recommends.

**When the direct way does not work.** If nothing in Kiwi serves a request as it is, or a
specialist or tool fails, the assistant does not answer "I can't" on its own. It says "Não deu do
jeito direto; estou procurando outro caminho" [the direct way did not work; I'm looking for
another one] and hands the problem to the **troubleshooter**, which works in the background: it
corrects the input, tries another tool or combines capabilities (two tries at most, reversible
steps only). The answer arrives in the same conversation and is always one of three:

| Outcome | What it means |
|---|---|
| resolved | it found another way and did it (e.g. asked for the forecast again with the right city name) |
| proposal | a capability is missing: it says what to create and the words to ask for it ("crie uma tool que …") |
| needs you | only you can do it (a key, an account, a payment), or it is impossible: it says the exact step or the reason, and the best alternative |

It never sends anything to other people, deletes your files, spends money, creates or changes
capabilities, or touches configuration or secrets: those it only proposes.

**Changing an installed plugin.** "Altere o plugin do telegram para …" [change the telegram plugin
to …] goes straight to the plugin creator, with no approval asked first, **in the background**: the
assistant answers "Estou cuidando disso" [I'm on it], the chat stays free, the status line shows
each step and the result arrives in the same conversation. The creator reads the current code,
generates the new version (researching what is missing, up to three approaches), runs the
regression suite and returns a **proposal with a diff** and the assumptions it made. Nothing is
installed until you say "aplique a proposta p-…" [apply proposal p-…]. If the attempt fails, the
troubleshooter corrects the request and asks the creator for a new proposal (once); you are only
asked for what depends on you.

**Background problems: numbered incidents.** When something fails with nobody waiting on it (a
routine, a plugin, a system error), the **triage** opens a numbered incident and tells you:

| Note | When |
|---|---|
| `🔧 #12 A rotina X falhou: … Estou cuidando.` [routine X failed; I'm on it] | a routine failed; the troubleshooter will try to fix it (twice a day at most) |
| `✅ #12 Resolvido: …` · `💡 #12 Proposta: …` · `⚠️ #12 Precisa de você: …` | how the incident ended: resolved · proposal · needs you |
| `⚠️ #13 Precisa de você: falta a variável X …` [needs you: variable X is missing] | a known problem only you can fix (a missing key or program, another Kiwi on the same bot, a port in use): the exact step, no LLM spent |
| `🔧 #14 dashboard: is down … Estou cuidando.` | a plugin down for good, or an unknown error: the troubleshooter reads the log, restarts the plugin once if it is transient, and checks |
| `⏸️ #12 A rotina X foi suspensa` | three failures in a row |
| `🔔 #15 Uma aprovação vence às 14:00: …` [an approval expires at 14:00] | a pending approval expires within 12 h (reminded once) |
| `🛡️ #16 O kernel bloqueou X pedido por Y 3 vezes hoje …` [the kernel blocked X asked by Y 3 times today] | the same security block repeated; never worked around |
| `📊 #17 O orçamento de hoje de steward acabou …` [steward's budget for today is used up] | a daily limit reached (detailed level only) |

Transient failures (a provider limit, the network, a file in use) become a note only if they
repeat 3 times in a day. The same problem again does not open another incident: it counts on the same #N. While the
triage runs it replaces the raw `⚠️ source: message` notice of before; if it stops, the raw notice
comes back. Ask **"quais problemas estão abertos?"** [which problems are open?] or **"como está o
#12?"** [how is #12?] at any time. How much you hear is up to you: **"quero saber de tudo dos
problemas"** (detailed, every step), **"avisos normais"** (default: opening, closing and what needs
you) or **"só me avise quando precisar de mim"** (minimal).

**Health.** At start the triage checks what Boot found (a missing LLM key becomes `⚠️ #N Precisa
de você` at once, and closes with ✅ when the next start no longer has it) and, every 15 min, sweeps
for plugins not running, workflows running over 1 h (they go to the troubleshooter), approvals
expiring, budgets used up and security blocks. Ask **"como está o sistema?"** [how is the system?]
for the summary. When a system problem ended in "needs you", say **"aprenda o #N"** [learn #N]: next
time the answer comes at once, no LLM spent (**"ignore isso daqui pra frente"** [ignore it from now
on] silences it; **"esqueça o que aprendeu do #N"** [forget what you learned from #N] undoes it).

## 8. Files and the workspace

- Everything agents write goes to **`projects/kiwi/workspace/`** — they cannot write anywhere
  else. They can *read* the repository, to understand the system, but not Kiwi's private state:
  `mind/`, `data/` (except a proposal's diff), `logs/`, the drafts in `scratch/` and `.env` files.
- An e-mail can only attach a file from the workspace, and goes to exactly one recipient.
- Tools that open a URL (browser, RSS) reach only the public internet — never `localhost` or your
  local network.
- In Telegram, files produced during your request are sent to you; in the console the path is
  printed.
- The **steward** never writes your workspace directly: its files go to its own draft folder,
  `projects/kiwi/scratch/steward/`, and reach your workspace only when you approve
  ("traga o rascunho do steward" also works).

## 9. Secrets (API keys, passwords)

When a tool needs a secret (an SMTP password, an API key), Kiwi asks for it with 🔐. **Your next
message is the secret**: it goes straight to the encrypted vault (`~/.kiwi/secrets.enc`,
AES-256-GCM), is deleted from the chat when possible, and is **never shown to the LLM**. Send
`/cancel` to give up. Afterwards the assistant retries what needed it.

The e-mail tool asks for two secrets the first time: `EMAIL_SMTP_USERNAME` (the sender address)
and `EMAIL_SMTP_PASSWORD` (its app password). Web search takes `BRAVE_API_KEY` from the
environment or, if it is not set there, from the vault.

**The vault's key** is in `~/.kiwi/vault.key`. In plain text, whoever copies the folder opens the vault.
From `vault` 1.6.0 the system can keep that key for your account: DPAPI on Windows, the Keychain on
macOS, the Secret Service on a Linux desktop (it needs the `secret-tool` command). On Windows a new
key is born protected. To protect an existing one, run `jbang mk8 onboard <app>` and answer `y` to
"Protect it now?" (Enter = no). Before that, know that:

- every project that uses the folder needs `vault` 1.6.0 or newer: an older one stops opening the vault;
- the key opens only in that computer account: on another one, or after reinstalling the system, enter the secrets again;
- it does not protect against a program running in your own account, nor older copies of the folder.

**On a server or in Docker**, keep the key out of the folder, in the `KIWI_VAULT_KEY` variable (32
bytes in base64, for example from `openssl rand -base64 32`). Set it before the first secret is
stored: an existing vault does not open with another key. For an existing one, use the content of
the plain-text `vault.key`, then take the file out of the folder.

## 10. Long-term goals and the steward

The **steward** keeps your long-term goals and a journal of what was tried, decided and
learned. You can have **several goals at once**; each is named by its **Pasta** (folder, which
never changes) and lives in `mind/goals/<folder>.md`.

| Say | Effect |
|---|---|
| "Novo objetivo: …" / "Quero alcançar …" / "Acompanhe X até …" | Records the goal as a work contract: what, by when (**Prazo**), how often (**Ritmo**), what you get in the end (**Entregáveis**), what to watch (**Vigiar**) and dated milestones. What you did not say it proposes, marked "(proposto)" |
| "Como vai o objetivo?" | Progress against the dated milestones, the latest observations and the next proposed step |
| "Traga o entregável" | Brings the current deliverable from the steward's draft into your workspace |
| "O que já tentamos sobre X?" | Searches the journal |
| "Qual o próximo passo?" / "Monte um plano" | A concrete step-by-step plan |
| "Pause meu objetivo" / "Retome o objetivo" | Stops / resumes the background work |
| "Mais um objetivo: …" / "Além disso, quero …" | Creates another goal, with its own Pasta, leaving the current ones alone |
| "Como vão meus objetivos?" | One line per goal (Pasta, status, next milestone) |
| "Pause a viagem" / "Como vai o blog?" | The request applies to that goal only; if it is unclear which, the assistant asks |
| "Quais rotinas estão rodando?" | The routines (fixed lookups that run on their own, no LLM): name, schedule, last run |
| "Pare a rotina X" | Deletes the routine |
| "Pode encerrar" / "Encerre o objetivo" | Concludes it: final deliverable, final reflection, goal archived |

While the goal is active, the steward works at the goal's **Ritmo** ("diário às 08:00",
"semanal", "a cada 6 horas"): at the end of each cycle it writes the line `Próximo ciclo:
AAAA-MM-DDTHH:MM` in the goal's file, and the **heartbeat** does not wake it before that — waiting costs
no budget and no LLM. Edit the line by hand to bring it forward or push it back. Without the
line it runs at most once an hour. With several goals each cycle works on one: the one that has
been waiting longest; the others wait their turn. In each cycle it may do **one small step that is reversible** — research, lookups,
drafts in its scratch folder — within its daily budget. It works on the most urgent milestone
first, keeps what it observes in `<folder>/observacoes.csv` and the deliverable as it stands in
`<folder>/entregavel.md`, both in its draft (`projects/kiwi/scratch/steward/`). It does not
converse with you: the assistant relays what matters. The exception is **short notes** — at
most 3 a day — only when something needs your attention: a Vigiar rule triggered, a milestone
was reached or is due within 7 days, or a blocker only you can resolve. They show in every
conversation:

> 📌 steward: o preço do modelo X caiu para R$ 6.390 (loja Y). Peça o entregável se quiser decidir.

**Routines.** When what to watch is a **fixed lookup** (the same tool and the same inputs every
period: a quote, a price, the weather), the steward turns it into a **routine**: the workflow
engine runs it on its own on schedule (daily at HH:MM or every N hours), **with no LLM**, and
appends the line to `<folder>/observacoes.csv`. The cycle then only **evaluates** what the
routine collected. Each run goes through the steward's own budget and capability list (never
an approval). Every failed run reaches you as a ⚠️ notice (`workflow: routine X failed: …`, with
the reason). Three failures in a row suspend a routine (another notice), and the steward fixes it
or gives up and tells you; saving the routine again resumes it. A routine that sends a message
keeps the chat id (e.g. `123456789`) as its target, which keeps working after a Kiwi restart or a
`/reset`. Closing the goal deletes its routines.

**Closing.** When every milestone is done and the criterion met, or the Prazo has passed, the
steward asks "posso encerrar?" in a note; it never closes on its own. Say **"pode encerrar"**:
the goal becomes `concluido` (no more cycles), the steward writes the final deliverable and the
final reflection, its routines are deleted, and the goal's file and its summary move to `mind/arquivo/<date>-<folder>/` (`Goal.md`,
`Summary.md`); the other goals carry on. The
goal's agreements and pending requests are cancelled. The **journal is not archived**: the next
goal starts by searching it for the earlier goals' learnings ("compare prices in 3 shops") and
uses them in its milestones.

Answer right there ("e aí, compro?"): the assistant asks the steward and replies.

## 11. Approvals: you stay in control

Anything **irreversible** — sending a message or e-mail, putting a file in your workspace,
installing, spending, creating a new capability, changing an existing one — the steward only
**requests**. You get a 🔔 notification in every conversation (console and Telegram):

> 🔔 steward pede sua aprovação (8204a4a8): …

Answer in any channel: **"aprovo"** / "pode enviar" to grant, **"nego"** / "não faça isso" to
deny. If several are pending, say which. Ask "o que está pendente?" to list them. An approval is
valid for that exact plan, once; pending requests expire after 48 h.

**The goal's standing agreement.** So you do not approve every delivery, the steward proposes a
**combinado** once: what it may do on its own, where and until when — by default only putting
versions of the deliverable in `workspace/<goal folder>/`, until the Prazo:

> 🔔 steward propõe um combinado (3f2a91c0), válido até 2026-12-24: …

Once approved, each delivery is a new dated file (`entregavel-AAAA-MM-DD.md`) with no further
question; anything outside it (another folder, another recipient) asks again. Creating or
changing capabilities is never part of one. Ask "quais combinados estão valendo?"; say
**"cancele o combinado"** to end it at once. It applies after you approve the Soul's new rule 2
(the assistant offers the review).

## 12. Budget

The steward has daily limits (cycles, workflows, tasks) and a list of capabilities it may use on
its own. Both are enforced outside the agent — by the workflow engine and the heartbeat — so the
steward cannot exceed them, whatever the LLM decides. The 📌 notes count too (3 a day). Ask "qual o orçamento de hoje?" to see what
is used and left. The limits live in `projects/kiwi/system/budget/plugin.json`.

## 13. New and improved capabilities

**Creating.** Ask "crie uma tool que …": the creator generates the code, has it reviewed,
builds it and tests it on an isolated kernel (**smoke test**) before installing — a broken tool
is never installed. The new capability is usable right away. When the steward finds a missing
tool, or the same sequence of steps done 3+ times, it asks your approval to create one. If the
creation fails, it asks for **one** second attempt, saying why; if that fails too, it tells you
(📌) and stops asking. Until the tool really exists it is not used: `budget_status` shows it under
`notCreated`, and a workflow naming it is refused.

**Improving (changing an existing one).** Two approvals:

1. The creator only **proposes** the change. It must pass the tool's **regression suite** (all
   the cases the old version passed) and keep every capability it had. You get a reviewable
   diff in `projects/kiwi/data/proposals/<id>/diff.txt` ("mostra o diff" asks the assistant to
   read and summarize it).
2. Applying the proposal is a second approval. It is refused if the installed version changed
   meanwhile; the gates run again; the replaced version is kept in `previous/` inside the
   proposal. If anything fails, the installed version stays as it was.

## 14. External tools (MCP servers)

Kiwi can use tools from any [MCP](https://modelcontextprotocol.io) server. Create
`projects/kiwi/data/mcp.json` in the usual MCP-client shape:

```json
{
  "mcpServers": {
    "notas": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-filesystem", "C:/Users/me/Notes"],
      "tools": ["read_file", "list_directory", "search_files"]
    }
  }
}
```

| Field | Meaning |
|---|---|
| `command`, `args`, `cwd` | How to start the server (stdio) |
| `env` | Variables given to the server |
| `envFrom` | Names of Kiwi's variables copied to the server (e.g. an API key). From MK8 1.0.6 on, also give each one to the `mcp` plugin: `MK8_ENV_GRANT=mcp:NAME` in `.env` |
| `tools` | Only these tools are bridged (recommended: read-only ones) |
| `tags` | Extra tags for the tools |
| `disabled` | `true` to keep the entry without starting it |

Each tool appears as `mcp.<server>.<tool>` (e.g. `mcp.notas.read_file`). The server gets only a
minimal environment — no access to Kiwi's socket or vault. A server that crashes is restarted up
to 3 times. MCP tools are not on the steward's allow-list: using them in the background needs
your approval.

## 15. Choosing the LLM provider

Each agent's `plugin.json` has an `llm` block. To switch provider, change `provider` and
`model`, and set that provider's key variable:

| `provider` | Key variable |
|---|---|
| `openrouter` (default in Kiwi) | `OPENROUTER_API_KEY` |
| `openai` | `OPENAI_API_KEY` |
| `anthropic` | `ANTHROPIC_API_KEY` |
| `gemini` | `GEMINI_API_KEY` |
| `nvidia` | `NVIDIA_API_KEY` |
| `groq` | `GROQ_API_KEY` |
| `mistral` | `MISTRAL_API_KEY` |
| `deepseek` | `DEEPSEEK_API_KEY` |
| `ollama` (local) | none |

Add **fallbacks** so an agent keeps working when its provider is down:

```json
"llm": { "provider": "openrouter", "model": "google/gemini-3.5-flash",
         "fallbacks": [ { "model": "meta-llama/llama-3.3-70b-instruct" },
                        { "provider": "groq", "model": "llama-3.3-70b-versatile" } ] }
```

Entries are tried in order; a failed one is skipped for 60 s; a fallback whose key is not set is
ignored.

## 16. Monitoring: dashboard, health, logs

- **Dashboard** — <http://127.0.0.1:8080>: live plugins, capabilities, events, blackboard, logs
  and request traces. **Workflows** is the team's board: each piece of background work (creating
  or changing a plugin, a problem with the troubleshooter, a multi-step task) with its tasks and
  **who holds it now and for how long** ("🔄 creator → agent.code.review · 3 min"). Localhost (`127.0.0.1`) validates `Host`/`Origin`; exposing it beyond
  loopback (or setting `MK8_DASHBOARD_AUTH=required`) enforces an ephemeral per-boot token
  (`/?token=…` or `Authorization: Bearer …`).
- **Health check** — `jbang mk8 health kiwi`: environment variables, kernel,
  registered capabilities, workspace.
- **MK8Builder** — `jbang mk8 builder kiwi` opens the application in a window, whether Kiwi is running
  or not. The **Map** shows the plugins as boxes; click one to see the ones it uses. The other tabs have
  the agents (model and prompt), the system plugins (options), the tools and the keys (where each is,
  never its value). In **Keys** you test the LLM key, and save or remove a key or variable of `.env`;
  in **Agents** you change the model, the fallback models and the token limit of each agent, and
  edit the files of its prompt (`persona.md` and the others), compared with the author's version; you
  can restore the original. In **System** you change the options of each plugin, with its README beside
  them; a value of another type (a text in place of a number, for example) is not saved. The window checks
  the type, not whether the value makes sense: that is in the README. If an update replaces your choice,
  Kiwi says so when it starts and the window shows the **Reapply** button. It all counts when Kiwi starts
  again. In **Install**, with Kiwi stopped, you search the plugins of mk8.tools and install, update or remove
  them. The package is checked (SHA-256), compiled and tested in a copy of the application, and only then the
  folder is replaced; if anything fails, nothing changes. The plugin's data and your choices are kept, also when
  it is removed. Core plugins, and one that another needs, are not removed. It opens in English or Portuguese, as the system; change it in **About**. It needs a screen: on a server, use `onboard` and `health`.
- **Command line** (with Kiwi running):
  ```bash
  jbang mk8 dev kiwi --prompt "qual a capital do Peru?"     # ask the assistant
  jbang mk8 dev kiwi --invoke tool.weather.get '{"city":"Lisboa"}'
  jbang mk8 dev kiwi --assert-capability chat.respond   # is it registered? A tool registers on its first use
  ```
- **Logs** — `projects/kiwi/logs/`: one file per component (`Assistant.log`, `Kernel.log`, …)
  holds everything it printed, errors and stack traces included; `system.log` puts the components
  that use the `Log` API (agents and system plugins) in one timeline.
- **How the team is doing** — `jbang mk8 report kiwi [--since YYYY-MM-DD]` reads
  one line per delegation from the logs and shows, per agent, how many requests it got, how many
  worked, were rejected in review, became a failure report, an error or a timeout, and how long
  they take; for the team, how long the chat was held waiting and the share of failures. An agent
  with half of its calls failing is flagged — changing its model or rewriting its prompt is your
  decision.
- **Lessons learned** — `equipe/licoes.md` in your workspace. When a case needed more than one try,
  the plugin creator or the troubleshooter append one line ("telegram: … → …"), and both read it
  before acting — the same mistake is not repeated. You can read and edit it; it is the team's
  notebook, so it is never sent to you as a file in the conversation.
- **Problems reach you** — anything Kiwi could not resolve (a refused key or token, an MCP server
  that does not start, a plugin that keeps crashing) is shown as **⚠️ source: message** in every
  conversation (console and Telegram), at start in the terminal, and handed to the steward, which
  records it in its journal (`bloqueio`) and proposes a fix when one is possible.

## 17. Where Kiwi keeps its data

| Path | Content | In git? |
|---|---|---|
| `projects/kiwi/mind/` | `Soul.md`, `User.md`, `Journal.md`, `Lessons.md` (the team's lessons), `goals/<folder>.md`, `summaries/<folder>.md`, journal index (an old `Goal.md` moves to `goals/` by itself) | no |
| `projects/kiwi/data/` | conversations (`sessions-*.db`), workflows, budget, approvals, incidents (`triage.json`), `mcp.json`, proposals | no |
| `projects/kiwi/workspace/` | files the agents produced for you | no |
| `projects/kiwi/scratch/` | agents' drafts (steward) | no |
| `projects/kiwi/logs/` | logs | no |
| `~/.kiwi/` | encrypted vault and its key | — |

Back up `mind/`, `data/` and `~/.kiwi/` to keep Kiwi's memory.

## 18. Environment variables

| Variable | Purpose |
|---|---|
| `OPENROUTER_API_KEY` (or another provider's) | LLM access |
| `BRAVE_API_KEY` | Web search (or keep it in the vault, [section 9](#9-secrets-api-keys-passwords)) |
| `TELEGRAM_BOT_TOKEN` / `TELEGRAM_ALLOWED_USERS` | Telegram channel / who may use it |
| `MK8_SOCKET` | Kernel socket (default `/tmp/mk8/kernel.sock`; `C:\tmp\mk8\kernel.sock` on Windows) |
| `MK8_DASHBOARD_HOST` / `MK8_DASHBOARD_PORT` | Dashboard address (default `127.0.0.1:8080`) |
| `MK8_DASHBOARD_AUTH` / `MK8_DASHBOARD_CORS` | Dashboard auth mode (`required`\|`none`, auto-required when exposed beyond loopback) and explicit allowed CORS origin |
| `MK8_ENV_GRANT` | Gives a plugin a variable its `plugin.json` does not declare: `plugin:NAME`, separated by commas; `*:NAME` for every plugin. Without it a plugin gets only what it declares (`--inherit-env` at start turns that off) |
| `MK8_BOOTSTRAP_SHA256` | Optional SHA-256 checksum for remote repo bootstrap zip |
| `MK8_EXTRA_SOURCES` / `MK8_EXTRA_INTERCEPTORS` / `MK8_STRICT_INTERCEPTORS` | Extra kernel interceptors, and `true` to refuse to boot when one does not load ([how](CREATE_INTERCEPTOR.md#loading-it-without-editing-the-platform)) |
| `MK8_AUDIT_FILE` | Where the optional `AuditInterceptor` writes (default `<logs>/audit.jsonl`) |
| `MK8_REGISTRY_URL` / `MK8_REGISTRY_TOKEN` | Another registry instead of `https://mk8.tools`, and the token that a private one asks for |
| `MK8_PQ_TLS` | Post-quantum HTTPS (hybrid key exchange X25519MLKEM768) on the connections agents and plugins open to the internet: on by default. A server that does not know it gets ordinary HTTPS, and certificates are checked the same way. `off` goes back to Java's own HTTPS. Pages opened in the browser use the browser's HTTPS |
| `MK8_MAX_MEMORY_SESSIONS` / `MK8_SESSION_PRUNE_INTERVAL` | Conversations each agent keeps in memory (default 1000, minimum 16; the others stay on disk) and after how many saves it prunes the old ones on disk (default 250; 0 turns it off) |
| `MK8_HEARTBEAT_SECONDS` | How often the heartbeat checks whether a steward cycle is due (default 900, minimum 10) |
| `MK8_BROWSER` | The browser that `tool.render` draws with and `tool.browser.fetch` (op:read) reads pages in and `tool.browser.session` acts: a channel (`msedge`, `chrome`) or a Chromium executable path (default: Edge, then Chrome) |
| `MK8_NET_ALLOW_PRIVATE` | `true` lets the browser and RSS tools reach `localhost` and private networks (testing against a local server only) |
| `MK8_MIND_DIR`, `MK8_WORKFLOW_DB`, `MK8_BUDGET_FILE`, `MK8_TRIAGE_FILE`, `MK8_MCP_CONFIG`, `MK8_WORKSPACE_DIR`, `MK8_SCRATCH_DIR`, `MK8_SESSIONS_DIR`, `MK8_VAULT_DIR`, `MK8_LOGS_DIR` | Move Kiwi's files (useful for a test instance) |

## 19. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| "a kernel is already running on …" | Another Kiwi uses this socket: `jbang mk8 stop`, or set another `MK8_SOCKET` |
| Start shows `[BOOT] WARNING: OPENROUTER_API_KEY is not set`, and Kiwi answers "I cannot reach my language model" | The LLM key is not set in *this* terminal: set it (section 2) and start again |
| Answers say the AI service is unavailable | Wrong model id or provider down — add `fallbacks` ([section 15](#15-choosing-the-llm-provider)); the cause is in `logs/<Agent>.log` |
| Kiwi answers "my language model provider refused the key" | The key is wrong, revoked or without credit: fix it and start again |
| Start shows `[BOOT] Telegram: … ERROR: Telegram refused TELEGRAM_BOT_TOKEN` | The bot token is wrong or was revoked: take the current one from @BotFather |
| Start shows `… another program is reading this bot (409 …)` | Another Kiwi (`jbang mk8 stop`) or a webhook uses the same bot |
| Kiwi starts and stays silent | It never speaks first: send it a message. Problems a plugin logs as `ERROR:` are shown at start; on Telegram, check `TELEGRAM_ALLOWED_USERS` |
| A note `⚠️ #N Precisa de você: …` | The triage recognized the problem (`system/triage/runbook.json`) and gives the step; "como está o #N?" shows what happened |
| First answer from a specialist is slow | It is compiled and started on first use; later calls are fast |
| A plugin fails to start on Windows right after boot | JBang cache collision; Boot retries twice. If it persists, run again with `--clean` |
| Telegram: the bot answers 🔒 that it only talks to people who were let in | Your own account: say *"connect Telegram"* in the console and use the link, or add the id it shows to `TELEGRAM_ALLOWED_USERS` and restart |
| The steward does nothing | Goal paused, no active goal, or today's budget is used up ("qual o orçamento de hoje?") |
| A created tool "already exists" | Kiwi never overwrites a tool silently; ask to *improve* it instead ([section 13](#13-new-and-improved-capabilities)) |
| See what happened | `projects/kiwi/logs/system.log`, or the dashboard's traces |
