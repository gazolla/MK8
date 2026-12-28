# Kiwi Capability Map

English · [Português](../pt/CAPABILITY_MAP.md)

The reference Kiwi is the `kiwi` recipe 1.1.22: 37 plugins, 9 of them agents. This manual shows how the
capabilities come together to serve a request: which ones take part, in what order they are called and
what reaches the owner. Requests ready to copy are in the [Request Examples](PROMPTS.md); the commands, in
the [Command Manual](COMMANDS.md).

**How to read the sequences.** `→` means "then"; `+` means "at the same time or in any order"; `[ ]` marks
a step that happens only when needed. A model decides, guided by the agents' cards: the sequence is the
expected one, not a fixed script. The one for the [article](#1-article-or-report) was checked against the
log of a real run; the others come from the cards, the agents' texts and the plugins' code.

## It always starts the same way

1. The message arrives through a channel (Console or Telegram) at the `assistant` (`chat.respond`).
2. It reads the memory and the team's lessons: `context.load`.
3. It chooses a route:

| Route | When | What it does |
|---|---|---|
| Conversation | opinion, an explanation with no fresh fact | answers, no tool |
| Quick fact | one tool answers it alone | calls that tool |
| Plugin route | a reminder, a routine | does what the tool's description says |
| Proposal | "apply proposal p-…" | applies or rolls back; the owner's message is the approval |
| Team | the work is a colleague's | calls the colleague by its card |
| Another way | nothing fits, or something failed | calls the `troubleshooter` with the whole error |

**Work in the background.** Research, writing, creating plugins and solving problems take time. Then the
assistant does not wait: `system.workflow.submit` → `budget.authorize` → the agent works → the result
comes back as a new message → the assistant answers. The conversation stays free meanwhile.

## The contexts at a glance

| Context | Who leads | Central capabilities |
|---|---|---|
| [1. Article or report](#1-article-or-report) | assistant → researcher → writer | `agent.research`, `agent.write`, `tool.render` |
| [2. Research with sources](#2-research-with-sources) | researcher | `tool.search.query`, `tool.browser.fetch` |
| [3. Quick fact](#3-quick-fact) | assistant | `tool.weather.get`, `tool.datetime.now`, `tool.crypto.quote` |
| [4. Numbers, charts and diagrams](#4-numbers-charts-and-diagrams) | researcher + assistant | `tool.compute`, `tool.render` |
| [5. Several steps at once](#5-several-steps-at-once) | planner | `agent.plan`, `system.workflow.submit` |
| [6. Reminders and routines](#6-reminders-and-routines) | assistant | `system.workflow.routine.save` |
| [7. E-mail](#7-e-mail) | assistant | `tool.gmail.*`, `system.gmail.watch.*` |
| [8. Voice](#8-voice) | channel | `tool.audio.transcribe`, `tool.audio.speak` |
| [9. Photos, files and lists](#9-photos-files-and-lists) | assistant | `tool.vision.*`, `tool.filesystem.op`, `lists.*` |
| [10. Doing something on a site](#10-doing-something-on-a-site) | operator | `tool.browser.session`, `tool.browser.commit` |
| [11. Watching a page](#11-watching-a-page) | assistant | `tool.browser.watch` |
| [12. Long-term goal](#12-long-term-goal) | steward | `context.goal.status`, `budget.approval.request` |
| [13. Creating or changing a plugin](#13-creating-or-changing-a-plugin) | creator → coder | `agent.code.generate`, `tool.plugin.install` |
| [14. Installing from the registry](#14-installing-from-the-registry) | assistant | `tool.registry.search`, `tool.plugin.install` |
| [15. Keys and accounts](#15-keys-and-accounts) | assistant + channel | `secret.request` |
| [16. Problems and health](#16-problems-and-health) | troubleshooter | `system.health`, `system.logs.tail` |

## 1. Article or report

**Request:** "Write an article about generative AI, with sources, as a PDF."

**Who does what.** The `writer` does not research: it receives the findings. That is why the `researcher`
comes first.

| Step | Who | Capability | What for |
|---|---|---|---|
| 1 | assistant | `context.load` | memory and lessons |
| 2 | assistant | `tool.filesystem.op` (`ls`) | is there already a recent article like it? |
| 3 | assistant | `system.workflow.submit` → `agent.research` | research in the background |
| 4 | researcher | `context.load` | lessons about the topic |
| 5 | researcher | `tool.search.query` (once or more) | find the sources |
| 6 | researcher | `tool.browser.fetch` (`read`) + [`tool.datetime.now`] + [`tool.rss.fetch`] | read the best pages |
| 7 | assistant | receives the findings | a new message in the conversation |
| 8 | assistant | `system.workflow.submit` → `agent.write` | writing in the background, with the findings |
| 9 | writer | `tool.filesystem.op` (`read`) | read the document template |
| 10 | writer | `tool.filesystem.op` (`write`, [`append`]) | save the text |
| 11 | writer | [`tool.render`], [`tool.compute`], [`agent.research`] | a figure, a calculation or a missing fact |
| 12 | assistant | `tool.filesystem.op` (`touch`) | deliver the file |
| 13 | channel | `tool.render` | make the PDF and send it |

**The owner receives** the file in the workspace and in the channel, with a one-line summary.

**Checked against a real run** (Kiwi on Telegram, 2026-12-27): from request to delivery, under two minutes.
That time the research was split in two and none of the optional steps in row 11 was used.

**If something is missing**, the document comes out with a "Missing:" part and the assistant says in one
line what it was.

## 2. Research with sources

**Request:** "What changed in Java 26?"

**Sequence:** `agent.research` → `context.load` → `tool.search.query` → `tool.browser.fetch` (`read`) on two
or three pages → [`tool.rss.fetch`] for news → [`tool.browser.fetch` (`download`) → `tool.compute`] when
there is data to calculate.

**The owner receives** the answer with its sources. The researcher does not write documents or call
colleagues.

## 3. Quick fact

**Request:** "Will it rain tomorrow in Curitiba?"

| Subject | Capability |
|---|---|
| weather, up to 16 days ahead | `tool.weather.get` |
| date and time | `tool.datetime.now` |
| cryptocurrency price | `tool.crypto.quote` |
| exact calculation | `tool.compute` |

**Sequence:** one call and the answer, no colleague.

## 4. Numbers, charts and diagrams

**Request:** "Make a chart of bitcoin over the last 30 days, with the exact change."

**Sequence:** `agent.research` → `tool.browser.fetch` (`download`) keeps the series in a file →
`tool.compute` calculates → `tool.render` draws → the channel delivers the image.

Only the result enters the conversation: the data stays in the file. A diagram described in words goes
straight to `tool.render`.

## 5. Several steps at once

**Request:** "Research Lisbon, Porto and Madrid in parallel and write a comparison."

**Sequence:** `agent.plan` returns the plan → `system.workflow.submit` with the plan unchanged → three
`agent.research` at the same time → `agent.write` with the three results → the assistant summarizes.

**How it differs from the article:** in context 1 the assistant links research to writing step by step. Here
the whole plan is made first, and the workflow engine passes one task's result to the next
(`{{T1.output.result}}`). The planner takes part only when there are independent pieces or the owner asks for
"in parallel". Follow it with `system.workflow.status`; stop it with `system.workflow.cancel`.

## 6. Reminders and routines

**Request:** "Remind me tomorrow at 8 to call the bank." / "Every day at 7, send me the forecast."

| Kind | Sequence |
|---|---|
| Reminder | [`tool.datetime.now`] → `system.workflow.routine.save` with `onceAt`; gone after it runs |
| Routine | `system.workflow.routine.save` with `at` or `everyHours` → [`system.workflow.routine.run`] to test |
| See and delete | `system.workflow.routine.list` · `system.workflow.routine.delete` |

A routine is scheduled without a model, so it spends nothing on one (unless a step is an agent). Three
failures in a row suspend it; saving it again resumes it.

## 7. E-mail

**Request:** "How is my e-mail?" / "Tell João I accept."

| Goal | Sequence |
|---|---|
| Summary | `tool.gmail.digest` |
| Find and read | `tool.gmail.search` → `tool.gmail.read` → [`tool.gmail.attachments`] |
| Reply | `tool.gmail.search` → `tool.gmail.read` → `tool.gmail.reply` with `draft` → the owner confirms → sending |
| Write or forward | `tool.gmail.send` · `tool.gmail.forward` |
| Tidy up | `tool.gmail.labels` · `tool.gmail.organize` · `tool.gmail.unsubscribe` |
| Be told | `system.gmail.watch.status` · `system.gmail.watch.config` · `system.gmail.watch.mute` |
| Without Gmail | `tool.email.send` (one recipient at a time) |

Sending cannot be undone: without a text and recipient the owner already approved, the way is a draft.

## 8. Voice

**Request:** a voice message on Telegram.

**Sequence:** the channel calls `tool.audio.transcribe` → the conversation goes on as if it were typed → the
channel also answers in audio. For an audio asked for in text ("read this aloud…"), the assistant calls
`tool.audio.speak`.

## 9. Photos, files and lists

**Request:** the photo of a receipt with "how much was it?", or "put milk on the shopping list".

| Goal | Sequence |
|---|---|
| Understand a photo | `tool.vision.describe` |
| Take data from images | `tool.vision.extract` → [`tool.compute`] |
| From photo to list | `tool.vision.describe` → `lists.add` |
| Lists | `lists.show` · `lists.find` · `lists.done` · `lists.remove` |
| Files | `tool.filesystem.op` with `ls`, `read`, `write`, `append`, `delete` |

## 10. Doing something on a site

**Request:** "Fill in the registration form on site X with this data."

1. The owner allows the site once ("you may act on X"): `tool.browser.sites`.
2. `agent.operate` opens the page and works: `tool.browser.session` (`open`, `type`, `click`…).
3. [`tool.browser.login`] when the site asks to sign in; the password never goes through the model.
4. Before the step that cannot be undone, the operator stops at `prepare` and answers READY, with a summary
   and a screenshot.
5. The assistant asks "May I confirm?".
6. On the yes: `system.workflow.submit` → `tool.browser.commit`.

**To repeat it later:** `tool.browser.routine` keeps the steps; `tool.browser.replay` does them again without
a model, once or on a schedule set by `system.workflow.routine.save`.

## 11. Watching a page

**Request:** "Tell me when this product goes below 300."

**Sequence:** `tool.browser.watch` (`add`) with the address and the condition → periodic checks without a
model → a note to the owner when the condition is met.

## 12. Long-term goal

**Request:** "Follow the battery market until March and tell me what matters."

**When recording it:** `agent.steward` (`set_goal`) → `context.save` → the assistant confirms.

**At each cycle, on its own** (the `heartbeat` calls when the time comes):

`agent.steward` (`cycle`) → `context.status` + `context.load` + `budget.status` + `budget.approval.list` →
one step that can be undone, through `system.workflow.submit` → `context.save` → [`owner.inform`].

**When the step cannot be undone:** `budget.approval.request` → 🔔 to the owner → `budget.approval.decide` →
`system.workflow.submit` with the approval, valid only for that exact plan. `budget.approval.revoke` cancels
an agreement.

**To close it:** `context.goal.status` → `agent.steward` (`close`) → `context.goal.archive`. The finished
material goes to the owner with `tool.workspace.promote`.

## 13. Creating or changing a plugin

**Request:** "Create a tool that looks up postal codes."

**Create:** `agent.create` → [`agent.research`, if there is an external API] → `agent.code.generate` →
`agent.code.review` → `tool.plugin.install`. Up to three attempts; what was learned goes to the lessons with
`context.save`.

**Change an existing one:** the same start, reading the current version first → `tool.plugin.propose` with
the difference and the tests → **the owner says "apply proposal p-…"** → `tool.plugin.apply`. If something
gets worse, `tool.plugin.rollback`. The `evolver` follows the outcome: `system.evolver.status`.

## 14. Installing from the registry

**Request:** "Is there a plugin for Notion?"

**Sequence:** `tool.registry.search` → `tool.registry.inspect` → `tool.registry.fetch` (downloads and checks
the SHA-256, installing nothing) → the owner confirms → `system.workflow.submit` → `tool.plugin.install` →
[`secret.request`]. What the plugin requires comes along, with the same confirmation.

**Others:** `tool.plugin.check` builds and tests a plugin without installing it; `tool.plugin.remove` removes;
`tool.registry.publish` publishes a plugin of yours, only with confirmation. External MCP servers show in
`system.mcp.status`.

## 15. Keys and accounts

**Request:** none: it happens when a tool says a key is missing.

**Sequence:** the tool answers that the key is missing → `secret.request` → the channel captures the next
message and deletes it from the screen when it can → `secret.set` in the vault → the assistant repeats the
original request.

The value never goes through the model. `secret.connections` shows the connected accounts; `secret.forget`
disconnects one. Telegram is connected with `system.telegram.setup`.

## 16. Problems and health

**Request:** "Is everything fine?" / "Why did the routine fail?"

| Goal | Sequence |
|---|---|
| How the system is | `system.health` |
| What happened in the incident | `system.triage.incidents` → [`system.logs.tail`] |
| Something failed | `agent.troubleshoot` → reads the error and the log → tries another way → answers resolved, proposal or "up to the owner" |
| A plugin is down | `system.logs.tail` → `system.triage.restart` (once) → `system.health` |
| Close or teach | `system.triage.resolve` · `system.triage.learn` |
| Fewer notes | `system.triage.level` |

## Every capability, by group

🔒 is guarded: in a conversation, only those the access policy allows may call it. The `kiwi` recipe has no
such policy (`family` does), so there the mark stops no one. ⚙ is for internal use: not every agent sees it.

| Group | Capabilities |
|---|---|
| Agents | `chat.respond` ⚙, `agent.research`, `agent.write`, `agent.plan`, `agent.operate`, `agent.create`, `agent.code.generate` ⚙, `agent.code.review` ⚙, `agent.steward`, `agent.troubleshoot` |
| Memory and goals | `context.status`, `context.load`, `context.save`, `context.search`, `context.goal.status`, `context.goal.archive` |
| Budget and approvals | `budget.authorize` ⚙, `budget.status`, `budget.approval.request`, `budget.approval.list`, `budget.approval.decide` 🔒, `budget.approval.revoke` 🔒, `owner.inform` |
| Workflows and routines | `system.workflow.submit`, `system.workflow.status`, `system.workflow.patterns`, `system.workflow.cancel`, `system.workflow.routine.save`, `system.workflow.routine.list`, `system.workflow.routine.run`, `system.workflow.routine.delete` |
| Web | `tool.search.query` ⚙, `tool.rss.fetch`, `tool.browser.fetch` ⚙, `tool.browser.session` ⚙, `tool.browser.commit` 🔒⚙, `tool.browser.sites` 🔒, `tool.browser.login` 🔒, `tool.browser.routine` ⚙, `tool.browser.replay` 🔒⚙, `tool.browser.watch` |
| Lookups | `tool.weather.get`, `tool.datetime.now`, `tool.crypto.quote` |
| Data and documents | `tool.compute`, `tool.render`, `tool.filesystem.op`, `tool.workspace.promote` |
| Lists | `lists.add`, `lists.done`, `lists.remove`, `lists.show`, `lists.find` |
| Voice and image | `tool.audio.transcribe`, `tool.audio.speak`, `tool.vision.describe`, `tool.vision.extract` |
| E-mail | `tool.gmail.search`, `tool.gmail.read`, `tool.gmail.send`, `tool.gmail.reply`, `tool.gmail.forward`, `tool.gmail.organize`, `tool.gmail.labels`, `tool.gmail.attachments`, `tool.gmail.digest`, `tool.gmail.unsubscribe`, `tool.email.send`, `system.gmail.watch.status`, `system.gmail.watch.mute`, `system.gmail.watch.config` |
| Telegram | `system.telegram.send`, `system.telegram.setup` |
| Secrets | `secret.set` ⚙, `secret.get` ⚙, `secret.take` ⚙, `secret.has` ⚙, `secret.request`, `secret.connections`, `secret.forget` |
| Plugins and registry | `tool.plugin.install` 🔒⚙, `tool.plugin.propose` ⚙, `tool.plugin.apply` 🔒⚙, `tool.plugin.rollback` 🔒⚙, `tool.plugin.proposals`, `tool.plugin.remove` 🔒⚙, `tool.plugin.check` ⚙, `tool.registry.search`, `tool.registry.inspect`, `tool.registry.fetch`, `tool.registry.publish`, `system.mcp.status`, `system.evolver.status` |
| Health | `system.health`, `system.logs.tail`, `system.triage.incidents`, `system.triage.level`, `system.triage.learn`, `system.triage.resolve`, `system.triage.restart` |

To see those of your application: `jbang mk8 inspect kiwi`. The kernel adds `system.capability.list`,
`system.plugin.list` and `system.plugin.restart`.

**Outside the `kiwi` recipe**, installable from the registry: Google Calendar, Discord, GitHub, Notion, PDF
and databases, among others. The family has a recipe of its own, `family`.
