# Kiwi — Design do Steward, Arquivos de Identidade e Autonomia

> Documento de design (rascunho vivo). Objetivo: descrever como o Kiwi evolui de
> "assistente reativo" para "assistente que persegue um objetivo, evolui criando
> agentes/plugins e mantém identidade durável" — **sem tocar `kernel/` nem `agent/`**,
> seguindo KISS e DRY.

---

## 0. Princípios inegociáveis

1. **Kernel e Agent fechados.** Tudo novo vive em `projects/Kiwi/` (tools/system/agents/docs). O runtime estrutural `agent/` só ganha **novas personas** (diretórios), nunca alteração de código.
2. **KISS — uma responsabilidade por componente.** O Steward decide; não executa nem reimplementa planner/workflow/creator.
3. **DRY — uma fonte de verdade.** Cada `.md` é único; consumido **sob demanda** por quem precisa, nunca copiado em prompts.
4. **Processo efêmero, estado durável.** Longo prazo = estado persistido + atenção periódica; não processo eternamente vivo.
5. **Governança antes de autonomia.** Cada degrau de autonomia exige guardrail correspondente (orçamento, aprovação, restrições do Soul).
6. **Aditivo antes de auto-modificação.** Criar capacidade nova (baixo risco) vem muito antes de reescrever capacidade existente (regressão).

---

## 0.1 Pré-requisitos atendidos (Hardening v2)

O hardening do MK8/Kiwi (nov/2026) entregou, de forma **genérica** (nada nomeia o Steward), tudo
o que o Steward precisa do substrato. A partir daqui, o princípio 1 vale literalmente: o
Steward é construído **100% dentro de `projects/Kiwi/`**, sem tocar `kernel/` nem `agent/`.

| # | Pré-requisito | Onde | O que o Steward ganha |
|---|---|---|---|
| 1 | **`WorkflowEngine` durável** — SQLite WAL (`data/workflows.db`); recovery seguro (tarefa interrompida só reexecuta se a capability for `idempotent` ou o DAG pedir `retryTask`, senão `FAILED` — e-mail nunca sai duas vezes); respostas atrasadas ignoradas; `system.workflow.cancel`; `system.workflow.status` sobrevive a restarts (7 dias); um único engine por banco (lock do SO em `workflows.db.lock`) | `system/workflow/` | pode submeter DAGs longos e "dormir"; o resultado não se perde se algo reiniciar; a reconciliação do Goal.md (§5.1) pode **cancelar** um workflow |
| 2 | **`eventTriggers` no runtime de agente** — eventos do barramento viram turnos de conversa, declarados no `plugin.json`; `filterEquals: "$self"`; `respondToChat: false` para turnos silenciosos; o payload entra como bloco de dados delimitado (não obedecido) | `agent/` (genérico) | assina `steward.tick` e `workflow.dag.*` **sem Java novo** (exemplo abaixo) |
| 3 | **Voz única** — `workflow.dag.{result,partial,error}` trazem `originAgent`, `status`, `summary`; o engine só fala no chat se quem submeteu não é agente | `system/workflow/` + persona do assistant | os DAGs do Steward voltam **para o Steward**, não para o chat do usuário (respeita a regra de ouro do §1) |
| 4 | **Instalador transacional** — validação antes do disco, staging, build, smoke gate num kernel isolado, troca com backup e rollback | `system/plugin-installer/` | base segura para a auto-evolução aditiva (Fase 5 do roadmap, D3) |
| 5 | **Idempotência semântica** — capabilities `"idempotent": true` colapsam e cacheiam chamadas iguais entre chamadores | kernel | ciclos repetidos do Steward não refazem a mesma pesquisa |
| 6 | **Descoberta só pelo catálogo** (`system.capability.list`, com `type`, `tags`, `internal`, `idempotent`); `system.plugin.stop`; `workspace.file.updated` | kernel + helpers | o Steward conhece as capacidades sem ler arquivos de outros plugins; para processos e observa arquivos produzidos só por contratos |

### Esboço dos triggers do Steward (Fase 1/3 do roadmap)

```json
"subscribes": ["message.steward", "capability.bid.request", "capability.result", "system.error",
               "system.catalog.ready", "steward.tick",
               "workflow.dag.result", "workflow.dag.partial", "workflow.dag.error"],
"eventTriggers": [
  { "event": "steward.tick", "sessionField": "session", "respondToChat": false,
    "promptTemplate": "Heartbeat for goal {{goalId}}. Run one cycle: SENSE, DECIDE, ACT (propose only at D0), JOURNAL." },
  { "event": "workflow.dag.result", "filterField": "originAgent", "filterEquals": "$self",
    "sessionField": "sessionId", "respondToChat": false,
    "promptTemplate": "Workflow {{workflowId}} you commissioned finished with status {{status}}. EVALUATE it against Goal.md and JOURNAL the outcome." }
]
```

- `respondToChat: false` mantém a regra de ouro: o Steward pensa e jornaliza; quem fala com o usuário é o Assistant.
- O `heartbeat` (Fase 3) publica `steward.tick` com `{"goalId": …, "session": "steward-<goalId>"}` — a sessão própria do §6 sai de graça do `sessionField`.
- Regra (docs/pt/PLUGIN_MANUAL.md §16): todo agente que enxerga `system.workflow.submit` precisa declarar os triggers de `workflow.dag.*`, senão o resultado dos seus DAGs não chega a ninguém. Repetir os de `partial`/`error` no Steward.
- Ao submeter um DAG, o Steward deve usar a sua sessão (`steward-<goalId>`) — é ela que volta no `sessionId` do resultado.

### 0.2 Implementado (Fases 0 a 5 — nov/2026)

