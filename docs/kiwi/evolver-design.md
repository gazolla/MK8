# Kiwi — Plano do Evolver (evolução contínua da forma do Kiwi)

> Documento de design e plano de implementação (rascunho vivo, dez/2026). Objetivo: dar ao Kiwi
> um agente integrado ao time — dono do ciclo de **evolução contínua** — capaz de diagnosticar
> problemas recorrentes e ineficiências estruturais, classificar em tipos objetivos de evolução,
> **preparar propostas executáveis e testadas** (via `creator` em modo `modify: true`, sem
> instalar), **verificar eficácia após a aplicação** e **recomendar rollback** quando o resultado
> regredir.
>
> Segue os princípios do `steward-design.md`, `troubleshooter-design.md` e `family-design.md`:
> `kernel/` e `agent/` fechados (só correções genéricas se algo faltar), KISS, DRY, abordagem
> evolutiva incremental (nunca destruir tudo para recomeçar do zero), e governança humana na
> aplicação e no rollback.
>
> **Ideia central: ciclo fechado de engenharia (Diagnosticar → Preparar diff testado → Aplicar pelo
> dono → Verificar eficácia → Manter ou Reverter).** O `evolver` não aplica nem reverte sozinho,
> e não edita skills/prompts (`.md`) em produção — mas entrega evolução pronta para decisão em
> `workspace/evolucao/<AAAA-MM-DD>-<slug>.md` (já com `proposalId` e regressão verde quando o alvo
> é tool Java instalada) e responde pelo pós-operatório depois que o dono aplica.

---

## 0. Ponto de partida — o que já existe e onde estão as lacunas

| Peça / Evidência | Estado atual no Kiwi | Lacuna ou oportunidade para o `evolver` |
|---|---|---|
| `system.workflow.patterns` e `workflows.db` | Existe em `system/workflow/` (tag `awareness`); agrupa DAGs `DONE` de 2+ tarefas em 7 dias (`originAgent`, `minCount`); `workflows` guarda `created_at` e `updated_at` | Só enxerga DAGs submetidos ao `WorkflowEngine` (R3); chamadas diretas do `assistant` em R1/R2 ficam fora; não há série histórica persistida de latência/tokens por plugin |
| `system.triage.incidents`, `system.logs.tail`, `system.health` | Existem em `system/triage/`; incidentes guardam `status` (`proposta`, etc.), `count` e histórico de 7 dias; `logs.tail` devolve o fim do log mascarado | Compartilham a tag `troubleshooting` com capabilities mutáveis (`restart`, `learn`, `level`) |
| `troubleshooter` (`agents/troubleshooter/persona.md`) | Apaga incêndios reativamente: reinicia, corrige rotina, acha caminho alternativo; ao achar bug/Exception em código, encerra com `OUTCOME: proposal` só em texto | Ninguém pega esses incidentes `status: "proposta"` nem exceções recorrentes para preparar um diff testado com caso de regressão e acompanhar depois |
| `context.load` (`soul`, `user`, `lessons`) | Existe em `system/context/`; `owners` já bloqueia `context.save` para não-donos | `context.load` e `context.save` compartilham a tag `context`; uma tag `context-read` evita expor `save` no schema do `evolver` |
| `budget.status` e `budget.approval.list` | Existem em `system/budget/` (tag `budget`); `neverStanding` bloqueia acordo permanente para `create`/`propose`/`apply` | `budget.status` só traz o total **de hoje** para `steward` e `troubleshooter` (`assistant` é ilimitado); precisa incluir `tool.plugin.rollback` em `neverStanding` |
| `PluginInstallerTool` (`data/proposals/`) | Em `apply()`, **já salva o backup completo em `data/proposals/<id>/previous/`** e valida `requireCapabilitiesKept()`, build, `smokeGate` e `regression.json` | (1) Não existe `tool.plugin.rollback` para restaurar `previous/` atomicamente; (2) falta `appliedHash` em `meta.json` para rollback seguro; (3) falta `tool.plugin.proposals` read-only; (4) `stage()`/`promote()` para `type=agent` apagaria arquivos irmãos (`mind.md`, `workspace.md`); (5) falta gate estático para `type=agent` |
| `agent.create` (`creator`) | Com `modify: true` chama `tool.plugin.propose` (nada instalado); sem `modify` chama `tool.plugin.install` (instala na hora) | O `evolver` só pode delegar ao `creator` em modo **`modify: true`** sobre **tool Java instalada** — nunca para instalar plugin novo sem o "sim" do dono |
| `steward` ("From experience") | `agents/steward/persona.md` chama `system_workflow_patterns` para propor agente reutilizável | Precisa filtrar `originAgent: "steward"` (dentro da sua `Pasta`) para não sobrepor com o `evolver` |

