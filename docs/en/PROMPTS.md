# Request Examples

A list of ready-to-use requests to use and test Kiwi, with what each one should do. Ask in your own
words: these are only examples, and the assistant decides who does the work. How each part works
is in the [User Manual](USER_MANUAL.md). The examples are in Portuguese, the language of Kiwi's
own routing examples, with the meaning in brackets; asking in English works the same way.

**Contents**

1. [Channel commands](#1-channel-commands)
2. [Setup and preferences](#2-setup-and-preferences)
3. [Quick answers](#3-quick-answers)
4. [Research](#4-research)
5. [Writing](#5-writing)
6. [Multi-step tasks](#6-multi-step-tasks)
7. [Files and the workspace](#7-files-and-the-workspace)
8. [Email and secrets](#8-email-and-secrets)
9. [New and improved capabilities](#9-new-and-improved-capabilities)
10. [External tools (MCP)](#10-external-tools-mcp)
11. [Long-term goals: autonomy levels D0 to D4](#11-long-term-goals-autonomy-levels-d0-to-d4)
12. [Approvals, agreements and budget](#12-approvals-agreements-and-budget)
13. [When the direct way does not work](#13-when-the-direct-way-does-not-work)

---

## 1. Channel commands

They work in the console and in Telegram ([manual section 5](USER_MANUAL.md#5-talking-to-kiwi)).

| Request | What happens |
|---|---|
| `/help` | Lists the commands |
| `/reset` | Starts a new conversation; the assistant forgets this one's history |
| `/cancel` | Gives up typing a secret asked for with 🔐 |
| `/quit` | Exits and stops Kiwi (console only) |

The console has others, such as `/status` and `/budget`: see the [Command Manual](COMMANDS.md#4-commands-inside-the-conversation).

## 2. Setup and preferences

| Request | What happens |
|---|---|
| `/config` or "Quero mudar minhas preferências" [I want to change my preferences] | Opens the guided setup: about you, Kiwi's identity and an optional goal |
| "Prefiro respostas curtas" [I prefer short answers] | Recorded as a lasting fact; every answer follows it |
| "Moro em Curitiba" [I live in Curitiba] | Recorded; weather and time use your city when you name no other |
| "Quem é você?" / "Quais são seus valores e regras?" [Who are you? / What are your values and rules?] | Summarizes Kiwi's mission, values and rules (the Soul) |
| "Sim" [yes] when it offers to review the Soul's new rules, then "aprovo" [I approve] | Shows only what changed in a new Kiwi version; the new rules apply after your "aprovo" |

A one-off request ("answer in English today") is not recorded.

## 3. Quick answers

The assistant answers itself, with a tool.

| Request | Tool |
|---|---|
| "Que horas são em Tóquio?" [What time is it in Tokyo?] / "Que dia da semana cai 25/12?" [What weekday is Dec 25?] | date and time |
| "Vai chover em Curitiba amanhã?" [Will it rain in Curitiba tomorrow?] / "Previsão para Florianópolis de sexta a domingo" [Forecast for Florianópolis, Friday to Sunday] | weather |
| "Quanto está o Bitcoin em reais?" [Bitcoin price in reais?] / "Cotação do ETH e do SOL" [ETH and SOL quotes] | crypto quote |
| "Últimas notícias do g1" [Latest news from g1] / "O que saiu hoje no blog do Martin Fowler?" [What is new on Martin Fowler's blog?] | news through RSS |
| "Me avise para comprar pão daqui a dois minutos" [Remind me to buy bread in two minutes] / "Me lembre amanhã às 8h de pagar a luz" [Remind me tomorrow at 8 to pay the power bill] | one-time reminder: at that time "📌 assistant: ⏰ Lembrete: …" arrives, and it deletes itself |

## 4. Research

The **researcher** uses web search (pages, images and news) and the browser (a real one, that opens even sites that refuse robots), and answers
with sources.

| Request | What happens |
|---|---|
| "Pesquise os melhores notebooks para programar até R$ 7.000 e me dê as fontes" [Research the best laptops for programming up to R$ 7,000, with sources] | A comparison with links |
| "Mostre uma foto do BYD Seal" [Show a photo of the BYD Seal] / "Encontre o cartaz oficial da série X" [Find the official poster of series X] | Direct image URLs; in Telegram the image arrives as a photo |
| "Quais as notícias desta semana sobre IA na regulação europeia?" [This week's news on AI regulation in Europe?] | News search with dates |
| "Leia esta página e resuma: https://…" [Read this page and summarize it] | Opens the page (public internet only) and summarizes it |

## 5. Writing

The **writer** writes Markdown and saves the file in the workspace. In Telegram the document also
arrives as a PDF. Charts and diagrams are written as text (Vega-Lite, Mermaid) and drawn by
`tool.render`: they arrive as images, and inside the document when they belong to it.

| Request | What happens |
|---|---|
| "Escreva um relatório comparando SQLite e PostgreSQL para apps pequenos" [Write a report comparing SQLite and PostgreSQL for small apps] | Researches, writes and saves `workspace/<name>.md` |
| "Faça um artigo de blog sobre microkernels, com fontes" [Write a blog post about microkernels, with sources] | Same, with the sources at the end |
| "Gere um gráfico da cotação do bitcoin nos últimos 30 dias" [Chart the bitcoin price over the last 30 days] | The daily series (with its source) becomes a Vega-Lite chart; it arrives as an image, with the change in the answer |
| "Desenhe um diagrama do fluxo de aprovação de compras" [Draw a diagram of the purchase approval flow] | A Mermaid diagram; it arrives as an image |
| "Qual foi a variação do bitcoin em 30 dias e a média dos fechamentos? Números exatos" [Bitcoin's change over 30 days and the average close, exact numbers] | The series is downloaded to a file and a short program (`tool.compute`) computes; only the result enters the conversation |
| (a voice message in Telegram) | Transcribed (`tool.audio.transcribe`), echoed as "🎤 …" and handled as if typed; the answer also comes as a voice message |
| "Leia em voz alta um resumo das notícias de hoje" [Read today's news summary aloud] | The summary is said by `tool.audio.speak` and arrives as an MP3 |

## 6. Multi-step tasks

The **planner** turns the request into a workflow: steps that depend on each other, some in
parallel. Long tasks keep running in the background: a "still working" message arrives, and the
answer comes in the same conversation.

| Request | What happens |
|---|---|
| "Pesquise o clima de Lisboa, Porto e Madri na semana que vem e escreva um resumo comparando" [Next week's weather in Lisbon, Porto and Madrid, with a comparison] | Three lookups in parallel, then the summary |
| "Busque as notícias de hoje sobre Bitcoin, pegue a cotação atual e me mande um relatório por e-mail" [Today's Bitcoin news and price, emailed as a report] | News and quote, a report; sending asks for approval 🔔 |

## 7. Files and the workspace

Agents write only to `projects/kiwi/workspace/`
([manual section 8](USER_MANUAL.md#8-files-and-the-workspace)).

| Request | What happens |
|---|---|
| "Liste os arquivos do workspace" [List the workspace files] | Lists them |
| "Leia o relatorio.md" [Read relatorio.md] | Shows the content |
| "Crie um arquivo notas.md com …" [Create notas.md with …] / "Acrescente esta linha ao notas.md" [Append this line to notas.md] | Writes in the workspace |
| "Apague o rascunho.md do workspace" [Delete rascunho.md from the workspace] | Deletes the file |
| "Baixe este PDF para o workspace: https://…" [Download this PDF to the workspace] | Saves the file (up to 100 MB; public internet only) |
| "Leia o README do projeto e me explique a arquitetura" [Read the project README and explain the architecture] | Reading the repository is allowed; Kiwi's private state is not |

## 8. Email and secrets

| Request | What happens |
|---|---|
| "Mande o relatorio.md para fulano@exemplo.com" [Send relatorio.md to someone@example.com] | One recipient, attachment from the workspace only. The first time, Kiwi asks with 🔐 for the sender and the app password |
| (the message after 🔐) | Goes straight to the encrypted vault and is never shown to the LLM ([manual section 9](USER_MANUAL.md#9-secrets-api-keys-passwords)) |
| `/cancel` | Gives up the requested secret |

## 9. New and improved capabilities

The **creator** (with the coder) generates, reviews, builds and tests in an isolated kernel before
installing ([manual section 13](USER_MANUAL.md#13-new-and-improved-capabilities)).

| Request | What happens |
|---|---|
| "Crie uma tool que converte temperaturas entre Celsius e Fahrenheit" [Create a tool that converts Celsius and Fahrenheit] | Installs the tool; try "Converta 30 °C para Fahrenheit" |
| "Crie uma tool que calcula dias úteis entre duas datas" [Create a tool that counts business days between two dates] | Same |
| "Melhore a tool de temperatura para aceitar Kelvin" [Improve the temperature tool to accept Kelvin] | Only **proposes**: passes the regression suite and produces a diff |
| "Mostra o diff" [Show the diff] | The assistant reads and summarizes the proposal's diff |
| "aprovo" (generate), then "aprovo" (apply) | Applies it; try "Converta 300 K para Celsius". If the tool changed in between, applying is refused |

## 10. External tools (MCP)

They work only with an MCP server configured
([manual section 14](USER_MANUAL.md#14-external-tools-mcp-servers)).

| Request | What happens |
|---|---|
| "Leia minhas notas em …" [Read my notes in …] / "Liste os arquivos da pasta X" [List the files in folder X] | The assistant uses the MCP server's tool |

## 11. Long-term goals: autonomy levels D0 to D4

The **steward** keeps goals that take weeks or months
([manual section 10](USER_MANUAL.md#10-long-term-goals-and-the-steward)). It acts in autonomy
levels: **D0** only proposes, **D1** takes reversible steps on its own, **D2** takes irreversible
ones only with approval, **D3** creates new capabilities with approval, **D4** changes existing
capabilities with two approvals.

To test without waiting for the goal's Rhythm, edit the `Próximo ciclo:` line in
`mind/goals/<folder>.md` to a time already past: the heartbeat runs the cycle next.

### D0 — only proposes

| Request | What happens |
|---|---|
| "Novo objetivo: quero comprar um notebook para programar até R$ 7.000 até 20/12. Vigie o preço em 3 lojas." [New goal: buy a programming laptop up to R$ 7,000 by Dec 20; watch the price in 3 stores] | A contract with Deadline, Rhythm, Deliverables, Watch and milestones; what you did not say comes "(proposto)" |
| "Qual o próximo passo?" [What is the next step?] / "Monte um plano" [Make a plan] | A step-by-step plan, nothing executed |
| "Como vai o objetivo?" [How is the goal going?] | Progress by milestones, latest observations and the next step |
| "O que já tentamos sobre notebooks?" [What have we tried about laptops?] | Journal search |
| "Pause meu objetivo" / "Retome o objetivo" [Pause / resume my goal] | Stops / resumes the cycles |
| "Mais um objetivo: aprender Rust até março" [One more goal: learn Rust by March] | Another goal, with its own folder |
| "Como vão meus objetivos?" [How are my goals?] | One line per goal |
| "Pause a viagem" [Pause the trip] (with several goals) | Applies only to that goal; if ambiguous, the assistant asks |

### D1 — reversible steps on its own

| Request | What happens |
|---|---|
| (bring `Próximo ciclo` forward) | One small step: a search or lookup, recorded in `scratch/steward/<folder>/observacoes.csv` and `entregavel.md` |
| "Novo objetivo: acompanhar a cotação diária do BTC até o fim do mês; me avise se cair mais de 5%" [New goal: track BTC daily until month end; tell me if it drops over 5%] | The steward creates a **routine**, which collects on its own, with no LLM |
| "Quais rotinas estão rodando?" [Which routines are running?] | Name, schedule, last run and status |
| "Pare a rotina X" [Stop routine X] | Deletes the routine |
| (a Watch rule triggers) | A 📌 note in every conversation, at most 3 a day |

### D2 — irreversible only with approval

| Request | What happens |
|---|---|
| "Traga o entregável" [Bring the deliverable] | The deliverable moves from the steward's scratch to your workspace |
| "Mande o entregável para o meu e-mail" [Email me the deliverable] | An approval request 🔔; nothing is sent before |
| "O que está pendente?" [What is pending?] | Lists the approval requests |
| "nego" [I deny], then the same request and "aprovo" | Denied does not run; approved runs once |
| "aprovo" on the agreement 🔔 | Later deliveries arrive on their own as `entregavel-YYYY-MM-DD.md` |

### D3 — create a new capability

| Request | What happens |
|---|---|
| In a goal, "Vigie o preço do frete dos Correios para o CEP X" [Watch the Correios shipping price to ZIP X] (no tool for it) | The steward asks approval to create the tool; until it exists it shows in the budget's `notCreated` |
| "nego" on that request | It does not insist |
| "aprovo" on that request | The creator creates the tool; if it fails, the steward asks only one more time |

### D4 — change an existing capability

| Request | What happens |
|---|---|
| (the steward sees that a tool needs improving) or "Melhore a tool X para …" [Improve tool X to …] | First approval: generate the proposal, with regression suite and diff |
| "Mostra o diff", then "aprovo" | Second approval: apply. The old version is kept in `previous/` |

### Closing

| Request | What happens |
|---|---|
| "Pode encerrar" [You can close it] | Final deliverable, final reflection, goal archived in `mind/arquivo/`; the goal's routines and agreements are cancelled |
| "Novo objetivo: comprar um monitor até R$ 1.500" [New goal: buy a monitor up to R$ 1,500] (after closing the laptop one) | The milestones reuse what the journal learned in the previous goal |

## 12. Approvals, agreements and budget

([manual sections 11 and 12](USER_MANUAL.md#11-approvals-you-stay-in-control))

| Request | What happens |
|---|---|
| "O que está pendente?" [What is pending?] | The open 🔔 requests (they expire in 48 h) |
| "aprovo" / "pode enviar" [I approve / go ahead] | Approves; with several pending, say which one (by id) |
| "nego" / "não faça isso" [I deny / don't do it] | Denies |
| "Quais combinados estão valendo?" [Which agreements are active?] | What the steward may do on its own, where and until when |
| "Cancele o combinado" [Cancel the agreement] | Ends the agreement at once |
| "Qual o orçamento de hoje?" [What is today's budget?] | Today's limits, what was used and what is left |

## 13. When the direct way does not work

The assistant answers "Não deu do jeito direto; estou procurando outro caminho" [the direct way did
not work; I'm looking for another one] and the **troubleshooter** works in the background; the
answer arrives in the same conversation ([section 7 of the manual](USER_MANUAL.md#7-what-you-can-ask)).

| Request | What happens |
|---|---|
| "Mande um SMS para 41 99999-0000 dizendo que vou me atrasar" [Text 41 99999-0000 that I'll be late] | **proposal**: there is no SMS tool; it gives the words to ask for one and what it will need (a provider key) |
| "Previsão para amanhã em Ctba-PR" [Tomorrow's forecast for Ctba-PR] (the tool does not recognize it) | **resolved**: it tries again with "Curitiba" and brings the forecast |
| "Pague minha conta de luz" [Pay my power bill] | **needs you**: Kiwi does not pay bills; it says how to pay and offers a reminder |
| "Quais problemas estão abertos?" [Which problems are open?] | lists the `#N` incidents still open or waiting for you |
| "Como está o #12?" [How is #12?] | the incident with each step: what failed, what was tried, how it ended |
| "Só me avise quando precisar de mim" · "Quero saber de tudo dos problemas" · "Avisos normais" [Only when you need me · Tell me everything · Normal notices] | how much you hear about problems: minimal · detailed · normal |
| "Como está o sistema?" [How is the system?] | a summary: plugins, today's incidents, stuck workflows, approvals waiting, budgets used up, blocks |
| "Aprenda o #12" · "Ignore isso daqui pra frente" · "Esqueça o que aprendeu do #12" [Learn #12 · Ignore it from now on · Forget what you learned from #12] | the same system problem gets its answer at once · stays quiet · back to normal |