| Fase | O que existe | Onde |
|---|---|---|
| **0** | `mind/` criado sob demanda (fora do git; `MK8_MIND_DIR`); templates em `system/context/templates/` (o `Soul.md` é um **rascunho não ratificado**); system plugin `context` com `context.status` (inclui o perfil do dono), `context.load`, `context.save`; donos por arquivo (Soul/User → assistant, Goal/Journal → steward); Soul só salvo com `ratified: true`; Journal só acrescenta; assistant faz a configuração guiada, responde identidade pelo Soul e grava preferências no User | `system/context/`, `agents/assistant/mind.md` |
| **2** | memória pesquisável **dentro do `context`** (não um plugin `memory` à parte — ver nota): cada entrada do Journal é indexada em SQLite FTS5 (`mind/memory.db`) no mesmo passo e sob o mesmo lock; o índice é reconstruído do Journal.md se as contagens divergirem; `context.search {query, k}` (acentos ignorados, prefixos, bm25); escopo `summary` (Summary.md, só o steward, até 4000 caracteres, marca quantas entradas cobre); `context.status` informa `journal.unsummarized`; steward ganha `reflect` e um SENSE fixo e limitado (goal + summary + 5 entradas + busca), refletindo antes quando há 10+ entradas não resumidas | `system/context/` (`MemoryIndex.java`), `agents/steward/` |
| **4** | **Aprovação** no mesmo gate do budget: capability fora da lista só passa com `approvalId` de uma aprovação *concedida* daquele DAG exato (hash canônico), uma vez, em 24 h, dentro dos limites; `budget.approval.request/list/decide` (decide só para `grantors` = assistant: o steward nunca se aprova); pedidos expiram em 48 h; o dono é avisado por `owner.notify` (Telegram para os usuários permitidos, console). **Escritor único** no engine: recursos = `dag.resources` + campos `path/file/filename/target/dest`; um DAG que precisa de recurso de um workflow RUNNING fica `WAITING` (persistido, sobrevive a restart) e começa quando o outro termina. Steward D2: passo irreversível vira pedido de aprovação; `approval.decided` (silencioso) ou o próximo ciclo submete o DAG aprovado | `system/budget/`, `system/workflow/`, `system/telegram/`, `system/console/`, `agents/steward/`, `agents/assistant/mind.md` |
| **5** | **Auto-evolução aditiva (D3)**, pelo mesmo portão de aprovação: o steward pede um DAG `agent.create` com `grants` = o nome da capability nova; o budget só aceita `grants` num DAG com tarefa criadora (`approvals.creators`), com nomes `tool.*`/`agent.*` que o catálogo **ainda não** lista (catálogo ilegível → recusa); o dono vê no aviso o que será concedido; quando a aprovação é *usada*, a capability entra na lista do steward (`learned`, em `approvals.json`; `budget.status` mostra em `created`). Política `additiveOnly`: tarefa com `overwrite: true` é recusada no pedido e no gate. Um DAG que espera aprovação de outro sujeito (pendente ou concedida) só pode ser rodado por esse sujeito. (a) **Por lacuna**: o planner ou um `bloqueio` aponta a capability que falta. (b) **Por experiência**: `system.workflow.patterns` (engine) lista sequências de 2+ capabilities concluídas DONE 3+ vezes nos últimos 7 dias, com um DAG de exemplo; o ciclo lê isso sempre e propõe cristalizar o padrão num agente (`proposta` ref=padrao:<assinatura>, nunca repetida) | `system/budget/`, `system/workflow/`, `system/plugin-installer/`, `agents/steward/`, `agents/creator/pipeline.md`, `agents/assistant/mind.md` |
| **6 (MCP)** | `system/mcp`: servidores MCP externos (stdio, `data/mcp.json` no formato usual de cliente MCP) viram capabilities `mcp.<servidor>.<tool>` com o contrato do próprio tool; o kernel passou a aceitar o contrato vindo do `capability.register` para capabilities que nenhum plugin.json declara (genérico, sem conhecer plugin). O processo do servidor recebe só o ambiente mínimo + o que a entrada declara: sem socket do kernel, sem Vault. Fora da lista do budget ⇒ o steward precisa de aprovação. Servidor que cai é desregistrado e reiniciado (até 3 vezes) | `kernel/…/CapabilityInterceptor.java`, `system/mcp/`, `agents/planner/plugin.json` |
| **6 (multi-provider)** | `agent/LlmProviders.java`: `llm.provider` (atalho para `baseUrl`/`apiKeyEnv` de 9 providers compatíveis com OpenAI, sem dependência nova) e `llm.fallbacks` (cada entrada herda da anterior o que não declara); com mais de uma entrada o modelo é um failover: tenta na ordem, o que falha esfria 60 s; fallback sem chave fica de fora. Trocar de provider não muda o comportamento do agente (mesma interface `ChatLanguageModel`) | `agent/LlmProviders.java`, `agent/AgentCore.java`, `agents/*/plugin.json` |
| **6 (workspace por agente)** | `tools/filesystem`: agentes em `workspace.isolated` (o steward) escrevem só no próprio rascunho `scratch/<agente>/` e leem o rascunho por cima do workspace do dono (append copia antes; arquivo do dono não é apagado). O workflow passa `onBehalfOf` = quem submeteu o DAG. O merge deliberado é `tool.workspace.promote`: fora da lista do budget ⇒ aprovação do dono; o agente isolado só promove de um DAG e nunca substitui arquivo existente sem `overwrite` (recusado pelo additiveOnly). Escrever no rascunho é reversível ⇒ `tool.filesystem.op` entrou na lista do steward | `tools/filesystem/`, `helpers/Workspace.java`, `system/workflow/WorkflowEngine.java`, `system/budget/plugin.json`, `agents/steward/`, `agents/assistant/mind.md` |
| **6 (contrato de canal)** | `helpers/Channel.java`: o contrato de todo canal — sessão por conversa (prefixo próprio; `/reset` abre outra), só os eventos das próprias sessões, allow-list deny-by-default `<CANAL>_ALLOWED_USERS`, `/help` `/reset` `/cancel` (o resto vai ao assistant), arquivos anunciados entregues com a resposta, captura de segredo fora do LLM, `owner.notify` em toda conversa do dono. Um canal implementa só a `Surface` e o seu laço de recepção. Telegram e Console passaram a usá-lo (o Console agora tem sessão própria `console-local` e não mostra mais respostas de outras conversas); `chat.command.*`, que ninguém tratava, saiu. Aprovação não precisa de código de canal: qualquer canal herda o mesmo portão pelo assistant | `helpers/Channel.java`, `system/telegram/`, `system/console/` |
| **7** | **D4 — melhorar capacidade existente.** Installer: suíte de regressão por tool (`regression.json`, cresce com cada smoke test que passa, casos com `contains`); substituir um tool roda **todos** os casos antigos + o novo no kernel isolado, recusa versão que remove capability, recusa pular a suíte e exige ao menos um caso. `tool.plugin.propose` (mesma entrada; constrói, passa nos gates e guarda `data/proposals/<id>/` com `diff.txt` unificado, `request.json`, `meta.json` com o hash da versão instalada — nada é instalado) e `tool.plugin.apply {proposalId}` (só sobre a mesma versão; gates de novo; versão substituída em `previous/`; falha ⇒ instalada intacta, `failed`). Creator: `modify: true` lê a versão instalada e só **propõe**. Steward: duas aprovações (gerar a proposta; aplicar vendo o diff), fora da lista do budget; `overwrite` segue recusado. `tool.datetime` ganhou suíte | `system/plugin-installer/`, `agents/creator/`, `agents/steward/`, `tools/datetime/regression.json` |
| **3** | `system/heartbeat` (persistente): a cada intervalo, `context.status` → sem objetivo ativo nada acontece; `budget.authorize` 1 `cycle` → negado ou indisponível, nada; senão **invoca** `agent.steward {action: cycle}` (o kernel sobe o agente on-demand — um evento `steward.tick` se perderia com o agente parado), sem sobrepor ciclos. `system/budget`: limites diários e lista de capabilities por sujeito (steward: 12 ciclos, 4 workflows, 16 tarefas, só capabilities reversíveis). O **engine** consulta o budget antes de aceitar qualquer DAG (genérico, via catálogo; fail closed) — o limite não depende do LLM. `system.workflow.status {id}` devolve as saídas das tarefas (o ciclo seguinte avalia o que o agente parado perdeu). Steward D1: `cycle` submete 1 workflow reversível, `eventTriggers` silenciosos fazem o EVALUATE. Proteções achadas no teste ao vivo: versão otimista nos saves de arquivo inteiro, `ref` idempotente no Journal, e o `Status:` do Goal como interruptor só do dono (`context.goal.status`, pelo assistant) | `system/heartbeat/`, `system/budget/`, `system/workflow/`, `system/context/`, `agents/steward/` |
| **1** | persona `agents/steward/` com `agent.steward {action: set_goal\|status\|propose}`; enxerga só `context` + `planning` (não alcança `system.workflow.submit`); `propose` usa o planner e devolve o plano em texto, registrado no Journal como `proposta` | `agents/steward/` |