**Diagnóstico:** o Kiwi já tem pronto-socorro (`triage` + `troubleshooter`), fábrica de código
(`creator` + `coder`) e backup por proposta (`data/proposals/<id>/previous/`), mas não tem
ninguém responsável por **fechar o ciclo evolutivo**: transformar sinais recorrentes em melhoria
cirúrgica testada, conferir se ela realmente funcionou em produção e oferecer rollback limpo se
regrediu.

---

## 1. Princípios, KISS/DRY e fronteiras

1. **Integrado à execução, mas sem aplicar nem reverter sozinho.** Para plugins Java instalados,
   o `evolver` não fica só no discurso: delega ao `creator` em modo `modify: true` (`maxDelegations: 1`)
   para entregar um **`proposalId` compilado, testado no `smokeGate` e aprovado na suíte de
   regressão**. Quem executa `tool.plugin.apply` e `tool.plugin.rollback` é sempre o dono.
2. **Abordagem evolutiva — KISS e DRY obrigatórios (nada de destruir e recomeçar do zero):**
   - **Menor corte (*minimal diff*):** toda spec enviada ao `creator {modify: true}` exige a menor
     mudança que resolve o sintoma, preservando capabilities, assinaturas e comportamentos
     existentes (`requireCapabilitiesKept()` garante isso em código), sem dependências novas sem
     justificativa.
   - **Sem refatoração estética:** evolução só nasce de sintoma observado (incidente, Exception,
     lição repetida, gargalo/padrão em 7 dias) ou pedido explícito do dono (R7).
   - **1 evolução ativa por plugin:** nunca propor mudança B num plugin que já tem proposta
     `proposed` aberta ou ficha `em observação` aguardando `verify`.
   - **Reuso máximo (DRY):** nenhuma tabela nova em SQLite, nenhum plugin novo de rollback
     (reutiliza `previous/` e `promote()` no `PluginInstallerTool`), nenhum arquivo novo em
     `mind/` (o histórico vive nas fichas em `workspace/evolucao/` + `data/proposals/`).
3. **Sem edição automática de skills/prompts (`.md`).** Tools Java têm compilador, `smokeGate`,
   `regression.json` e backup `previous/`. Arquivos `.md` (`agents/assistant/persona.md`,
   `agents/team.md`, personas existentes) são a constituição operacional do Kiwi e não têm
   compilador — risco real de *prompt drift* e regressão silenciosa no `RoutingEval`. Para
   qualquer ajuste em `.md`, o `evolver` grava uma **sugestão editorial** na ficha em
   `workspace/evolucao/` para o dono revisar e aplicar no Git.
4. **Sem frequência diária.** Evolução precisa de massa crítica (janela de 7 dias) para evitar
   *overfitting* e fadiga de proposta. A v1 roda **sob demanda via R7** (análise, proposta e
   verificação); revisão automática só entra como opção **semanal** (`everyHours: 168`) na Fase 3,
   com gate sem LLM.
5. **Fora do alcance (invariantes):** `kernel/`, runtime `agent/`, `Soul.md` (só muda ratificada
   pelo dono), cofre (`vault`/segredos), escolha de modelos LLM e a própria persona `agents/evolver`.
6. **Fronteira seca com o time:**
   - **Incêndio agora** (reiniciar, contornar erro na hora, corrigir rotina quebrada, registrar
     incidente `#N` como `proposta`) → **`triage` + `troubleshooter`**.
   - **Transformar incidente `proposta`, Exception recorrente, lição repetida ou gargalo em
     melhoria testada + validar pós-apply + recomendar rollback** → **`evolver`**.
   - **Construir código / gerar diff / rodar gates** → **`creator` + `coder` + `PluginInstallerTool`**.
   - **Meta de longo prazo do dono** (dentro de uma `Pasta`, com `mind/goals/`) → **`steward`**
     (`originAgent: "steward"`).

---

## 2. Catálogo fechado de tipos de evolução

Toda evolução gerada pelo `evolver` deve declarar exatamente **um** destes 5 tipos — cada um com
evidência objetiva, modo de preparação e critério verificável no `verify`:

