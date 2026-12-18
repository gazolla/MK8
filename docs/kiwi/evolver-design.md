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

### E1 — Verificação automática (sem LLM) ✅ (dez/2026)

Simplificado na implementação: o evolver é Java puro, então roda o próprio relógio (como a varredura
do triage) — o heartbeat não muda; o veredito é do evolver (`data/evolver.json`), não do installer;
e os avisos vão como `owner.notify`, como os do triage — o budget não muda.

- **evolver 1.0.0 (plugin de sistema, persistente):** a cada `checkEverySeconds` lê
  `tool.plugin.proposals`. Proposta aplicada: um incidente do mesmo plugin que **aconteceu** depois
  de `appliedAt + graceMinutes` — novo, ou um antigo de novo (a mudança não o resolveu) — e que
  nenhuma regra de `ignoreRules` respondeu (rede, limite, chave, arquivo em uso: o ambiente, não a
  versão nova; uma queda conta) → regressão → `tool.plugin.rollback` (com `autoRollback`) e aviso;
  nada por `observeHours` e a regressão do plugin passando (`tool.plugin.check`, com `recheck`) →
  `verified`. Proposta pendente: lembrete a cada `remindAfterHours` (até `maxReminders`) e, depois
  de `expireAfterDays`, um último aviso. Aplicadas antes do evolver existir: `before`, sem aviso. No
  máximo `maxNotesPerRound` avisos por rodada. Prazos e textos no `plugin.json`;
  `system.evolver.status`. "Verificada" = nenhum problema novo e regressão passando — nada liga a
  proposta ao problema que a motivou, então o evolver nunca diz que o resolveu.
- **triage 1.1.0:** `system.triage.incidents {source, since}`; cada item traz `source`, `opened`,
  `seen` (quando aconteceu pela última vez) e `rule` (a regra do runbook que o respondeu). A bancada
  mostrou os dois porquês: uma queda e uma falha de rede viram ambas "informado" (o status não separa
  ambiente de regressão; a regra separa), e uma queda repetida no mesmo dia volta no mesmo incidente,
  aberto antes da mudança — `updated` muda a cada passo, então só `seen` diz que aconteceu de novo.
- **plugin-installer 1.5.1:** a lista de propostas traz `plugin`, `logName` e `capabilities` — os
  nomes com que os incidentes daquele plugin aparecem (o kernel nomeia um on-demand que não subiu
  pela capability).
- **context 1.3.0:** a lição contada guarda a data da última ocorrência (`(×N, AAAA-MM-DD)`, linhas
  antigas lidas) e a resposta traz `lastSeen`.
- **troubleshooter 1.1.6:** toda lição que precisou de mais de um caminho é contada, com o tema
  começando pelo tipo — `tool <plugin>`, `agent <agente>`, `route <por onde foi>` (o `gap` já era) —
  os dados que decidem o E2.
- Receitas: `kiwi` 1.1.8 e `kiwi-dev` 1.0.2 com o evolver; `family` 1.0.8 e `kiwi-base` 1.0.4 só
  acompanham as versões compartilhadas.
- Testes: `EvolverTests` (novo), `TriageTests`, `InstallerTests`, `ContextTests`, `AgentPluginsTests`.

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