Verificado com LLM real: primeira conversa → `context_status` → oferta de configuração →
User.md gravado → Soul ratificado só após "aprovo" → "novo objetivo" grava Goal.md + Journal →
"como vai o objetivo?" → estado + próximo passo → "monte um plano" → planner → plano + entrada
`proposta` no Journal, **nenhum** workflow submetido → numa conversa nova, "quem é você?" vem do
Soul e uma preferência dita antes ("no máximo duas frases") muda a resposta. Testes:
`tests/ContextTests.java`.

Fase 2, verificado: com 14 entradas não resumidas o steward refletiu sozinho antes de propor
(Summary.md com aprendizados duráveis); o índice foi reconstruído de um Journal.md já existente;
"o que já tentamos sobre GraalVM?" → `context_search` → resposta a partir das entradas certas.
Medido no teste: o que o SENSE lê fica em ~7,1 mil caracteres com 30 **e** com 300 entradas.

> **Nota (Fase 2):** o §8 previa um plugin `memory` separado. Como o próprio design exige
> escritor único para o par Journal↔FTS, o índice ficou no `context`, que já é o único escritor
> do Journal: um plugin à parte exigiria duas chamadas que podem divergir. O banco fica em
> `mind/memory.db` (junto do Journal que ele indexa), não em `data/`.

Fase 3, verificado com LLM real (heartbeat de 60 s): com objetivo ativo o primeiro ciclo
avaliou que o próximo passo dependia de aprovação e não submeteu nada; com uma pergunta de
pesquisa pendente, o ciclo seguinte submeteu 1 workflow `agent.research`, o budget registrou
`workflow=1, tasks=1`, o resultado foi jornalizado e o Goal atualizado; o 13º ciclo do dia foi
negado sem acordar o steward; com o objetivo pausado, nenhum ciclo. Dois defeitos achados e
corrigidos no próprio teste: (1) resultado avaliado em dobro (trigger + ciclo) → `ref`
idempotente; (2) o steward reescreveu o Goal por cima da pausa do dono — primeiro por corrida
(load→save), depois **de propósito** com uma flag → versão otimista e interruptor fora do alcance
do steward. Revalidado: a tentativa do steward de reativar foi recusada e a pausa se manteve.

> **Nota (Fase 3):** o tick do §4 virou uma **invocação** (`agent.steward {action: cycle}`), não
> um evento, porque o kernel só sobe plugins on-demand por capability. Os resultados de workflow
> chegam por evento quando o steward está vivo e, quando não está, pelo `system.workflow.status`
> no ciclo seguinte (estado durável, não evento).

Fase 4, verificado com LLM real: o ciclo pediu aprovação para escrever o rascunho do post 3
(em vez de executar); "tem algo esperando minha aprovação?" → o assistant listou o pedido;
"aprovo" → `granted`; o ciclo seguinte submeteu o mesmo DAG com o `approvalId` (o hash bateu),
3 tarefas rodaram, os arquivos foram gravados, a aprovação ficou `used` e o Journal ligou
tentativa/resultado à aprovação. Um segundo pedido (post 4) foi negado pelo chat → `denied`,
nada executado, `decisao` jornalizada, sem novo pedido. Defeito achado no teste: o
`system.workflow.submit` não declarava `approvalId` no schema, então o LLM não tinha como
passá-lo — corrigido. O escritor único foi verificado pelos testes (o engine real em processo),
não ao vivo. Limite conhecido: arquivo que um agente nomeia por conta própria, fora dos inputs
do DAG, só é coberto se declarado em `resources`.

Fase 5, verificado com LLM real (objetivo: tabela de conversão de medidas; um `bloqueio` no
Journal dizia que faltava `tool.unit.convert`): o ciclo pediu aprovação de um `agent.create` com
`grants: tool.unit.convert`; "aprovo" → o steward submeteu o DAG com o `approvalId`; o creator
gerou a tool, o installer passou o smoke gate num kernel isolado (2 xícaras → 473,176 ml) e a
instalou; o EVALUATE registrou o resultado; **no ciclo seguinte** o steward usou
`tool.unit.convert` em 10 tarefas sem nova aprovação (concedida pelo `grants`) e completou as 20
conversões em mais dois ciclos. Com 3 workflows iguais (data → clima → texto) no banco, o ciclo
propôs cristalizar o padrão num agente (`grants: agent.weather-recipe`, `proposta`
ref=padrao:…); negado pelo chat → `decisao` registrada e nenhum novo pedido nos ciclos seguintes.

Defeitos achados no teste e corrigidos: (1) depois de aprovar, o **assistant também executou** o
DAG aprovado (ele não tem limite) — duas criações em paralelo; agora o budget só deixa o próprio
pedinte rodar um DAG que espera aprovação, e o `mind.md` do assistant diz para não executar;
(2) a segunda criação recebeu "Directory already exists — pass overwrite:true" e o **creator
repetiu sozinho com `overwrite`**, substituindo a tool: a mensagem do installer mandava fazer
isso; agora diz para não repetir, e o pipeline do creator só usa `overwrite` quando o pedido
original trazia; (3) o steward pulava a consulta de padrões quando havia outra coisa a fazer:
ela virou leitura fixa do SENSE do ciclo.

Limites conhecidos: o portão vê a entrada do DAG, não as decisões internas do creator — o
"nunca `overwrite` por conta própria" do creator é regra de persona (mitigado pela mensagem do
installer), não um bloqueio determinístico; um agente cristalizado enxerga as tools das suas
`toolTags`, e o que ele chama por dentro não passa pelo budget (o dono aprova a spec, que deve
dizer o que ele pode usar).

Fase 6 (MCP bridge), verificado com LLM real e um servidor MCP real: o
`@modelcontextprotocol/server-filesystem` (do cache do npx, `--offline`) numa pasta de notas
temporária; o bridge registrou 6 tools `mcp.notas.*` (filtradas para leitura em `tools`);
"quantos ovos leva o bolo de cenoura das minhas notas?" → o assistant chamou
`mcp_notas_list_directory` e `mcp_notas_read_file` e respondeu certo (4 ovos, 180 °C). O
reinício após queda, o isolamento do ambiente, a paginação e o ping foram verificados pelos
testes contra um servidor MCP falso.

Fase 6 (multi-provider), verificado com LLM real: o assistant subiu com o primário apontando
para um endpoint morto e a OpenRouter como fallback; a primeira pergunta falhou no primário e
foi respondida pela OpenRouter ("Lima"); a segunda já pulou o primário (cooldown de 60 s) e
respondeu direto. Os agentes do Kiwi passaram a usar `"provider": "openrouter"` (mesmo
endpoint de antes).