| Tipo | Movimento | Evidência concreta | Preparação pelo `evolver` | Critério objetivo no `verify` |
|---|---|---|---|---|
| **1. `bugfix-recorrente`** | Melhor | Incidente em `system.triage.incidents` com `status: "proposta"` ou `count >= 2`; ou `Exception`/stacktrace repetida em `system.logs.tail` | Chama `agent.create {modify: true, type: "tool", ...}` com correção cirúrgica + **`smokeTest` reproduzindo o bug** (entra no `regression.json`) → gera `proposalId` + ficha | Assinatura do incidente/Exception cai para **0** após `appliedAt` e `system.health` sem queda do plugin |
| **2. `hardening-contrato`** | Melhor | `Lessons.md` repete workarounds para o mesmo plugin/tema (formato, timezone, charset, parâmetros opcionais) ou erros repetidos de entrada/parsing no `triage` | Chama `agent.create {modify: true, type: "tool", ...}` para normalizar entrada/saída ou melhorar mensagem de erro + caso no `regression.json` → gera `proposalId` + ficha | Sem novas lições no tema e sem novos erros de contrato na capability |
| **3. `eficiencia-fluxo`** | Melhor | Workflows lentos (`created_at` → `updated_at` em `workflows.db`), timeouts/`stuck workflow` no `triage`, ou DAGs inchados em `system.workflow.patterns` (ex.: payload excessivo causando `max … reached`) | Se o gargalo está numa **tool Java** (ex.: falta filtro/limite/cache curto local): chama `agent.create {modify: true}` → `proposalId` + ficha. Se está no **roteamento/prompt**: ficha `editorial_suggestion` | Menor duração/nº de tasks nos workflows do mesmo tipo ou fim dos timeouts/`stuck` |
| **4. `consolidacao-padrao`** | Mais | `system.workflow.patterns` (`originAgent: "assistant"`, `minCount: 3` em 7 dias): mesmo DAG de 2+ tarefas repetido sem capacidade única | **Não instala:** grava ficha `tool_proposal` com `spec` completa (capability única, entradas/saídas, limites, segredos) pronta para o dono autorizar R4 | Padrão repetido deixa de aparecer em `system.workflow.patterns` (N tasks → 1) |
| **5. `especializacao-recorte`** | Especializar | Pedido explícito do dono (R7) ou concentração clara de padrões/lições num subdomínio (respeitando `User.md`, sem ler `Journal.md`) | Grava ficha `editorial_suggestion` (ou `tool_proposal` para tool estreita) em etapas separadas — **mantendo o caminho antigo intacto** até a etapa nova ser validada | Adoção real sem regressão nas rotas existentes (`RoutingEval ≥ 90%`) |

> **Fora do catálogo (recusado por padrão):** refatoração estética sem sintoma, reescrita total de
> plugin funcional, otimização de performance sem métrica observada (o Kiwi ainda não persiste
> série histórica de latência em ms nem de tokens por plugin).

---

## 3. Ciclo fechado: propor → aplicar → verificar → manter ou reverter

```
  Sinais reais (triage "proposta", logs/Exceptions,       Pedido explícito do dono (R7)
  Lessons.md, workflow.patterns, workflows lentos)        ("evolua / especialize / revise")
                        │                                               │
                        └───────────────────────┬───────────────────────┘
                                                ▼
                      1. EVOLVER (action: review | propose)
                         • Lê Soul, User, evolucao/, tool.plugin.proposals, approvals
                         • Escolhe 1 evolução tipada (1–5) + hipótese verificável
                         • Tool Java instalada? ──▶ delega 1× ao creator (modify: true)
                                                    → build + smokeGate + regression.json
                                                    → proposalId + diff.txt (NADA instalado)
                         • Grava ficha em workspace/evolucao/<data>-<slug>.md
                         • Entrega resumo curto ao dono via assistant
                                                │
                                                ▼
                      2. DONO decide ("aplique a proposta p-…" | edita .md no Git | recusa)
                         • tool.plugin.apply: salva snapshot em data/proposals/<id>/previous/,
                           grava appliedHash em meta.json, aplica atomicamente
                                                │
                                                ▼  (sob demanda R7 ou onceAt +48–72h na Fase 3)
                      3. EVOLVER (action: verify, proposalId)
                         • Compara sinais ANTES vs DEPOIS de meta.appliedAt
                         • Atualiza Status da ficha em workspace/evolucao/:
                             ├─ EFICAZ        → Status: validada
                             ├─ INCONCLUSIVO  → Status: em observação (pouco uso)
                             └─ REGRESSÃO     → Status: rollback recomendado
                                                │
                                                ▼  (se regressão + aprovação do dono)
                      4. ROLLBACK (tool.plugin.rollback {proposalId})
                         • Verifica appliedHash + previous/ no PluginInstallerTool
                         • Restaura versão anterior atomicamente via promote()
                         • Marca meta.status = "rolled_back" e ficha Status: revertida
```

---

## 4. Contrato do agente (`agents/evolver/`)

