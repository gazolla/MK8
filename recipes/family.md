# Kiwi Family — user manual

One Kiwi for a whole household. Everyone talks to it in their own private conversations — and,
if you like, in a group with all of you — and each person's things stay theirs: their files,
lists, reminders, e-mail and calendar. Kiwi keeps the shared things too: the family's shopping
list, medicines with confirmation, chores in turns, birthdays, secret santa, family polls and
messages between people (*recados*) with read receipts.

The admins (you, to start) run the house: they invite people, approve what is irreversible and
hold the keys. A child gets a gentler Kiwi with limits you set.

This recipe pins every plugin at a published version: `jbang mk8 new family` builds exactly this
Kiwi, checked, from [mk8.tools](https://mk8.tools).

> Kiwi speaks your language. The examples below are in Portuguese, as Kiwi's own texts are, with
> the English in brackets.

---

## 1. What you get

| Role | Plugins |
|---|---|
| **The house** | `family` (people, roles, invites, spaces, *recados*), `family-care` (medicines, chores, important dates), `family-decide` (secret santa, polls) |
| **The front door** | `assistant` — the agent everyone talks to; it knows who is talking |
| **The team** | `researcher`, `writer`, `planner`, `steward` (long-term goals), `troubleshooter` |
| **Channels** | `console` (the admin's terminal), `telegram` (everyone: private chats and a family group) |
| **Each person's own** | `gmail`, `gmail-watch`, `email-sender-tool`, `google-calendar` — every person connects their own account |
| **Tools** | `tool-lists` (shopping, pantry, "where is…"), `tool-vision` (photos), `tool-audio` (voice), `tool-search`, `tool-browser`, `tool-weather`, `tool-datetime`, `tool-filesystem`, `tool-render` |
| **Keeping it safe and running** | `vault`, `budget`, `workflow`, `heartbeat`, `triage`, `context`, `plugin-installer` + `mk8-registry`, `dashboard` |

Compared with the [`kiwi`](https://mk8.tools/recipes/kiwi) recipe, it adds the three family
plugins and leaves out what a household rarely needs: the plugin-making agents (`creator`,
`coder`), Discord, MCP, crypto prices, RSS and the calculator.

## 2. Install

Install MK8 first — the installer also builds a personal `kiwi`, which you may keep or ignore:

```powershell
irm https://mk8.tools/install.ps1 | iex             # Windows (PowerShell)
```
```bash
curl -fsSL https://mk8.tools/install.sh | bash      # macOS / Linux
```

Then build the family's Kiwi under a name of your choice:

```bash
mk8 new family home                 # from a clone of MK8: jbang mk8 new family home
```

`mk8 new` downloads every plugin from mk8.tools (its SHA-256 checked), compiles it, starts the new
Kiwi on its own and runs every plugin's regression cases; if anything fails, nothing is left
behind. Then it offers the onboarding:

| Key | Needed? | What for |
|---|---|---|
| `OPENROUTER_API_KEY` | **yes** | the language model ([openrouter.ai](https://openrouter.ai)) |
| `TELEGRAM_BOT_TOKEN` | **yes**, for a family | the house's bot (@BotFather → `/newbot`) |
| `TELEGRAM_ALLOWED_USERS` | **yes** | **your** Telegram id only — the others join by invite (section 4) |
| `BRAVE_API_KEY` | recommended | web search |

```bash
mk8 onboard home                    # run it again;  --check: only what is set and what is missing
mk8 start home                      # start it, with the console
mk8 stop                            # stop it
```

Only one Kiwi per bot: if you also run a personal `kiwi`, give it another bot.

## 3. The first time

Send your bot a message. You are the house's first person and its admin, called "Dono" [owner]
until you give your name ("meu nome no cadastro da casa é Carla" [my name in the house is
Carla]). Kiwi offers a short setup: how you like
answers, Kiwi's identity (the house's rules, which you approve) and, if you want, a first goal.

## 4. People

| You say (an admin) | What happens |
|---|---|
| "Convida a Ana" [invite Ana] | a one-time code (8 characters, 24 h). Ana sends `/entrar <code>` to the bot **in a private chat**, and she is in |
| "Convida o Pedro como admin" | an invite with the admin role |
| "Convida a Bia como criança" [as a child], then "a Bia nasceu em 2017" [Bia was born in 2017] | a child (section 6); with her birth year Kiwi talks to her for her age |
| "Quem está na casa?" [who is in the house?] | the people and their roles |
| "Tira o Pedro" [remove Pedro] | he is out at once — his conversations, routines included |

**Roles.** An **admin** runs the house: approvals, keys, installs, people, the house's rules. A
**membro** [member] uses everything that is theirs and the spaces they are in. A **criança**
[child] is a member with limits. A member who asks for something only an admin may do is told
so, and Kiwi offers to let an admin know.

**Spaces** are groups of people who share things: `familia` [family] for everyone, a project, the
kids. "Cria o espaço obra com a Carla e o Pedro" [create the space *obra* with Carla and Pedro].

**A family group.** Create a Telegram group with the bot and everyone, then an admin sends
`/espaco familia` in it: the group belongs to that space. In the group Kiwi answers whoever
called it, short, and only about the space's things; anything personal — "isso é pessoal, me
chama no privado" [that's personal, message me privately].

## 5. Everyday use

**Recados** [messages between people]

| You say | What happens |
|---|---|
| "Avisa o Pedro que o jantar é às 8" [tell Pedro dinner is at 8] | a *recado* in Pedro's private chat, with a 👍 Visto [seen] button; you are told when he sees it |
| "Manda por voz pra Ana: …" [send it to Ana by voice] | the same, spoken |
| "Tenho recado?" / "A Ana viu?" [any messages? / did Ana see it?] | your *recados*, and whether they were seen |

**Lists** — yours, or the space's with its name (`familia:compras`; in the family group, just
`compras`)

| You say | What happens |
|---|---|
| "Põe leite e pão na lista da família" [add milk and bread to the family list] | `familia:compras`, with who added it and when |
| "Comprei o leite" / "O que falta?" [bought the milk / what's missing?] | marked done / the open items |
| A photo of the fridge or of groceries | Kiwi lists what it sees and offers to update the pantry |
| "Guardei o passaporte na gaveta azul" / "Onde está o passaporte?" | a "where is…" list |
| "Monta o cardápio da semana" [plan the week's menu] | a menu, checked against the pantry, the missing items offered for the shopping list |

**Care**

| You say | What happens |
|---|---|
| "Lembra a vó do remédio às 8 e às 20; se ninguém confirmar, me avisa" [remind grandma of her medicine at 8 and 20; if nobody confirms, tell me] | 💊 at each time in the family space; 👍 Visto means taken; unconfirmed after 30 min → ⚠️ to you |
| "Rodízio da louça entre Ana e Pedro, todo dia às 20h" [dishes in turns, every day at 8 pm] | 🧹 to whose turn it is; "lavei a louça" [I did the dishes] scores a point; "quem está ganhando?" [who's winning?] |
| "Aniversário da vó dia 3 de maio de 1948" [grandma's birthday] | 🎂 7 days, 1 day and on the day, with her age |
| "Me lembra da reunião da escola dia 20" / "o boleto da luz vence dia 10" | a reminder for you — Kiwi never pays anything, nor asks for a card |

**Deciding together**

| You say | What happens |
|---|---|
| "Organiza o amigo secreto da família, sem a Ana e o Pedro se tirarem" [secret santa, Ana and Pedro not drawing each other] | each person is told **only their own** match, in private — not even the organizer sees the draw. "Quem eu tirei?" [who did I draw?] in private |
| "Pergunta pra família onde passar o Natal" [ask the family where to spend Christmas] | a private poll: each one answers in private (24 h), the result counts votes, never who voted what |
| "Pizza ou japonês hoje?" in the group | a quick vote (60 min) |
| "O que a família decidiu?" [what did the family decide?] | a short summary of the result |

**Each person's own e-mail and calendar.** "Conecta meu e-mail" [connect my e-mail] / "conecta
minha agenda" [connect my calendar] — in a private chat; the key is kept as that person's, and
nobody else's Kiwi uses it. "O que está conectado?" [what is connected?] /
"desconecta meu e-mail" [disconnect my e-mail].

**The family's memory.** "Lembra que a vacina do Rex é em março" [remember Rex's vaccine is in
March], said in the group or "da família" [for the family] — later, "quando é a vacina do Rex?"
[when is Rex's vaccine?]. "Quero um resumo da semana da família" [a weekly family summary] sets a
routine that sends one to everyone.

## 6. A child

A person with the role `criança` is never an admin, and gets:

- **Gentle talk**: simple words for her age, nothing adult or scary; serious things (health,
  fear, someone bothering her) gently taken to her guardians.
- **No sending outside the house** (by default): e-mail, calendar invites and the like are
  refused for her — Kiwi says "peça para <guardian>" [ask <guardian>] and offers to leave the
  guardian a *recado* with what she wants.
- **Quiet hours** (21:00–07:00 by default): her messages then get "🌙 Hora de descansar" [time to
  rest]; *recados* to her still arrive.
- **Guardians**: the house's admins, unless you name others (adults who share a space with her).

An admin changes them in words: "a Bia pode usar até as 21h30" [Bia may use it until 21:30],
"sem horário de descanso para a Bia" [no quiet hours for Bia], "tira a Bia da internet também"
[keep Bia off the open web too], "os responsáveis da Bia são a Carla e o Pedro" [Bia's guardians
are Carla and Pedro].

## 7. Privacy, in short

- Each person's files, lists, goals, reminders, e-mail and calendar are theirs alone.
- A space's things are seen by its members only.
- Kiwi never talks about one person to another, and in a group nothing personal is said.
- Approvals, keys, installs and people are admin things, and only in private.
- The checks are not only the assistant's good manners: the kernel refuses what a person may not
  do, whatever the language model decides.

## 8. Troubleshooting

| Symptom | Fix |
|---|---|
| Someone gets "Access denied" | they have not joined: an admin invites them, they send `/entrar <code>` in a **private** chat |
| "/entrar" refused | the code is wrong, used or older than 24 h (five wrong tries in an hour are blocked): ask for a new invite |
| A member asks to approve or install | only an admin can; Kiwi offers to tell one |
| The group answers "isso é no privado" [that's for private] | approvals, keys and personal things are never done in a group |
| Telegram: "another program is reading this bot (409)" | another Kiwi uses the same bot: stop it, or give it another bot |
| Something else | `mk8 health home`, and `projects/home/logs/` |

The full [User Manual](https://github.com/gazolla/MK8/blob/main/docs/en/USER_MANUAL.md) covers
Kiwi in detail; the [family design](https://github.com/gazolla/MK8/blob/main/docs/kiwi/family-design.md)
(Portuguese) explains how the house works inside.

---

## 9. For developers: verifying a build

What was run to accept this recipe, from a clone of MK8. The tests that use a real language model
read the keys from a `.env` at the MK8 root (git ignores it): put **only** `OPENROUTER_API_KEY`
and `BRAVE_API_KEY` there — never your Telegram token, or a test Kiwi would read your bot's
messages and take them from your real Kiwi.

**Never run these next to a live Kiwi** (`jbang mk8 stop` first).

```bash
jbang mk8 new family t-check --no-onboard   # build from mk8.tools and verify: compile, isolated start, every regression case
jbang tests/Setup.java                      # projects/t-kiwi from the kiwi and family recipes (the plugin tests compile against it)
jbang tests/FamilyTests.java                # the house: people, invites, spaces, groups, recados, a child, and the leak tests
jbang tests/AccessTests.java                # the kernel's access policy: guarded capabilities, deny by tag
jbang tests/CareTests.java                  # medicines, chores, important dates
jbang tests/DecideTests.java                # secret santa and polls — nobody sees what is not theirs
jbang tests/ListsTests.java                 # lists in a person's and a space's areas
jbang tests/ChannelTests.java               # the channels: who gets in, groups, quiet hours
jbang tests/Smoke.java                      # Setup, build every file, run every demo project
jbang tests/RoutingEval.java                # live: where the assistant sends each request (real model, several minutes; on t-kiwi)
jbang mk8 health t-check
jbang mk8 dev t-check --assert-capability person.list
```

Every suite at once (bash):

```bash
for f in tests/*Tests.java; do jbang "$f" > "$(basename "$f" .java).log" 2>&1 && echo "OK   $f" || echo "FAIL $f"; done
```

A plugin's own gates — the plugin installer builds it and runs its regression cases on an
isolated kernel — run for each plugin before it reaches mk8.tools and again when you install it.