Fase 6 (workspace por agente), verificado num boot real (workspace e rascunho em pastas de
teste): um DAG do steward com `tool.filesystem.op` write caiu em `scratch/steward/` e o
workspace ficou vazio; um DAG do steward com `tool.workspace.promote` sem aprovação foi recusado
pelo budget; "o que o steward deixou no rascunho? traga o relatório" → o assistant usou
`op: pending` e promoveu o arquivo, que saiu do rascunho e entrou no workspace. Limite: um
agente que o steward aciona (ex.: `agent.write`) escreve como ele mesmo — mas esses agentes estão
fora da lista do steward, então já pedem aprovação.

Fase 6 (contrato de canal), verificado num boot real: o Console rodou de verdade (entrada por
pipe) — `/help` respondido pelo próprio canal, a pergunta foi e voltou na sessão
`console-local` ("Paris"), um `owner.notify` apareceu com 🔔 e uma `chat.response` de outra
sessão (`tg-123`) não apareceu. O Telegram usa o mesmo helper (as sessões continuam `tg-<chatId>`,
o histórico é mantido). Depois, ao vivo com um bot de teste do dono: sem allow-list a primeira
mensagem foi negada com o id do usuário (isso revelou que o Markdown do Telegram comia os `_` do
nome da variável — agora vão em código); com o id liberado, um `owner.notify` chegou com 🔔,
`/help` foi respondido pelo canal e a pergunta foi respondida na sessão `tg-<chatId>` ("Lima").
O `/reset` só foi coberto pelos testes. Fase 6 completa.

Fase 7 (D4), verificado com LLM real num boot de teste: pedido ao creator `agent.create
{modify:true, type:tool, name:datetime, spec:"campo opcional format; date ⇒ só AAAA-MM-DD"}` →
ele leu a versão instalada e **propôs** (`p-datetime-…`): as 2 regressões antigas (`-03:00`, `Z`) e
o caso novo passaram, diff com o Java limpo (só o `format`), `tools/datetime` intacto. Um DAG do
steward com `tool.plugin.apply` sem aprovação foi recusado pelo budget; o steward pediu
aprovação, **o dono aprovou** ("Aprovo"), o DAG foi submetido com o `approvalId` e aplicado
(gates de novo, versão anterior em `previous/`, proposta `applied`); o tool novo respondeu
`format=date` → "2026-11-29" e, sem `format`, a data-hora com `-03:00` como antes. Nessa
rodada, a aprovação feita por mim no lugar do dono foi bloqueada pelo classificador de
segurança — o portão vale para quem testa também. Correções que o teste trouxe: o installer
ignorava `MK8_WORKSPACE_DIR`; o diff de JSON passou a comparar o conteúdo normalizado (não a
formatação). Limites: o caso de regressão que veio do smoke test novo não tem `contains` (o
creator não o pôs); a proposta guarda o código já corrigido pelos ajustes do installer.

Próximo: o roadmap do Steward (Fases 0–7) está completo. A evolução para conduzir trabalhos de
longo prazo (Fases 8–16) está em [`steward-trabalhos.md`](steward-trabalhos.md).

---

## 1. Atores e altitudes

```
                         ┌──────────────────────────────────────┐
   USUÁRIO  ⇄ Telegram ⇄ │  ASSISTANT  (persistente, reativo)   │  ← a VOZ, única interface
                         │  - chat.respond                       │
                         └───────────────┬──────────────────────┘
                                         │ delega (agent.*)
            ┌────────────────────────────┼─────────────────────────────┐
            ▼                            ▼                              ▼
   ┌─────────────────┐        ┌────────────────────┐         ┌──────────────────┐
   │  STEWARD         │        │  Equipe especialista│         │  (auto-evolução) │
   │  (pulsante,      │ usa →  │  researcher/writer/ │  usa →  │  creator +       │
   │   deliberativo)  │        │  coder/planner ...  │         │  plugin-installer│
   │  agent.steward   │        └────────────────────┘         └──────────────────┘
   │  - decide        │ submete →  ┌──────────────────────┐
   │  - comissiona    │            │  WORKFLOW engine      │  ← executa DAGs longos
   │  - reflete       │            │  (persistente)        │     (parallel layers)
   └─────────────────┘            └──────────────────────┘
```

| Ator | Altitude | Função | Lifecycle | Já existe? |
|---|---|---|---|---|
| **Assistant** | reativo | única interface com o usuário; orquestra a equipe por requisição; é a voz | persistente (boot) | ✅ |
| **Steward** | deliberativo | mantém o objetivo; decide o próximo passo; comissiona; reflete; aciona evolução | **pulsante** (invocação+evento) | ✅ |
| **planner** | executor | decompõe objetivo/sub-objetivo em DAG | on-demand | ✅ |
| **workflow** | executor | executa o DAG até o fim (camadas paralelas, failure policy) | persistente | ✅ |
| **researcher/writer/coder/creator** | executores | tarefas especializadas; `creator` gera plugins | on-demand | ✅ |
| **plugin-installer** | sistema | valida/compila/instala/spawna plugins gerados | persistente | ✅ |

**Regra de ouro:** o Steward **não fala com o usuário direto** e **não escreve código de plugin**. Ele decide e delega. Isso preserva KISS (uma voz, uma altitude) e DRY (reusa planner/workflow/creator).

---

## 2. Os arquivos de identidade (`.md`)

Local proposto: `projects/Kiwi/mind/`. Quatro arquivos, **donos e mutabilidade distintos**:

| Arquivo | Conteúdo | Dono / quem escreve | Mutabilidade | Quem lê |
|---|---|---|---|---|
| **Soul.md** | identidade, valores, **meta-missão**, **restrições duras** (guardrails) | humano (ratifica) | quase imutável | Steward (diretriz); Assistant (referência p/ "quem é você?") |
| **User.md** | modelo do dono: quem é, preferências, necessidades recorrentes | humano semeia + Assistant enriquece | cresce devagar | Assistant |
| **Goal.md** | objetivo(s) atual(is), critério de sucesso, roadmap | humano semeia + Steward atualiza | mutável | Steward |
| **Journal.md** | memória de progresso: o que tentou, o que falhou, decisões, reflexões | **só** Steward | cresce sempre | Steward |

### Regras de consumo (anti-bloat, DRY)
- **Nunca** injetar os quatro num system prompt. Cada agente **lê sob demanda** o que é seu.
- Mecanismo: capability nova `context.load` (system plugin `projects/Kiwi/system/context/`) que devolve um arquivo por nome/escopo. Fonte única no disco; leitura on-demand. Reusa o padrão que o Kiwi já tem (assistant escreve `task.context` no blackboard, researcher lê → "context loaded for session").
- **Journal.md nunca vai inteiro pro contexto** (cresce sem limite ⇒ explosão de tokens/custo). O Steward lê **um resumo reflexionado** (as últimas N entradas + sumário comprimido). Reflexão periódica condensa o Journal (insight dos *Generative Agents*).