### 4.1 Manifesto (`agents/evolver/plugin.json`)

- **Lifecycle:** `on-demand`, `idleTimeoutSeconds: 900`.
- **Modelo:** mesmo perfil analítico de `steward`/`planner` (temperatura baixa `0.1`–`0.2`,
  `maxTokens: 4096`).
- **Configuração de runtime (`agent`):**
  - `"skillsDir": "."`
  - `"include": ["../team.md"]`
  - `"briefing": { "capability": "context.load", "input": { "scope": "lessons" }, "title": "Team lessons that may apply to this task" }`
  - `"catalogInPrompt": true` (enxerga todas as capabilities e tags instaladas sem tool call extra)
  - `"maxRounds": 10`
  - `"maxDelegations": 1` (**no máximo 1 delegação ao `creator`, exclusiva para `modify: true`**)
  - `"maxToolCalls": 14`
  - `"maxConcurrentMissions": 1`
  - `"seeInternalTools": false` (**não enxerga `tool.plugin.install`, `propose`, `apply`, `rollback` nem `secret.*`**)
  - `"toolTags": ["awareness", "context-read", "filesystem", "create"]`

### 4.2 Superfície de tools

| Origem | Capabilities visíveis ao `evolver` | Tag | Papel |
|---|---|---|---|
| Catálogo (`catalogInPrompt: true`) | Todas as capabilities e tags instaladas | — | Saber o que o Kiwi já tem e evitar duplicação |
| `system/workflow` | `system.workflow.patterns`, `system.workflow.status` | `awareness` (já existe) | DAGs repetidos em 7 dias, duração (`created_at`/`updated_at`) e status de workflows |
| `system/triage` | `system.triage.incidents`, `system.logs.tail`, `system.health` | `awareness` *(adicionar)* | Incidentes `proposta`/repetidos, stacktraces mascarados nos logs e saúde pós-apply |
| `system/budget` | `budget.status`, `budget.approval.list` | `awareness` *(adicionar)* | Aprovações pendentes/negadas recentes (não insistir em proposta recusada) |
| `system/plugin-installer` | `tool.plugin.proposals` *(nova, read-only)* | `awareness` *(nova)* | Listar propostas em `data/proposals/` (`proposed`, `applied`, `rolled_back`) com `appliedAt` e alvo |
| `system/context` | `context.load`, `context.status` | `context-read` *(adicionar)* | Ler `Soul.md`, `User.md` e `Lessons.md`; **sem** acesso a `context.save` |
| `tools/filesystem` | `tool.filesystem.op` | `filesystem` (já existe) | Ler `mk8/projects/Kiwi/...` (read-only), `data/proposals/<id>/diff.txt` e `evolucao/`; gravar/atualizar **apenas** fichas dentro de `evolucao/` (`writePrefixes`) |
| `agents/creator` | `agent.create` | `create` (já existe) | **Apenas `modify: true` sobre `type: "tool"` instalada** (gera `proposalId` + `diff.txt` sem instalar; 1 delegação máxima) |

> **Dupla blindagem contra escrita indevida:**
> 1. **`FileSystemTool` (`workspace.writePrefixes`):** restringe em código qualquer `write`/`append`
>    do `evolver` ao prefixo `evolucao/` e bloqueia `delete` — impossível corromper outros arquivos
>    do `workspace/` ou qualquer arquivo em `mk8/`.
> 2. **`PluginInstallerTool`:** bloqueia em código `propose`/`install` sobre `agents/evolver`,
>    exige `requireCapabilitiesKept()` + `regression.json` para tools, e mantém `apply`/`rollback`
>    como `internal: true` + `neverStanding` (só executam mediante aprovação explícita do dono).

### 4.3 Capability `agent.evolve`

| Campo | Obrigatório | Valores / Significado |
|---|---|---|
| `action` | sim | `review` (analisa sinais recentes e gera 1 evolução ou `none`), `propose` (pedido explícito do dono pela R7 com `spec`), `verify` (verifica eficácia de uma proposta já aplicada e recomenda manter ou reverter), `cycle` *(Fase 3 — semanal)* |
| `spec` | opcional | Obrigatório em `action=propose`: direção ou dor declarada pelo dono |
| `proposalId` | opcional | Usado em `action=verify`: `p-<plugin>-<n>` a verificar (se omitido, verifica a proposta `applied` mais recente ainda não validada) |
| `focus` | opcional | Filtro opcional em `action=review`: tipo de evolução (`bugfix-recorrente`, `hardening-contrato`, `eficiencia-fluxo`, `consolidacao-padrao`, `especializacao-recorte`) ou nome de plugin |

