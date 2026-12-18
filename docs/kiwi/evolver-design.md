# Kiwi — Evolver: a instância que cuida da própria evolução

> Documento de design e plano (dez/2026). Substitui o rascunho anterior, que previa um agente grande
> e sob demanda. Este é **incremental**: cada fase entrega valor sozinha e aproveita o que o Kiwi já
> tem. `kernel/` e `agent/` ficam intocados; os plugins vivem em `gazolla/mk8-plugins`.

## 1. Escopo e fronteira

O evolver evolui **a própria instância** (os plugins, as rotas e os agentes do Kiwi), nunca o
software do usuário.

| Papel | Plugins | Onde |
|---|---|---|
| Evolução da instância | creator, coder, evolver, plugin-installer (propose → apply → rollback) | receitas `kiwi` e `kiwi-dev` |
| Fontes de sinal (compartilhadas) | troubleshooter, triage, context | também nas receitas sem creator; **não dependem** do evolver |

- **"O Kiwi"** (um plugin, uma rota, um agente da instância) → troubleshooter apaga o incêndio; o
  evolver acompanha e melhora.
- **"O software do usuário"** (repositórios, Sentry, deploy) → time próprio da `kiwi-dev`, com plano
  separado (agente de engenharia externa, `tool.github.commit` guardado, testes no CI do usuário).

O evolver declara `requires.plugins` (`plugin-installer`, `triage`), conferido pela plataforma.

## 2. Ponto de partida (o que já existia)

| Peça | Já fazia | Faltava |
|---|---|---|
| troubleshooter | resolve cada caso; pede ao creator uma proposta (`modify: true`, uma vez); grava lições (L1, L2 contadas) | prometia "voltar à versão anterior" sem capability que o fizesse |
| plugin-installer | `propose` e `apply` com gates; guarda a versão anterior em `previous/` | rollback; listar propostas; propostas de agente apagavam `mind.md` e não tinham gate |
| triage | incidentes com `count`, `source`, `opened`, `updated` (7 dias) | só vê `system.error` (log `ERROR`) e falhas de workflow |
| context | lições contadas (`recurring`) | data da última ocorrência |
| heartbeat | acorda o steward sem LLM quando há meta | só serve ao steward |

Dados de uma instância real (dez/2026): 4 propostas (3 aplicadas sem caminho de volta, 1 pendente
há 13 dias), 2 incidentes, nenhuma repetição. Conclusão: rollback e acompanhamento de propostas são
necessários já; a revisão por LLM (E2) só se justifica com dados de repetição.

## 3. Autonomia

Sob demanda foi descartado: o sistema administra a própria evolução. O padrão é o do Kiwi —
**um plugin de sistema persistente decide sem LLM** e só então aciona quem trabalha.

| Ação | Quem decide |
|---|---|
| detectar, verificar, lembrar, expirar | automático, por regra |
| rollback em regressão objetiva | automático (configurável; restaura código, não `data/`) |
| propor correção (E2) | automático, via creator |
| apply | **o dono** ("aplique a proposta p-…"); `autoApply` opcional só depois de medir eficácia |

O rollback automático roda sem `sessionId` (o `AccessInterceptor` só barra chamadas `guarded` com
sessão): o sistema pode **reverter** sozinho, nunca **aplicar**.

## 4. Sinais

Além de tool e plugin, rota e comportamento de agente. O troubleshooter classifica a lição contada:

| Tema | Critério | Leva a |
|---|---|---|
| `gap <necessidade>` | nenhuma capability serve | tool nova (L3) |
| `route <capability>` | resolvido na 1ª tentativa com uma capability que o assistant podia chamar direto | cartão ou persona do assistant |
| `agent <id>` | colega devolveu erro, recusa, formato errado ou estourou limite | persona do agente |
| `tool <id>` | defeito no código | proposta de código |

`agents/team.md` não é plugin: ajustes nele continuam sendo sugestão revisada no Git. Regressão de
rota com LLM real (`RoutingEval`) é cara e varia; a segurança das mudanças de persona vem do gate
estático, do `verify` e do rollback.

## 5. Fases

### E0 — Rollback e propostas de agente seguras ✅ (dez/2026)

- **plugin-installer 1.5.0:** `appliedHash` no apply; `tool.plugin.rollback {proposalId}` (guarded;
  só proposta `applied`, plugin ainda igual ao `appliedHash`, `previous/` íntegro contra o
  `installedHash`; restaura pelo `promote()`); `tool.plugin.proposals {status?}` (leitura); uma
  mudança gerada mantém os arquivos que a versão nova não escreve (exceto `.java` e
  `regression.json`); mudança de agente não tira capability nem amplia `seeInternalTools`/`toolTags`.
- **budget 1.1.1:** `tool.plugin.rollback` em `neverStanding`.
- **assistant 1.2.1:** R1c cobre "aplique / reverta a proposta".
- **troubleshooter 1.1.5:** oferece "reverta a proposta <id>" em vez de uma pasta.
- Testes: `InstallerTests` (rollback, recusas, arquivos mantidos, acesso de agente),
  `BudgetTests`, `AgentPluginsTests`, `FamilyTests`.

### E1 — Verificação automática (sem LLM)

- **heartbeat:** vigias genéricos ao lado do gate do steward — `{everySeconds, gate: {capability,
  input, nonEmpty}, target: {capability, input, subject}}`; `$lastRun` no input do gate;
  `budget.authorize` antes de acionar.
- **plugin-installer:** `proposals {due: true}` (aplicadas, observadas por `observeHours`, sem
  veredito) e `tool.plugin.verdict`.
- **evolver (plugin de sistema, Java):** veredito por regra — incidente ou lição do mesmo alvo
  depois do `appliedAt` → regressão → rollback; nada e já observado → verificado; lembra e expira
  propostas pendentes.
- **context:** data da última ocorrência na lição contada.
- **troubleshooter:** classifica as lições (`gap`, `route`, `agent`, `tool`) — só texto; começa a
  coletar os dados que decidem o E2.
- Números (`observeHours`, intervalos, expiração) no `plugin.json` do plugin dono do dado; o
  intervalo de revisão menor que a janela de 7 dias do triage.

### E2 — Revisão automática (decidida pelos dados do E1)

Agente LLM de review: lê incidentes `recurring` (triage com `recurring`/`since`) e lições
recorrentes; uma evolução ativa por alvo; delega uma vez ao creator (`modify: true`) — código para
`tool`, persona ou cartão para `agent`/`route`; `gap` segue para a L3. Uma proposta revertida entra
como evidência e o mesmo diff nunca é repetido.

### E3 — Depois de medir

Telemetria de limites (`max … reached`) por interceptor, só metadados; `autoApply` opcional.

## 6. Bancada

`projects/lab-kiwi` (receita `kiwi`), com as chaves do Kiwi pessoal — mesmo bot do Telegram: nunca
rodar as duas instâncias juntas. Plugins em desenvolvimento entram com
`jbang scripts/Lab.java --app lab-kiwi --plugin …` (mk8-plugins).