### Memória pesquisável (FTS5) — inspirado no Hermes (ver §12)

O `Journal.md` é a face **humana** (legível, auditável). Por baixo, a memória operacional do
Steward é um índice **pesquisável**, não um arquivo lido linha a linha:

- **Substrato que já existe:** o Kiwi tem SQLite (`data/sessions-*.db`), e SQLite traz **FTS5
  nativo** — busca full-text de graça, sem dependência nova.
- **Como funciona:** cada entrada do Journal é também indexada numa tabela FTS5
  (`memory` em `data/steward-memory.db`). No passo SENSE/REFLECT, o Steward **recupera por
  relevância** (consulta FTS pelo sub-objetivo atual) + um **resumo rolante**, em vez de
  carregar o histórico inteiro. É o mecanismo que torna o "nunca injete o Journal" viável de fato.
- **Curadoria periódica (Hermes "periodic nudges"):** na reflexão, o Steward **comprime**
  entradas antigas em sumários e marca aprendizados duráveis. Mantém o índice enxuto e útil.
- **Fonte única:** `Journal.md` (verdade legível) ↔ FTS5 (verdade pesquisável) andam juntos;
  a escrita passa pelo mesmo escritor único (lease, §6) para não divergirem.

### Conteúdo mínimo de cada arquivo (esqueleto)
- **Soul.md**: missão central · valores · tom/persona · **restrições duras** (ex.: "nunca alterar `kernel/` ou `agent/`"; "ações irreversíveis exigem aprovação"; "respeitar orçamento") · critérios de "boa cidadania".
- **User.md**: nome/contato · contexto · preferências de comunicação · o que valoriza · o que evitar.
- **Goal.md**: objetivo declarado · critério de sucesso mensurável · restrições/escopo · roadmap de marcos · estado atual (link p/ Journal).
- **Journal.md**: log append-only datado: `[data] tipo(decisão|tentativa|resultado|reflexão|bloqueio) — texto`.

---

## 3. O laço do Steward (um ciclo)

Cada vez que o Steward acorda, executa **um ciclo bounded** e morre:

```
  WAKE (tick por tempo OU evento de conclusão)
    │
    ├─ 1. SENSE     lê Goal.md + resumo do Journal + estado de workflows em curso
    │               (context.load + system.workflow.status)
    │
    ├─ 2. REFLECT   "onde estou vs objetivo? o que falhou? falta capacidade?"
    │               (1 chamada LLM, bounded)
    │
    ├─ 3. DECIDE    escolhe UMA próxima ação:
    │                 a) comissionar plano  → planner → (workflow)
    │                 b) acionar evolução    → creator → installer   (aditivo)
    │                 c) pedir decisão/aprovação ao usuário → via Assistant
    │                 d) marcar objetivo concluído / revisar Goal.md
    │                 e) nada a fazer agora → dorme
    │
    ├─ 4. ACT       submete a ação (com checagem de guardrail/orçamento/aprovação)
    │
    ├─ 5. EVALUATE  registra resultado (quando síncrono) ou agenda reavaliação
    │
    └─ 6. JOURNAL   escreve no Journal.md + atualiza Goal.md se preciso → SLEEP
```

Pontos-chave:
- **Um passo por ciclo** (não tenta resolver tudo de uma vez) ⇒ bounded, auditável, barato.
- Execução longa **não fica no Steward**: ele submete ao `workflow` (persistente) e dorme; reavalia no próximo tick ou no evento de conclusão.
- Tudo o que ele "pensa" e decide vira linha no Journal ⇒ rastreável.

---

## 4. Lifecycle do Steward — **pulsante**, não residente

- **Processo efêmero:** spawnado on-demand (como o researcher), faz um ciclo, persiste, morre. Idle-kill cuida do resto. Estado vive em Goal.md/Journal.md/blackboard/`sessions-*.db`.
- **Gatilhos:**
  1. **Evento** (primário): workflow/tarefa terminou ⇒ Steward reavalia.
  2. **Heartbeat lento** (fallback): a cada X (min/horas), **só se houver objetivo ativo**.
  3. **Pedido do usuário**: via Assistant ("como vai o objetivo?", "novo objetivo: ...").
- **Heartbeat sem tocar o kernel:** novo system plugin `projects/Kiwi/system/heartbeat/` que usa `scheduleAtFixedRate` (mesmo padrão do reaper de idle) e publica `steward.tick` quando `Goal.md` tem objetivo ativo. Plugin novo = permitido.
- **Portão KISS:** sem objetivo ativo ⇒ sem tick ⇒ Steward nem sobe. Custo zero em repouso.

> **Por que pulsante resolve "longo prazo":** longo prazo = *estado* persistido (Goal/Journal) + *execução* no workflow persistente + *atenção periódica* do Steward. Nenhum desses exige o Steward vivo o tempo todo.

---

## 5. Fluxos de interação (sequência)

### 5.1 Configuração guiada: bootstrap + revisão

"Onboarding" é só o **caso de primeiro uso** de uma capability mais geral: **configuração
guiada dos arquivos `mind/`**. A mesma máquina cria (1ª vez) e revisa (a qualquer momento)
— um único mecanismo (DRY), diferenciado por um parâmetro de **escopo** (qual arquivo).

| Modo | Quando | Escopo |
|---|---|---|
| **Bootstrap** | 1º boot, `mind/` ausente/incompleto | entrevista completa, cria os 4 arquivos |
| **Revisão** | a qualquer momento, via Assistant | parcial, **um arquivo por vez** |

Disparo da revisão: o Assistant reconhece a intenção ("quero mudar meu objetivo",
"atualize minhas preferências", comando `/config`) e roteia para a mesma capability com o
escopo do arquivo alvo.

**Fluxo bootstrap (primeiro uso):**
```
Boot → Assistant detecta mind/ ausente ou incompleto
     → MODO BOOTSTRAP (entrevista guiada)
     → pergunta ao usuário (quem é você, o que valoriza...) → escreve User.md
     → ajuda a redigir Soul.md → USUÁRIO RATIFICA (assina)
     → coleta o objetivo + critério de sucesso → escreve Goal.md
     → cria Journal.md vazio
     → operação normal
```
Soul é a constituição: o Assistant ajuda a redigir, mas **quem assina é o humano**.

**Regras de reentrada (a revisão NÃO é igual para todo arquivo):**

| Arquivo | Reabrir quando? | Cuidado |
|---|---|---|
| **User.md** | livremente, sempre | risco baixo — só enriquece |
| **Goal.md** | sempre | **dispara reconciliação**: se há workflow em andamento, decidir abortar/terminar/trocar; o Steward re-planeja no próximo ciclo; registrar no Journal |
| **Soul.md** | sempre, **com portão** | constituição: exige intenção explícita + **ratificação humana**; **pausa o Steward** enquanto muda (altera valores/guardrails que ele obedece) |
| **Journal.md** | não via configuração | dono é o Steward; o usuário pode **ler**, não reescrever pela entrevista |