### 4.4 Produto do `evolver` — ficha em `workspace/evolucao/` + resumo curto

O produto entregue (`Delivers` no `team.md`) é uma **ficha durável de evolução em
`workspace/evolucao/<AAAA-MM-DD>-<slug>.md` + resumo curto no chat** (e nenhum arquivo quando
`OUTCOME: none`):

1. **Sem candidato sólido (`action=review` ou `cycle`):**
   - Não grava arquivo. Retorna `OUTCOME: none` + 1 frase dizendo quais fontes foram checadas.
2. **Proposta (`action=review` ou `propose`) — Ficha `workspace/evolucao/<AAAA-MM-DD>-<slug>.md`:**
   ```markdown
   # Evolução — <título curto>

   - **Data:** AAAA-MM-DD
   - **Tipo:** bugfix-recorrente | hardening-contrato | eficiencia-fluxo | consolidacao-padrao | especializacao-recorte
   - **Tipo de saída:** ready_proposal | tool_proposal | editorial_suggestion
   - **Alvo:** <plugin ou arquivos .md>
   - **ProposalId:** <p-... ou "nenhum (aguarda autorização / revisão manual)">
   - **Status:** proposta

   ## Evidências
   - Incidentes `#N`, trecho mascarado de log, padrão em `workflows.db`, lições em `Lessons.md` ou pedido R7.

   ## O que muda (menor corte KISS/DRY) e o que NÃO muda
   - Escopo cirúrgico; capabilities preservadas; `kernel/`, `agent/`, `Soul.md`, `vault` e `evolver` intocados.

   ## Diff / Especificação / Sugestão
   - Se `ready_proposal`: resumo do diff (`data/proposals/<id>/diff.txt`) + novo caso de regressão que passou.
   - Se `tool_proposal`: bloco `spec` pronto para R4 (`creator`).
   - Se `editorial_suggestion`: trecho sugerido por arquivo `.md` + testes (`AgentPluginsTests`, `RoutingEval`).

   ## Critério de verificação (pós-apply)
   - Hipótese objetiva e sinais a conferir em `action: verify` (ex.: 0 ocorrências de `#14` em 48–72h).

   ## Próximo passo (depende do dono)
   - Ex.: `"aplique a proposta p-..."` | `"pode criar essa tool"` | revisão manual no Git.

   ## Verificação pós-apply
   - *(preenchido por `action: verify`: data, veredito EFICAZ / INCONCLUSIVO / REGRESSÃO, evidências e recomendação de rollback se aplicável)*
   ```
3. **Resumo curto retornado ao `assistant` (`capability.result`, 4–6 linhas):**
   - `OUTCOME: ready_proposal | tool_proposal | editorial_suggestion | verified | rollback_recommended | none`
   - **Arquivo:** `evolucao/<AAAA-MM-DD>-<slug>.md`
   - **Tipo e alvo** (1 linha)
   - **Evidência / veredito** (1 linha)
   - **Próximo passo** (1 linha: `"aplique a proposta p-..."`, `"reverta a proposta p-..."`, `"pode criar..."` ou revisão no Git)

---

## 5. Rota R7 e comandos de rollback no `assistant`

Em `agents/assistant/persona.md` (tabela *Where each message goes*):

| Rota | Quando | O que o `assistant` faz |
|---|---|---|
| **R7 Evolution** | O dono pede para avaliar/evoluir o Kiwi, especializar um papel, ou verificar o resultado de uma evolução (*"avalie o que podemos melhorar no Kiwi"*, *"veja os erros recorrentes para corrigir"*, *"especialize o Kiwi para…"*, *"verifique se a evolução `p-…` funcionou"*) | Chama `agent.evolve` (`action: "review"`, `"propose"` + `spec`, ou `"verify"` + `proposalId`). Entrega o resumo curto e a ficha `evolucao/<data>-<slug>.md` (anunciada automaticamente no canal). **Nunca** executa `apply`, `rollback` nem `creator` (para plugin novo) sem confirmação explícita do dono. |

**Aplicar e reverter (sempre na palavra do dono):**
- *"aplique a proposta `p-…`"* → já existe na R4 (DAG de 1 tarefa com `tool.plugin.apply {proposalId}`).
- *"reverta / faça rollback da proposta `p-…`"* → mesmo padrão na R4: pede ao `planner` um DAG de 1 tarefa com `tool.plugin.rollback {proposalId}` e submete (o dono pediu explicitamente na conversa).

**Desempate R4 vs R5 vs R6 vs R7:**
- *"Crie a tool X"* / *"altere o plugin Y para Z"* (pedido direto com o que mudar) → **R4** (`creator`).
- *"Acompanhe X até o mês que vem"* (meta do dono) → **R5** (`steward`).
- *"Isso aqui acabou de falhar / quebrou agora"* (incidente pontual) → **R6** (`troubleshooter`).
- *"Avalie problemas recorrentes / eficiência / como evoluir ou especializar o Kiwi"* / *"verifique se a evolução `p-…` deu certo"* → **R7** (`evolver`).

---

## 6. Plano de implementação por fases

### Fase 0 — Infraestrutura de proposta, verificação e rollback (pré-requisito, zero mudança em `kernel/`/`agent/`)

1. **Superfície `awareness` / `context-read`:**
   - `system/triage/plugin.json`: adicionar `"awareness"` em `system.triage.incidents`, `system.logs.tail` e `system.health`.
   - `system/budget/plugin.json`: adicionar `"awareness"` em `budget.status` e `budget.approval.list`; adicionar `"tool.plugin.rollback"` em `approvals.neverStanding`.
   - `system/context/plugin.json`: adicionar `"context-read"` apenas em `context.load` e `context.status`.
2. **`system/plugin-installer/` (`PluginInstallerTool.java` + `plugin.json`):**
   - **`tool.plugin.proposals`** (tag `awareness`, `internal: false`): lista `data/proposals/*/meta.json` filtrável por `status` (`proposed`, `applied`, `rolled_back`, `failed`, ou todos), trazendo `id`, `type`, `name`, `target`, `status`, `createdAt`, `appliedAt`, `rolledBackAt`, `gate`.
   - **`appliedHash` em `apply()`:** após `install()` concluir com sucesso em `apply()`, gravar `appliedHash = hashDir(destDir)` em `meta.json` (além do `installedHash` anterior).
   - **`tool.plugin.rollback {proposalId}`** (tags `["plugin", "rollback"]`, `internal: true`, `allowedCallerTypes: ["system", "agent"]`): valida `meta.status == "applied"`, existência de `data/proposals/<id>/previous/` e que `hashDir(destDir)` ainda bate com `appliedHash`; restaura `previous/` atomicamente usando `promote()` (para o processo atual, move de volta, dispara `system.catalog.refresh`); atualiza `meta.status = "rolled_back"` e `rolledBackAt`.
   - **Hardening para `type=agent`:** em `stage()`, copiar arquivos `.md` irmãos existentes (`mind.md`, `workspace.md`, `pipeline.md`) antes de sobrepor `plugin.json`/`persona.md`; adicionar gate estático de contrato (`AgentPluginsTests`); recusar em código qualquer `install`/`propose` com `type="agent"` e `name="evolver"`.
3. **`tools/filesystem/` (`FileSystemTool.java` + `plugin.json`):**
   - Adicionar `workspace.writePrefixes` (mapa opcional `<agente>: ["evolucao/"]`): um agente listado só executa `write`/`append` dentro dos prefixos autorizados e nunca `delete`.
4. **Alinhamento de fronteira no `steward` e no `troubleshooter`:**
   - `agents/steward/persona.md` (*From experience*): filtrar `originAgent: "steward"` em `system_workflow_patterns`.
   - `agents/troubleshooter/persona.md` (linha de regressão pós-atualização): mencionar que o dono pode pedir `"reverta a proposta <id>"` (`tool.plugin.rollback`).
5. **Critério de aceite da Fase 0:**
   - Todas as 17 suítes atuais + `Smoke --no-build` verdes;
   - `InstallerTests.java` cobrindo: `tool.plugin.proposals`, ciclo completo `propose → apply → rollback` (restaurando código e bloqueando rollback se o plugin mudou depois do `apply`), preservação de `.md` irmãos em `type=agent`, bloqueio de auto-edição em `evolver`, gate estático de `type=agent`;
   - `WorkspaceTests.java` / `SecurityTests.java` cobrindo `writePrefixes` (permite `evolucao/*.md`, recusa escrita fora de `evolucao/` e recusa `delete`).

---

### Fase 1 — `agents/evolver` + rota R7 (ciclo fechado sob demanda)

1. **Criar `agents/evolver/plugin.json`** (§4.1: `agent.evolve`, `maxDelegations: 1`, `seeInternalTools: false`, `catalogInPrompt: true`, `toolTags: ["awareness", "context-read", "filesystem", "create"]`).
2. **Criar `agents/evolver/persona.md`** com os três fluxos explícitos:
   - **`review` / `propose`:** lê `Soul.md`, `User.md`, `evolucao/`, `tool_plugin_proposals` e `budget_approval_list`; coleta sinais (`triage.incidents`, `logs.tail`, `Lessons.md`, `workflow.patterns`, `workflow.status`); verifica regra de **1 evolução ativa por plugin**; escolhe 1 dos 5 tipos (§2); quando for tool Java instalada (`bugfix-recorrente`, `hardening-contrato`, `eficiencia-fluxo` em tool), chama `agent.create` **estritamente com `modify: true`** + exigência de menor corte + caso de regressão; grava a ficha em `evolucao/<AAAA-MM-DD>-<slug>.md` e devolve resumo curto.
   - **`verify`:** lê `tool_plugin_proposals` (`appliedAt`, `target`) + a ficha correspondente em `evolucao/`; coleta `system_health`, `system_triage_incidents`, `system_logs_tail` do plugin alterado e `system_workflow_status`/`patterns` após `appliedAt`; classifica `EFICAZ` / `INCONCLUSIVO` / `REGRESSÃO`; atualiza a seção `Verificação pós-apply` e o `Status:` da ficha (com `withVersion: true`); se `REGRESSÃO`, devolve `OUTCOME: rollback_recommended` com o comando `"reverta a proposta <id>"`.
3. **Atualizar `agents/creator/pipeline.md`:**
   - Reforçar a regra de menor corte em `modify: true` (preservar contrato e sempre incluir caso de regressão quando o spec pedir correção de bug).
4. **Cartão do evolver e `agents/assistant/persona.md`:**
   - Escrever o cartão do `evolver` no fim da descrição de `agent.evolve` (o time vem do catálogo; `agents/team.md` não lista agentes) — entrega: `ficha de evolução em workspace/evolucao/ (com proposalId testado para tools) + verificação pós-apply`).
   - Adicionar rota **R7** e comando de **rollback** na R4 em `agents/assistant/persona.md`.
5. **Atualizar documentação:**
   - `projects/Kiwi/docs/componentes.md` (incluir `evolver`, `workspace/evolucao/`, `tool.plugin.proposals`, `tool.plugin.rollback`).
   - `projects/Kiwi/README.md` (menção breve ao `evolver` e rollback de propostas).
6. **Testes e critério de aceite da Fase 1:**
   - `tests/AgentPluginsTests.java` passa incluindo `agents/evolver`;
   - `tests/SecurityTests.java` garante que `SkillLoader.discoverTools()` do `evolver` **nunca** inclui `tool.plugin.install`, `tool.plugin.propose`, `tool.plugin.apply`, `tool.plugin.rollback`, `system.workflow.submit`, `system.triage.restart`, `context.save` nem `secret.*`;
   - Novo `tests/EvolverTests.java`: valida contrato do manifesto, `maxDelegations == 1`, confinamento em `evolucao/`, ausência de arquivo em `OUTCOME: none`, atualização da ficha em `verify` e integração com `tool.plugin.proposals`/`rollback`;
   - `tests/fixtures/routing-cases.json` ganha casos para R7 (`review`, `propose`, `verify`) e desempate R4/R6/R7.

---

### Fase 2 — Validação ao vivo e calibração (1–2 semanas de uso real)

1. Rodar `jbang tests/RoutingEval.java` para garantir ausência de regressão em R0–R6 (meta ≥ 90%).
2. Validar os 4 cenários ponta a ponta com LLM real:
   - **`bugfix-recorrente`:** incidente `proposta` real ou simulado → `evolver` chama `creator {modify: true}` → diff + teste de regressão → dono aplica → `evolver verify` confirma `EFICAZ` (`Status: validada`);
   - **Rollback:** proposta aplicada que gera erro → `evolver verify` retorna `rollback_recommended` → dono pede `"reverta a proposta p-..."` → `tool.plugin.rollback` restaura `previous/` e sistema volta ao normal;
   - **`consolidacao-padrao` / `especializacao-recorte`:** gera ficha em `workspace/evolucao/` sem instalar nem tocar em `.md`;
   - **`review` sem sinal:** responde `OUTCOME: none` sem chamar `creator` e sem criar arquivo.
3. Calibrar `agents/evolver/persona.md` com base em ruído/clareza real.

---

### Fase 3 — Automação leve (opcional, só após validar a Fase 2)

1. **Agendamento automático do `verify` pós-apply (`onceAt`):**
   - Ao concluir `tool.plugin.apply` de uma proposta ligada a uma ficha em `workspace/evolucao/`, o `assistant` (ou um gancho leve no fluxo) agenda **1 rotina `onceAt`** para `+48h` ou `+72h` invocando `agent.evolve {action: "verify", proposalId: "..."}` — a rotina se auto-remove depois de rodar e entrega o veredito como nota `📌` ao dono.
2. **Revisão semanal com gate sem LLM (`everyHours: 168`):**
   - Adicionar `skipIfEmpty: true` em rotinas do `WorkflowEngine` **ou** um gate semanal leve no `HeartbeatPlugin` que checa `system.workflow.patterns` + incidentes `proposta` ainda sem ficha/proposta aberta; só acorda `agent.evolve {action: "cycle"}` quando existe candidato real (teto de 1 por semana via `budget.policies.evolver`).
3. **Fechar o ponto cego de R1/R2 e latência (se necessário):**
   - Se a Fase 2 mostrar gargalos relevantes fora do `WorkflowEngine`, adicionar um agregador leve de sequências de delegação + duração média por capability (somente metadados numéricos, sem texto de conversa nem abrir `sessions-*.db`).
4. **Proposta de plugin novo sem instalar (opcional):**
   - Estender `tool.plugin.propose` com `createNew: true` para que `consolidacao-padrao` também possa gerar `proposalId` testado antes do "sim" do dono.

---

## 7. Mudanças em componentes existentes (resumo)

| Componente | Mudança | Fase |
|---|---|---|
| `system/triage/plugin.json` | Tag `awareness` em `incidents`, `logs.tail` e `health` | 0 |
| `system/budget/plugin.json` | Tag `awareness` em `status` e `approval.list`; `tool.plugin.rollback` em `neverStanding` | 0 |
| `system/context/plugin.json` | Tag `context-read` em `load` e `status` | 0 |
| `system/plugin-installer/` | `tool.plugin.proposals`, `appliedHash`, **`tool.plugin.rollback`**, preservar `.md` irmãos em `stage()`, gate estático `type=agent`, bloqueio de auto-edição em `evolver` | 0 |
| `tools/filesystem/` | `workspace.writePrefixes` restringindo escrita do `evolver` a `evolucao/` (sem `delete`) | 0 |
| `agents/steward/persona.md` | Filtrar `originAgent: "steward"` em *From experience* | 0 |
| `agents/troubleshooter/persona.md` | Referenciar rollback via `"reverta a proposta <id>"` quando plugin alterado recentemente quebra | 0 |
| `agents/evolver/` | Novo agente (`plugin.json` + `persona.md`) | 1 |
| `agents/creator/pipeline.md` | Reforçar menor corte + caso de regressão em `modify: true` | 1 |
| `agents/evolver/plugin.json` | Cartão do time no fim da descrição de `agent.evolve` | 1 |
| `agents/assistant/persona.md` | Rota **R7** + comando `"reverta a proposta <id>"` na R4 | 1 |
| `docs/componentes.md`, `README.md` | Documentar `evolver`, `workspace/evolucao/`, `tool.plugin.proposals` e `tool.plugin.rollback` | 1 |
| `tests/` | `InstallerTests`, `WorkspaceTests`, `SecurityTests`, `AgentPluginsTests`, `EvolverTests`, `routing-cases.json` | 0–1 |
| `system/workflow/` ou `system/heartbeat/` | `onceAt` automático de `verify` + gate semanal sem LLM (`everyHours: 168`) | 3 (opcional) |
| `kernel/` e `agent/` | **Nenhuma mudança** | — |

---

## 8. Como medir se o `evolver` está valendo a pena

- **Taxa de aproveitamento:** % de fichas/propostas que o dono decide aplicar (meta > 50%).
- **Taxa de eficácia pós-apply:** % de propostas aplicadas que chegam a `Status: validada` no `verify` sem precisar de rollback (meta > 80%).
- **Tempo de reversão:** em caso de regressão, rollback concluído em 1 comando do dono (`tool.plugin.rollback`) sem intervenção manual no disco.
- **Zero efeitos colaterais:** 0 plugins instalados/aplicados/revertidos sem aprovação do dono, 0 `.md` editados automaticamente, 0 regressão em `RoutingEval` (≥ 90%).

---

## 9. Decisões em aberto (para antes da Fase 3)

1. **Modelo do `evolver`:** começar com o modelo intermediário do `steward` ou o modelo mais forte do `creator` (já que roda sob demanda / no máximo 1× por semana)?
2. **Janela padrão do `verify`:** `48h` ou `72h` após `appliedAt` (ou configurável por tipo: `24h` para `bugfix-recorrente` e `7 dias` para `consolidacao-padrao`/`eficiencia-fluxo`)?
3. **Na Fase 3, onde mora o gate semanal sem LLM:** `skipIfEmpty` genérico em rotinas do `WorkflowEngine` ou segundo gatilho no `HeartbeatPlugin`?