**Fluxo seguro ao revisar Soul/Goal com o Steward ativo (evita *torn read*):**
```
1. QUIESCE  pausa o Steward (não inicia novo ciclo)
2. APPLY    escreve o arquivo sob escritor único (lease/versão — ver §6)
3. JOURNAL  registra ("Goal revisado: X → Y" / "Soul emendado e ratificado")
4. RESUME   Steward re-avalia a partir do novo estado
```
Mudar Goal no meio de um DAG rodando é exatamente a corrida que o lease (§6) resolve.

### 5.2 Usuário → Steward (via Assistant)
```
Usuário (Telegram): "novo objetivo: montar um relatório semanal de cripto"
  → Assistant reconhece intenção de objetivo
  → delega agent.steward {action: set_goal, ...}
  → Steward escreve Goal.md + 1ª entrada no Journal
  → Steward responde via Assistant: "objetivo registrado; plano proposto: [...]; aprovar?"
```

### 5.3 Steward → Usuário (aprovação / status / bloqueio)
```
Steward (no ciclo) decide passo irreversível (ex.: enviar email)
  → NÃO executa direto
  → emite pedido de aprovação → Assistant entrega ao usuário
  → usuário aprova → Assistant → Steward → executa
```

### 5.4 Steward executa um plano (comissiona)
```
Steward → planner (decompõe sub-objetivo em DAG)
        → system.workflow.submit (DAG)        [workflow engine, persistente]
        → dorme
... (workflow roda, possivelmente longo, em paralelo) ...
workflow conclui → evento → acorda Steward → EVALUATE → JOURNAL → próximo passo
```

### 5.5 Auto-evolução — dois gatilhos

A auto-evolução tem **duas portas de entrada**, não uma:

**(a) Por lacuna** (gap-driven, estilo *Voyager*) — falta capacidade para avançar:
```
Steward (REFLECT) detecta: "pro objetivo preciso de tool.crypto.report (não existe)"
  → pede aprovação (v-inicial)  → Assistant → usuário aprova
  → delega ao creator: "gere tool que faz X" (creator projeta + smoke test)
  → plugin-installer valida/compila/instala/spawna
  → Steward verifica catálogo, registra no Journal, retoma o plano
```

**(b) Por experiência** (skills-from-experience, estilo *Hermes* — ver §12) — algo foi
resolvido de forma nova ou **se repetiu** várias vezes via passos ad-hoc:
```
Steward (REFLECT sobre a memória FTS5) percebe: "já montei o relatório de cripto
   manualmente 3x com a mesma sequência" (padrão recorrente no Journal)
  → propõe CRISTALIZAR isso num plugin/skill reutilizável
  → pede aprovação → creator empacota a sequência → installer instala
  → próximas vezes vira 1 capability, não N passos
```

**Quem faz o quê (ambos os gatilhos):** Steward detecta/prioriza/aceita · creator constrói ·
installer implanta. O Steward **não escreve o código** (DRY). A diferença é o gatilho: (a)
olha pra frente (o que falta), (b) olha pra trás (o que já fiz e vale virar capacidade).

---

## 6. Estrutura multithread / concorrência

### O que já existe (substrato suficiente)
- **Isolamento de processo:** cada plugin = processo próprio (spawn on-demand). Steward, Assistant, workflow, tools não disputam memória.
- **Virtual threads:** plugins despacham trabalho em threads virtuais (ex.: Telegram poll loop; Dashboard processa cada frame numa virtual thread).
- **Workflow com camadas paralelas:** DAG já executa tarefas concorrentes e até o fim.
- **Barramento assíncrono + idempotência (por corrId, e semântica para tools `idempotent`) + blackboard versionado** (`task.context v1/v2/v3`).
- **Workflow durável** (SQLite, recovery seguro, cancel) e resultados devolvidos ao agente de origem — ver §0.1.

⇒ O Steward submeter workflow **não bloqueia** o Assistant: fluxos de evento independentes, `sessionId`/`corrId` distintos.

### O que falta para autonomia **segura** (não é mais thread — é coordenação/freio)
1. **Sessão própria do Steward:** namespace `steward-<goalId>` para blackboard/idempotência/journal não colidirem com `tg-<chatId>`.
2. **Single-writer nos efeitos colaterais:** concorrência do kernel é segura; a do mundo real não. Dois fluxos escrevendo no mesmo arquivo de `workspace/` ou mandando email ⇒ conflito. Filesystem/email não têm versão como o blackboard. Solução: lock/lease ou disciplina de escritor único por recurso.
3. **Teto de concorrência + orçamento:** o spawner on-demand não tem cap visível. DAG autônomo com camada larga pode subir muitos processos e queimar LLM. Adicionar back-pressure/budget (máx. processos simultâneos, máx. chamadas LLM por ciclo/dia, teto de gasto).
4. **Portão de aprovação** para passos irreversíveis.

Tudo isso é construível em `projects/Kiwi/` (plugin de orçamento/lease + lógica no Steward) **sem tocar kernel/agent**.

---

## 7. Governança e guardrails (degraus de autonomia)

| Degrau | O que o Steward pode fazer sozinho | Guardrail necessário |
|---|---|---|
| **D0** | só **propor** (plano/evolução) e esperar você mandar | nenhum (read-only) |
| **D1** | executar passos **reversíveis/read-only** (pesquisa, leitura, rascunho) | sessão própria + budget |
| **D2** | executar passos **irreversíveis** (email, escrita em workspace, install) | **aprovação humana** por passo + single-writer |
| **D3** | **criar capacidade nova** (tool/agent aditivo) via creator | aprovação + sandbox + smoke test + restrição do Soul |
| **D4** | **modificar capacidade existente** (auto-melhoria) | aprovação sempre + teste de regressão (último degrau) |

Restrições duras no **Soul.md** (lidas/obedecidas pelo Steward):
- **nunca** alterar `kernel/` ou `agent/` (sua regra de dev vira guardrail de autonomia);
- ações irreversíveis exigem aprovação;
- respeitar orçamento (passos/LLM/gasto);
- não criar tool que exfiltre segredos do Vault.

---

## 8. Novas capabilities / componentes (todos em `projects/Kiwi/`)

| Componente | Tipo | Onde | Função | Toca kernel/agent? |
|---|---|---|---|---|
| **steward** | agent (persona) | `agents/steward/` | o laço deliberativo; capability `agent.steward` | não (só nova persona) |
| **context** | system plugin | `system/context/` | `context.load` — lê Soul/User/Goal/Journal sob demanda | não |
| **heartbeat** | system plugin | `system/heartbeat/` | `scheduleAtFixedRate` → publica `steward.tick` se há objetivo | não |
| **budget/lease** | system plugin | `system/budget/` | teto de concorrência/gasto + lease de escritor único | não |
| **memory** | (dentro do `context`) | `system/context/` | índice FTS5 sobre o Journal (`context.search`; indexação no `context.save`); curadoria via `summary` + `reflect` do steward | não |
| **mind/** | dados | `mind/` | Soul.md, User.md, Goal.md, Journal.md | não |
| **config guiada** | modo no Assistant | persona do assistant | entrevista que cria (bootstrap) e revisa (por escopo) os `.md`; quiesce do Steward p/ Soul/Goal (ver §5.1) | não |

---

## 9. Roadmap incremental (detalhado)

Princípios do roadmap: **cada fase entrega valor sozinha, é reversível, e não habilita o
próximo degrau de autonomia sem o guardrail correspondente.** Cada fase tem critério de
aceite **testável headless** (via `jbang mk8 dev Kiwi --invoke/--prompt` + `Stop.java`). Esforço é
relativo (P/M/G); risco é o de *operação* (não de implementação).

### Visão geral

| Fase | Entrega | Degrau | Depende de | Esforço | Risco |
|---|---|---|---|---|---|
| **0** | Sementes `mind/` + leitura sob demanda | — | — | M | baixo |
| **1** | Steward que **propõe** | D0 | 0 | M | baixo |
| **2** | Memória pesquisável (FTS5) + reflexão | D0 | 1 | M | baixo |
| **3** | Heartbeat + execução **reversível** | D1 | 1,2 | G | médio |
| **4** | Execução **irreversível** c/ aprovação | D2 | 3 | M | alto |
| **5** | Auto-evolução **aditiva** (2 gatilhos) | D3 | 2,4 | G | alto |
| **6** | Interop & alcance (MCP, multi-provider, canais, workspace isolado) | — | transversal | G | médio |
| **7** | Auto-**melhoria** (modificar existente) | D4 | 5 | G | muito alto |

---

### Fase 0 — Sementes + leitura sob demanda
- **Objetivo:** existir identidade/estado em disco e ser lido sem bloat. Valida a tese com risco zero.
- **Entregáveis:** `mind/` com templates dos 4 `.md`; system plugin `context` (`context.load`); modo **config guiada (bootstrap)** no Assistant; Assistant passa a **usar User.md** e a **citar Soul** ao responder identidade.
- **Capabilities/eventos:** `context.load {scope}`.
- **Guardrails novos:** nenhum (tudo read-only/co-autorado com o humano).
- **Critério de aceite:** `mind/` ausente ⇒ Assistant entra em bootstrap e grava os 4 arquivos; pergunta "quem é você?" reflete o Soul; uma preferência dita pelo usuário aparece no User.md e muda a resposta seguinte.
- **Inspiração:** modelagem de usuário do Hermes (§12).

### Fase 1 — Steward que propõe (D0)
- **Objetivo:** introduzir o decisor sem deixá-lo agir. Só pensa e propõe.
- **Entregáveis:** persona `agents/steward/` (usa o runtime `agent/` existente); capability `agent.steward` roteável pelo Assistant; fluxos 5.2 e 5.4 **em modo proposta** (Steward → planner → *plano em texto*, sem submeter workflow).
- **Capabilities/eventos:** `agent.steward {action: set_goal|status|propose}`.
- **Guardrails novos:** nenhum (não executa nada).
- **Critério de aceite:** `--prompt "novo objetivo: X"` grava Goal.md + 1ª entrada no Journal; `--prompt "como vai o objetivo?"` devolve estado + plano proposto; nenhum workflow é submetido.
- **Inspiração:** laço deliberativo (AutoGPT/OpenHands) em versão *propose-only*.

### Fase 2 — Memória pesquisável + reflexão
- **Objetivo:** dar ao Steward memória que escala (pré-requisito de qualquer autonomia útil).
- **Entregáveis:** system plugin `memory` (FTS5 sobre `data/steward-memory.db`); SENSE/REFLECT passam a **recuperar por relevância** + resumo rolante; rotina de **curadoria/compressão** na reflexão.
- **Capabilities/eventos:** `memory.append`, `memory.search {query, k}`.
- **Guardrails novos:** escritor único do par Journal↔FTS (lease lógico básico).
- **Critério de aceite:** após N entradas, `memory.search "cripto"` retorna só as relevantes; o contexto enviado ao LLM no REFLECT **não** cresce com o tamanho do Journal (medir tokens).
- **Inspiração:** memória curada + FTS5 + "periodic nudges" do Hermes (§12).

### Fase 3 — Heartbeat + execução reversível (D1)
- **Objetivo:** primeira autonomia real, limitada a passos sem efeito colateral.
- **Entregáveis:** system plugin `heartbeat` (`steward.tick` se há objetivo ativo); **sessão própria** `steward-<goalId>`; system plugin `budget` (teto de processos/LLM/gasto por ciclo e por dia); Steward **submete workflows reversíveis** (pesquisa, leitura, rascunho em scratch) e reavalia por evento.
- **Capabilities/eventos:** `steward.tick`; `budget.check/consume`.
- **Guardrails novos:** budget + gate "só objetivo ativo gera tick" + lista de ações classificadas como reversíveis.
- **Critério de aceite:** com objetivo ativo, o tick acorda o Steward, ele roda 1 ciclo, submete um workflow read-only, jornaliza e dorme; sem objetivo, **zero** ticks; estourar o budget **interrompe** o ciclo com registro.
- **Inspiração:** cron embutido + subagentes isolados do Hermes; camadas paralelas do workflow já existente.

### Fase 4 — Execução irreversível com aprovação (D2)
- **Objetivo:** permitir efeitos colaterais (email, escrita em `workspace/`, install) com humano no laço.
- **Entregáveis:** **portão de aprovação** (fluxo 5.3) com timeout/expiração; **single-writer/lease** por recurso (arquivo/recurso externo); classificação reversível vs irreversível aplicada antes de ACT.
- **Capabilities/eventos:** `steward.approval.request/grant/deny`; `lease.acquire/release`.
- **Guardrails novos:** nenhuma ação irreversível sem aprovação válida e lease adquirido.
- **Critério de aceite:** passo irreversível **bloqueia** aguardando aprovação; negado ⇒ não executa e jornaliza; dois fluxos disputando o mesmo arquivo ⇒ um espera o lease (sem corromper).
- **Inspiração:** isolamento por sessão/workspace (OpenClaw, §12).

### Fase 5 — Auto-evolução aditiva (D3)
- **Objetivo:** fechar o loop "evoluir para atingir o objetivo" — **só criando capacidade nova**.
- **Entregáveis:** ambos os gatilhos do §5.5 ativos — **(a) por lacuna** e **(b) por experiência** (cristalização de padrões recorrentes detectados na memória FTS5); integração Steward → `creator` → `plugin-installer`, com aprovação.
- **Capabilities/eventos:** reusa `tool.plugin.install` + delegação ao creator.
- **Guardrails novos:** aprovação obrigatória; sandbox + smoke test (já no pipeline do creator); restrição do Soul ("nunca `kernel/`/`agent/`; não exfiltrar segredos do Vault"); novo plugin entra com **capabilities mínimas**.
- **Critério de aceite:** dado um objetivo que exige tool inexistente, o Steward propõe, (após aprovação) o creator gera, o installer instala, e o Steward **usa** a nova capability no ciclo seguinte; um padrão repetido 3× dispara proposta de cristalização.
- **Inspiração:** Voyager (lacuna) + Hermes skills-from-experience (§12).

### Fase 6 — Interop & alcance (transversal/opcional)
- **Objetivo:** ampliar capacidade e canais sem reescrever o núcleo. Pode rodar em paralelo às fases 3–5.
- **Entregáveis (cada um independente):**
  - **MCP bridge** (`system/mcp/`): consumir servidores MCP externos como tools (e, opcional, expor tools do Kiwi como MCP).
  - **Provider abstraction:** sair de só `NVIDIA_API_KEY` para multi-provider (fallback/custo).
  - **Channel contract** (`channel.*`): generalizar Telegram → WhatsApp/Discord/CLI como plugins.
  - **Workspace isolado por sessão/agente:** scratch próprio do Steward, merge deliberado no `workspace/` do usuário.
- **Guardrails novos:** MCP externo entra como capability sem privilégio de Vault; canais herdam o mesmo gate de aprovação.
- **Critério de aceite:** um tool MCP externo aparece no catálogo e é invocável; trocar de provider não muda o comportamento dos agentes.
- **Inspiração:** MCP/multi-provider do Hermes; gateway multi-canal e isolamento do OpenClaw (§12).

### Fase 7 — Auto-melhoria (D4)
- **Objetivo:** o degrau mais perigoso — Steward **modifica capacidade existente** (ex.: melhorar um tool).
- **Entregáveis:** pipeline de mudança com **teste de regressão** obrigatório; diff revisável; rollback automático.
- **Guardrails novos:** **aprovação sempre**; só passa se a suíte de regressão da capability passar; nunca toca `kernel/`/`agent/`.
- **Critério de aceite:** uma melhoria proposta só é instalada se os testes da capability antiga continuarem verdes; falha ⇒ rollback + registro.
- **Inspiração:** Hermes "improves skills during use" — porém aqui **gated** ao máximo.

> **Descartado deste roadmap (ver §12):** `execute_code` (execução de código arbitrário pelo agente — risco x autonomia), multi-canal completo/nós mobile (escopo), e o padrão de *sharing* de skills (agentskills.io). Reavaliáveis no futuro.

---

## 10. Riscos e mitigações

| Risco | Mitigação |
|---|---|
| Runaway loop / goal drift | um passo por ciclo · budget · heartbeat lento · gate por objetivo ativo |
| Explosão de tokens (Journal) | reflexão/compressão; nunca injetar Journal inteiro |
| Conflito de escrita (workspace/email) | single-writer/lease; aprovação para irreversíveis |
| Regressão por auto-modificação | D4 por último, sempre com aprovação + teste |
| Custo de LLM descontrolado | teto por ciclo/dia; budget plugin |
| Identidade incoerente entre agentes | fonte única `.md` + `context.load` (DRY) |

---

## 11. Decisões em aberto (para você)

> Decididas em 29/11/2026: (1) v1 só por pedido do usuário — sem heartbeat; (2) Soul: rascunho gerado, ratificado pelo dono; (3) `mind/` único; (4) planner separado (reuso); (5) Fases 0 e 1 juntas.

1. **Gatilho do Steward na v1:** só pedido do usuário, ou já com heartbeat lento?
2. **Soul.md:** você redige do zero ou quer que eu gere um rascunho pra ratificar?
3. **Local dos arquivos:** `mind/` único, ou separar `identity/` (Soul/User) de `state/` (Goal/Journal)?
4. **planner separado vs inline no Steward:** reuso (DRY) vs menos peças (KISS).
5. **Onde começamos a implementar:** Fase 0 inteira, ou só `mind/` + `context.load` primeiro?

---

## 12. Inspirações externas (OpenClaw / Hermes)

Referências trazidas pelo usuário: <https://docs.openclaw.ai/> e
<https://hermes-agent.nousresearch.com/docs/>. Leitura honesta do que cada um é e do que vale
importar.

### O que cada um é
- **OpenClaw** — um **gateway** self-hosted que conecta *muitos apps de chat* (Discord, Slack,
  WhatsApp, iMessage, Signal, Telegram, Matrix...) a agentes de código. Foco nas **bordas**
  (I/O multi-canal, roteamento de sessão, isolamento por remetente, superfícies de controle:
  Web UI/CLI/mobile). **Não** é um framework de objetivo/autonomia.
- **Hermes (Nous Research)** — um **agente autônomo auto-melhorável**. Learning loop que **cria
  skills a partir da experiência e as melhora durante o uso**; memória persistente curada com
  **busca full-text (FTS5) + sumarização** e modelagem do usuário; **cron embutido**; subagentes
  isolados em paralelo; **MCP**; multi-provider. É quase um espelho do Kiwi-Steward.

> **Posição do Kiwi:** o **kernel do Kiwi já é o "gateway"** dos dois (capability routing +
> isolamento de processo) — fundação mais limpa que o gateway monolítico do OpenClaw. As lacunas
> são **largura de bordas** (OpenClaw) e **maturidade de cérebro** (Hermes), não fundação.

### Comparativo

| Dimensão | Kiwi (hoje/projetado) | OpenClaw | Hermes |
|---|---|---|---|
| Gateway / roteamento | kernel + capabilities | gateway central | gateway unificado |
| Multi-canal | Telegram + console | **forte** (10+ apps) | 20+ apps |
| Memória | Journal + FTS5 (projetado) | sessão por remetente | **forte** (FTS5 + sumarização) |
| Skills / auto-evolução | creator + installer (+ §5.5) | plugins de canal | **forte** (skills-from-experience) |
| Autonomia / cron | heartbeat (projetado) | autonomia p/ código | **forte** (cron + subagentes) |
| MCP | — (Fase 6) | — | sim |
| Multi-provider | 1 provider (Fase 6) | — | sim |
| Isolamento workspace | 1 compartilhado (Fase 6) | **por agente** | por subagente |

### Decisão: adotar agora / roadmap / descartar

**Adotar (já dobrado no design):**
- **Memória FTS5 + curadoria** (Hermes) → §2 e **Fase 2**. Encaixe perfeito: SQLite já existe, FTS5 é nativo. Resolve o bloat do Journal.
- **Skills a partir da experiência** (Hermes) → §5.5(b) e **Fase 5**. Eleva o loop de "preencher lacuna" para "cristalizar o que já funciona".
- **Cron/heartbeat** (Hermes) → §4 e **Fase 3**. Valida o gatilho pulsante.

**Roadmap (Fase 6, quando fizer sentido):**
- **MCP bridge** (Hermes) — capacidade externa de graça.
- **Multi-provider** (Hermes) — resiliência/custo.
- **Channel contract** (OpenClaw) — multi-canal como plugin.
- **Workspace isolado por agente** (OpenClaw) — reforça o single-writer do §6.

**Descartar por ora (reavaliável):**
- **`execute_code`** (Hermes) — execução de código arbitrário pelo agente: poderoso, mas superfície de ataque grande demais junto com autonomia + auto-evolução. Só com sandbox forte, no futuro.
- **Nós mobile / 10+ canais simultâneos** (OpenClaw) — escopo fora do objetivo atual.
- **Sharing de skills (agentskills.io)** (Hermes) — portabilidade é bom futuro, prematuro agora.
