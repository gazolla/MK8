# Kiwi — Plano do Troubleshooter (resolução de problemas)

> Documento de design (rascunho vivo, dez/2026). Objetivo: o Kiwi deixar de **desistir** ou de só
> **avisar** quando algo dá errado e passar a **tentar outra forma**, chamando o dono apenas
> quando a solução depende dele. Segue os princípios do `steward-design.md`: kernel e `agent/`
> fechados (só correções genéricas), KISS, DRY, evolução por fases, governança antes de autonomia.

---

## 0. Por que agora — incidentes reais

| Quando | O que aconteceu | O que o sistema fez | O que deveria acontecer |
|---|---|---|---|
| 01–02/12 | Agentes on-demand sem `OPENROUTER_API_KEY` (regressão do wave-2) | researcher/writer falhavam calados; o steward anotou "a informação não basta para propor uma correção" | Diagnóstico na hora ("a chave X não chega aos agentes on-demand"), relatório de bug com evidência |
| 01–02/12 | Telegram 409 Conflict (outra instância do bot) — 4 vezes | o steward anotou no diário 4 vezes | Solução conhecida aplicada da 2ª vez em diante, sem LLM: instrução exata ao dono |
| 01/12 | Servidor MCP `notes`: comando não encontrado | anotado no diário | "instale X ou remova `notes` do `mcp.json`" |
| 01/12 | `budget` caiu; o steward disse que "os logs são privados" | anotado, dono mandado ler o log | Ler o fim do log (só leitura, com segredos ocultos) e classificar |
| 01–02/12 | Incidentes **descartados**: "budget denied" e "a cycle is running" no heartbeat | perdidos | Fila: nenhum incidente se perde |
| 02/12 | `researcher` saiu com código 1 | "não há informação suficiente" | Ler o log, achar a causa |
| 03/12 09:00 | Rotina de notícias: envio recusado (formato do destino) | falha silenciosa (corrigido em `13d50c1`: agora avisa) | Corrigir a rotina (salvar de novo com o destino certo) e avisar o que fez |
| 03/12 09:30 | "Me avise daqui a 2 minutos" | o assistant respondeu "não consigo" sozinho, sem tool nem delegação | Procurar outro caminho com o catálogo; faltando capacidade, propor criá-la |
| 03/12 | `Stop.java` não achou os processos órfãos (Windows) | parada manual (corrigido em `6de58cd`) | Fora do runtime (ferramenta de dev) — ver §3.G |

**Diagnóstico:** o Kiwi tem agentes que **executam** (planner, researcher, writer, creator,
coder) e um que **persegue objetivos** (steward), mas ninguém cujo trabalho seja **o problema**.
O caminho atual (`system.error` → heartbeat → `agent.steward action=incident`) existe, mas o
steward foi feito para objetivos: não lê logs, não tem soluções conhecidas, divide a vez com os
ciclos (e descarta incidentes) e na prática só anota no diário.

---

## 1. Princípios

1. **Um dono para os problemas.** O troubleshooter **decide** o que fazer com um problema; não
   reimplementa ninguém: compõe caminhos pelo **planner**, constrói/corrige pelo **creator**,
   reinicia/cancela pelas capacidades do kernel e do workflow.
2. **DRY.** O papel de incidentes **sai** do steward (não fica duplicado). O steward volta a cuidar
   só de objetivos.
3. **Regras antes de LLM.** A primeira linha é determinística (Java, sem LLM): classifica, aplica
   soluções conhecidas, deduplica. A LLM só entra quando a regra não resolve.
4. **Nada se perde, nada entra em loop.** Fila em vez de descarte; impressão digital por incidente;
   no máximo N tentativas; os próprios erros nunca voltam para ele.
5. **Autoridade em degraus** (§5). Reversível sozinho; irreversível, código e configuração só com
   aprovação; segredos e segurança nunca.
6. **O dono acompanha.** Todo problema vira um **incidente numerado** (#N) com estados, e o dono
   sabe quando ele abre, quando muda de etapa e como termina (§4) — sem enxurrada. Em pedidos,
   a conversa continua com o assistant.
7. **Sempre uma das três saídas** (§2.2). "Não consigo" só aparece com o motivo e a melhor
   alternativa.

---

## 2. Componentes

### 2.1 Duas linhas

```
                ┌──────────────────────────── problemas de fundo ────────────────────────────┐
 system.error ──┤                                                                            │
 workflow.dag.error (rotina / sem agente) ──┐                                                │
 plugin down / não subiu ───────────────────┼─▶ triage (system, Java, persistente, SEM LLM) ─┤
 [SECURITY] Blocked, budget, aprovação ─────┘     • classifica (runbook)                     │
                                                  • solução conhecida → aplica, anota        │
                                                  • senão → fila → agent.troubleshoot ───────┤
                                                                                             ▼
 assistant (pedido que não sabe atender,      ─────────────────────────▶ troubleshooter (agent, on-demand, LLM)
            delegação que falhou)                                          • lê logs, catálogo, status
                                                                           • planner / creator / restart / retry
                                                                           • devolve: resolvido | proposta | precisa de você
```

- **`system/triage/`** — plugin de sistema, persistente, sem LLM. Assina os eventos de problema,
  aplica o **runbook** (§6), mantém a **fila** e o **histórico de incidentes**, e invoca
  `agent.troubleshoot` uma vez por incidente novo. Substitui o repasse de incidentes que hoje está
  no heartbeat (o heartbeat volta a cuidar só dos ciclos).
- **`agents/troubleshooter/`** — agente on-demand (só persona + `plugin.json`; nenhum Java novo
  no runtime). Modelo barato com fallback, poucas rodadas.

### 2.2 Contrato

`agent.troubleshoot`, entrada:

| Campo | Significado |
|---|---|
| `kind` | `request` (pedido que não deu), `failure` (delegação, tool, workflow, rotina), `incident` (problema de sistema), `health` (pergunta do dono) |
| `goal` | o que se queria (o pedido do dono, a tarefa do workflow, a rotina) |
| `tried` | o que foi tentado (capacidade, entrada) |
| `error` | o erro, como veio |
| `source` | quem falhou (plugin, capacidade, workflowId, rotina) |
| `sessionId` | a conversa, quando houver |
| `incident` | o número `#N` do incidente (a triagem cria; o troubleshooter usa nas mensagens de progresso) |

Saída — sempre uma das três:

| `outcome` | Quando | Conteúdo |
|---|---|---|
| `resolved` | consertou ou achou outro caminho e executou | o que fez, o resultado |
| `proposal` | precisa construir/corrigir algo ou é irreversível | a proposta e o `approvalId` (🔔) |
| `needs_owner` | só o dono resolve, ou é impossível | **o que exatamente** fazer (variável, comando, passo) ou por que é impossível + a melhor alternativa |

O assistant repassa a saída em uma ou duas frases; a triagem a transforma em nota 📌.

### 2.3 Ferramentas do troubleshooter (`toolTags`)

| Ferramenta | Para quê | Existe? |
|---|---|---|
| `system.capability.list` | ver o catálogo inteiro (outro caminho) | sim (kernel) |
| `agent.plan` (planner) | compor um caminho com capacidades existentes | sim |
| `agent.create` (creator) / `tool.plugin.propose` / `tool.plugin.apply` | criar ou corrigir capacidade (com aprovação) | sim |
| `system.workflow.status`, `.cancel`, `.routine.list/.save/.run/.delete` | workflows e rotinas | sim |
| `system.plugin.restart` | reiniciar um plugin | sim (kernel) |
| `budget.status`, `budget.approval.request`, `owner.inform` | orçamento, aprovação, nota ao dono | sim |
| `context.search`, `context.save` | histórico de incidentes (journal `kind=incidente`) | sim |
| **`system.logs.tail`** `{source, lines≤200}` | fim do log de um plugin, **só leitura, segredos e ids mascarados** | **novo** (no `triage`) |
| **`system.triage.history`** | incidentes recentes, tentativas, o que funcionou | **novo** (no `triage`) |
| **`system.health`** | plugins de pé/caídos, rotinas, workflows presos, orçamento | **novo** (no `triage`) |

---

## 3. Catálogo de problemas

Cada linha: como é detectado → o que a triagem faz sozinha (sem LLM) → o que o troubleshooter faz
→ saída típica. "Fase" = quando entra (§8).

### A. Pedidos do dono

| # | Problema | Detecção | Triagem (regra) | Troubleshooter | Saída | Fase |
|---|---|---|---|---|---|---|
| A1 | Pedido sem capacidade que o atenda (ex.: lembrete daqui a 2 min) | assistant: nenhuma rota serve; ia responder "não consigo" | — | `capability.list` → `agent.plan` monta caminho com o que existe; se falta peça, proposta ao creator | `resolved` / `proposal` / `needs_owner` com alternativa | 1 |
| A2 | Delegação falhou (agente com erro, timeout, saiu) | `Error:` no resultado da delegação | — | lê o log do agente; tenta 1× com entrada mais simples ou outro especialista; se for config → A/D | idem | 1 |
| A3 | Tool devolveu erro de entrada (4xx, parâmetro inválido) | resultado de erro | — | corrige a entrada (formato, unidade, id) e tenta 1×; repetido → D4 (C5) | `resolved` / `proposal` | 1 |
| A4 | Resultado vazio ou que não atende (ex.: busca de imagens sem nada) | o especialista diz que não achou | — | outra fonte/tool do catálogo (outro provedor, navegador) | `resolved` / `needs_owner` | 1 |
| A5 | Pedido realmente impossível (fora das regras do Soul, sem acesso) | troubleshooter conclui | — | explica o motivo e a melhor alternativa | `needs_owner` | 1 |
| A6 | Lacuna recorrente: o mesmo tipo de pedido falha várias vezes | histórico de incidentes | conta por assinatura | propõe a capacidade (D3) uma vez, não insiste se negada | `proposal` | 4 |

**Lembretes únicos** (o pedido de 03/12) entram como a primeira capacidade nova da Fase 1:
rotina com `onceAt` (data e hora) que se apaga depois de rodar — assim A1 tem com o que montar.

### B. Workflows e rotinas

| # | Problema | Detecção | Triagem | Troubleshooter | Saída | Fase |
|---|---|---|---|---|---|---|
| B1 | Workflow do dono (submetido pelo assistant) falhou | `workflow.dag.error` | anexa erros por tarefa | tenta de novo só a tarefa falha (com `retryTask`, se não idempotente só com aprovação) ou corrige binding/entrada | `resolved` / `proposal` | 2 |
| B2 | Rotina falhou | `log.error` "routine X failed" / `workflow.dag.error` com `routine` | se a mesma causa já tem solução no runbook → aplica | entende a causa e **salva a rotina de novo corrigida** (reversível) — ex. o destino de 03/12 | `resolved` + 📌 | 2 |
| B3 | Rotina suspensa (3 falhas) | `log.error` "suspended" | — | corrige e retoma, ou propõe apagar | `resolved` / `proposal` | 2 |
| B4 | Workflow preso (RUNNING/WAITING além do normal) | varredura periódica da triagem | — | descobre a tarefa presa; cancela e refaz, ou avisa | `resolved` / `needs_owner` | 4 |
| B5 | Workflow do steward falhou | já volta ao steward (`originAgent`) | ignora (dono do DAG trata) | só se o steward pedir (`kind=failure`) | — | — |

### C. Plugins e processos

| # | Problema | Detecção | Triagem | Troubleshooter | Saída | Fase |
|---|---|---|---|---|---|---|
| C1 | Plugin caiu e o kernel reiniciou sozinho | `system.plugin.restart` ok | só registra | — | — | 3 |
| C2 | Plugin **caído de vez** (3 reinícios em 60 s) | `system.error` "is down" | lê o fim do log e classifica (§6): chave faltando, porta em uso, dependência, erro de compilação | causa nova → diagnóstico; transitória → `system.plugin.restart` mais tarde | `resolved` / `needs_owner` | 3 |
| C3 | On-demand não subiu a tempo | `system.error` "did not start within" | idem C2 | idem | idem | 3 |
| C4 | Plugin recém-instalado/alterado quebra | C2 logo após `tool.plugin.install/apply` | liga ao install | propõe **voltar à versão anterior** (`data/proposals/<id>/previous/`) | `proposal` | 3 |
| C5 | Tool falha repetidamente pela mesma causa no código | histórico (≥ N vezes) | conta | proposta de melhoria (D4: gerar → diff → aplicar, com regressão) | `proposal` | 3 |
| C6 | Arquivo/banco em uso ("O arquivo já está sendo usado por outro processo", SQLite locked) | padrão no log | espera e tenta 1× | se persistir: outra instância rodando? | `resolved` / `needs_owner` | 3 |

### D. Externos e configuração

| # | Problema | Detecção | Triagem | Troubleshooter | Saída | Fase |
|---|---|---|---|---|---|---|
| D1 | Chave de LLM ausente/recusada (401) | erro do agente: "environment variable X is not set" / 401 | regra: extrai a variável | se a chave existe no `.env` mas não chega ao agente → **bug report** (foi o caso da regressão) | `needs_owner` (variável exata) | 3 |
| D2 | LLM com limite (429) ou fora (5xx) | erro do provedor | a cadeia de fallback já existe; regra: espera e tenta 1× | só se persistir | `resolved` / `needs_owner` | 3 |
| D3 | Telegram 409 (outra instância) / token recusado | `system.error` do canal | **solução conhecida**: instrução exata, 1× por dia | — | `needs_owner` | 3 |
| D4 | Segredo faltando (vault) | "secret X not set" | regra | pede pelo assistant com 🔐 (`secret.request`) — nunca vê o valor | `needs_owner` | 3 |
| D5 | Dependência externa faltando (comando do MCP, navegador) | "command not found" | regra | diz o que instalar ou o que remover da config | `needs_owner` | 3 |
| D6 | Rede fora / site bloqueado pela proteção SSRF | erro de conexão / recusa da tool | regra: rede → espera; SSRF → explica | outra fonte pública | `resolved` / `needs_owner` | 3 |

### E. Governança

| # | Problema | Detecção | Triagem | Troubleshooter | Saída | Fase |
|---|---|---|---|---|---|---|
| E1 | Orçamento do dia esgotado | `budget.authorize` negado | regra: explica o limite e quando renova | — | `needs_owner` | 4 |
| E2 | Aprovação expirou (48 h) sem resposta | varredura | lembra 1× | — | 📌 | 4 |
| E3 | Bloqueio de segurança (`[SECURITY] Blocked`) | log do kernel | **nunca contorna**; agrupa | ataque? ou configuração (ex.: identidade do chamador, como no fix `f73374b`) → bug report | `needs_owner` | 4 |
| E4 | Incidentes do próprio troubleshooter/triagem | fonte = ele mesmo | não reenvia; só 📌 | — | — | 2 |

### F. Saúde do sistema

| # | Problema | Detecção | Triagem | Troubleshooter | Saída | Fase |
|---|---|---|---|---|---|---|
| F1 | Tempestade de erros (muitos iguais) | contagem por assinatura | agrupa num incidente só | — | 1 📌 | 2 |
| F2 | "Como está o sistema?" | pergunta do dono | `system.health` | resume incidentes do dia, pendências, o que foi resolvido | resposta | 4 |
| F3 | **Checagem na partida** | `plugin.ready` de todos / boot | determinística: cada agente tem a chave do seu provedor? cada `envFrom` existe? MCP sobe? | — | 📌 só se faltar algo | 4 |
| F4 | Depois de atualizar o Kiwi (versão nova) | versão mudou | roda F3 + chama 1 tool barata por plugin | — | 📌 | 4 |

A **F3 teria pegado a regressão da chave** logo na partida, sem esperar o primeiro pedido falhar.

### G. Fora do runtime (só relatório)

Ferramentas de desenvolvimento (`jbang mk8 stop`, `Boot`), bugs do kernel ou do `agent/`: o
troubleshooter **não conserta** — escreve um **relatório de bug** em
`workspace/incidentes/<data>-<fonte>.md` (sintoma, trecho do log mascarado, hipótese, como
reproduzir) e avisa. Quem corrige é o desenvolvedor.

---

## 4. Comunicação com o dono

Todo problema que a triagem aceita vira um **incidente** com número (`#N`) e um estado:

```
aberto ──▶ tentando ──▶ resolvido ✅
              │    └──▶ aguardando você 🔔 (aprovação) ──▶ tentando / encerrado
              └──────▶ precisa de você ⚠️ (só o dono resolve, ou impossível)
```

**Mensagens** (todas citam o `#N`, para o dono ligar uma à outra):

| Momento | Quem envia | Exemplo |
|---|---|---|
| **Abertura** — imediata, sem LLM | triagem | 🔧 #12 A rotina *noticias-9h* falhou: destino não reconhecido. Estou cuidando. |
| **Progresso** — só quando muda de etapa | troubleshooter (`owner.inform`) | 🔧 #12 Tentei reenviar e não deu; tentando outro caminho: salvar a rotina com o id do chat. |
| **Aguardando você** | troubleshooter (aprovação 🔔) | 🔔 #12 Para corrigir preciso alterar a tool X. Veja o diff e diga "aprovo". |
| **Fechamento** — sempre | triagem | ✅ #12 Resolvido: rotina corrigida, notícias enviadas às 09:03. · ⚠️ #12 Precisa de você: defina `OPENROUTER_API_KEY` no `.env` e reinicie o Kiwi. |

Regras:
- Solução conhecida aplicada na hora (runbook): **uma** mensagem só, já com o fechamento.
- Problema que o kernel resolveu sozinho (C1, plugin reiniciado): nenhuma mensagem na hora; entra
  no resumo (F2).
- No máximo **4 mensagens por incidente**; repetições do mesmo problema não abrem outro incidente,
  somam no existente ("#12 repetiu 7× em 10 min").
- Com a triagem de pé, ela substitui o aviso cru `⚠️ fonte: mensagem` que os canais mostram hoje
  para cada `system.error` (não duplica). Se a triagem estiver fora, os canais continuam mostrando
  o aviso cru — o dono nunca fica sem saber.

**Em pedidos (A):** o assistant não deixa o dono esperando em silêncio. Ele responde na hora
("Não deu do jeito direto; estou procurando outro caminho — #13") e o troubleshooter roda **em
segundo plano** — um workflow de uma tarefa (`agent.troubleshoot`), o mesmo mecanismo do "ainda
trabalhando" de hoje. O resultado chega na mesma conversa; etapas intermediárias, como em §4.

**Consulta a qualquer momento:**
- "Quais problemas estão abertos?" → lista: `#N`, o quê, estado, última etapa.
- "Como está o #12?" → histórico do incidente (etapas, tentativas, o que funcionou).
- "Como está o sistema?" → resumo do dia (F2), incluindo os resolvidos sozinhos.

**Preferência do dono** (gravada no `User.md`, como as demais):

| Nível | O que chega | |
|---|---|---|
| `detalhado` | abertura, todas as etapas, fechamento | |
| `normal` | abertura, aguardando você, fechamento | padrão |
| `mínimo` | só o que precisa de você + resumo diário | |

"Quero saber de tudo dos problemas" / "Só me avise quando precisar de mim" mudam o nível.

---

## 5. Autoridade (degraus T)

| Degrau | Pode | Exemplos |
|---|---|---|
| **T0** | diagnosticar, ler logs mascarados, explicar | tudo da Fase 1 começa aqui |
| **T1** sozinho | ações reversíveis, dentro do orçamento | tentar de novo uma tarefa idempotente; reiniciar plugin; salvar rotina corrigida; cancelar workflow preso; outro caminho só de leitura |
| **T2** com aprovação 🔔 | irreversível; criar/alterar capacidade; voltar versão | reenviar e-mail; `tool.plugin.propose/apply`; rollback para `previous/` |
| **Nunca** | — | editar código, `.env`, `plugin.json` ou configuração diretamente; ler/mostrar segredos; contornar segurança; mexer em `mind/` do Soul |

---

## 6. Runbook (soluções conhecidas)

- `system/triage/runbook.json` (versionado): regras `padrão → classe → ação → mensagem`.
  Ex.: `409 Conflict` → D3 → nota com a instrução; `environment variable (\w+) is not set` → D1;
  `command not found` → D5; `já está sendo usado por outro processo|SQLITE_BUSY` → C6.
- `mind/runbook.json` (aprendido, fora do git): quando o troubleshooter resolve um incidente novo,
  propõe a regra; **vira automática só depois do "aprovo"** do dono.
- Cada incidente tem **assinatura** = fonte + mensagem normalizada (sem números, ids, horários).
  Mesma assinatura → mesmo incidente: contador, última tentativa, o que funcionou.

---

## 7. Anti-loop e custo

- Fila na triagem (não descarta), uma chamada ao troubleshooter por vez.
- Por assinatura: no máximo **2 tentativas por dia**; depois só contagem e 1 📌 diária.
- Erros do troubleshooter/triagem nunca viram incidente para ele (E4).
- Orçamento próprio (`subject: troubleshooter`, limites no `budget.json`); negado → fica na fila
  e o dono sabe.
- Regras do runbook antes de qualquer LLM; F3 é 100% determinística.
- Pedidos (A) usam a missão do assistant — no máximo **1 escalonamento por pedido**.

---

## 8. Fases (evolutivas, cada uma: testes, teste ao vivo isolado com falha provocada, smoke, docs, commit)

### Fase 1 — Pedidos (A1–A5) + lembretes únicos
1. `agents/troubleshooter/` (persona + `plugin.json`, contrato §2.2), T0/T1.
   Pedidos rodam em segundo plano com resposta imediata ao dono (§4); progresso por `owner.inform`.
2. Assistant: rota **R6 Problema** — antes de "não consigo" ou de repassar um erro de delegação →
   `agent.troubleshoot kind=request|failure`. Corrige a lacuna do R4 (falta de capacidade **não
   recorrente** também é oferecida).
3. Rotinas com `onceAt` (lembrete único, se apaga depois de rodar) + instrução no assistant.
4. Testes: AgentPluginsTests (manifesto, ferramentas, contrato); WorkflowTests (`onceAt`).
   Ao vivo: lembrete; pedido sem capacidade; tool com erro de entrada; pedido impossível.

**Implementado (03/12/2026).**
- `agents/troubleshooter/` (persona + `plugin.json`): vê o catálogo inteiro (sem `toolTags`),
  `agent.troubleshoot {kind, goal, tried, error, source, sessionId}` → `OUTCOME: resolved |
  proposal | needs_owner` + texto. No máximo duas tentativas reversíveis; **só faz o que cumpre o
  objetivo** — o que apenas ajuda (ex.: lembrete de pagar) é oferecido, não feito.
- Assistant: rotas **R1b Lembrete** e **R6 Problema** (workflow de uma tarefa em segundo plano,
  resposta imediata "Não deu do jeito direto; estou procurando outro caminho"); nunca "não
  consigo" sozinho; R4 não pergunta mais sobre lacunas (vai para R6).
- Rotinas: `onceAt` (mesma coluna `at`, sem mudança de schema), apagada depois de rodar DONE; tique
  de 15 s. `owner.inform` executado pelo workflow sai assinado e contado como o dono da rotina.
- Orçamento: política `troubleshooter` (workflow 10, tarefas 20, notas 10 por dia; lista de
  capacidades das rotinas dele).
- Diferenças do plano: **sem `#N`** nesta fase (a numeração nasce com a triagem, Fase 2); a
  `proposal` traz a frase que o dono diz para começar (sem DAG de aprovação próprio).
- Teste ao vivo (kernel isolado): lembrete de 2 min entregue e apagado; SMS → `proposal`; cidade
  inválida → `resolved` com a previsão; pagar conta → `needs_owner` (o primeiro teste agendou um
  lembrete não pedido e marcou `resolved` — a persona foi corrigida e o teste repetido).

### Fase 2 — Workflows e rotinas (B1–B3, E4, F1)
1. `system/triage/` com fila, assinaturas, histórico e **incidentes numerados** (abertura e
   fechamento, limite de mensagens, nível do dono — §4); assina `workflow.dag.error` (sem
   agente dono) e os `log.error` de rotina. Consultas "quais problemas estão abertos?" / "como
   está o #N?".
2. Troubleshooter: corrigir e salvar de novo a rotina; tentar de novo a tarefa.
3. Ao vivo: rotina com destino errado (o caso de 03/12) → corrigida sozinha + 📌.

**Implementado (03/12/2026).**
- `system/triage/` (sem LLM, persistente): todo `system.error` e todo `workflow.dag.error` de rotina
  (ou sem agente dono) vira incidente `#N` com assinatura (UUIDs e números normalizados; a mesma
  assinatura aberta ou do último dia soma no mesmo `#N`). Rotina falhou → `🔧 #N … Estou
  cuidando` → `agent.troubleshoot` (um por vez, orçamento `incident`, 2 tentativas/dia por
  incidente) → `✅`/`💡`/`⚠️ #N`. Outros erros: só o aviso `⚠️ #N`, numerado. Estado em
  `data/triage.json` (`MK8_TRIAGE_FILE`), 7 dias; reinício marca o que estava em andamento como
  "precisa de você". Capacidades `system.triage.incidents` e `system.triage.level`.
- Itens da Fase 3 adiantados: com a triagem viva (`triage.alive`), os canais deixam de mostrar o
  `system.error` cru (voltam a mostrar se ela parar); o repasse de incidentes do heartbeat e o
  `action=incident` do steward saíram (DRY).
- Troubleshooter: seção "rotina que falhou" (lista, testa a correção só com leitura, salva de novo
  mantendo o dono, roda); `owner_inform` de progresso só no nível detalhado. O workflow aceita que
  um gerente (`assistant`, `troubleshooter`) regrave a rotina de outro, mantendo o dono.
- Diferença do plano: o nível do dono fica no estado da triagem (não no `User.md`).
- Teste ao vivo (kernel isolado): rotina de clima com cidade "Ctba-PR, Brazil (Paraná)" falhou →
  `#1` → o troubleshooter testou "Curitiba", regravou e rodou a rotina → `✅ #1 Resolvido`;
  "como está o #1?" e "só me avise quando precisar de mim" pelo assistant.

### Fase 3 — Plugins, externos (C1–C6, D1–D6)
1. `system.logs.tail` (mascarado), runbook versionado.
2. Com a triagem de pé, os canais deixam de mostrar o `system.error` cru (§4).
3. Incidentes passam do heartbeat/steward para a triagem (remove `action=incident` do steward e o
   repasse do heartbeat — DRY).
4. Ao vivo: matar um plugin 3×; tirar uma chave do ambiente isolado; 409 simulado; MCP com
   comando inexistente; install que quebra → rollback proposto.

**Implementado (03/12/2026).**
- Runbook versionado `system/triage/runbook.json` (11 regras, lido antes de qualquer LLM, contra a
  mensagem e, quando um plugin parou, o fim do log dele): `owner` (D1 chave, D4 segredo, 401,
  D3 Telegram 409, D5 programa faltando, porta em uso → `⚠️ #N Precisa de você` com o passo, uma
  vez por dia), `wait` (D2 429/5xx, D6 rede, C6 arquivo em uso, C1 plugin on-demand que parou →
  aviso só se repetir 3 vezes no dia), `record` (endereço bloqueado). Sem regra → troubleshooter
  (`kind=incident`), inclusive C2/C3 (plugin caído de vez, não subiu).
- Triagem: `system.logs.tail {source, lines≤200}` (arquivo do plugin em qualquer caixa, senão as
  linhas dele no `system.log`; tokens, chaves, `chave=valor`, e-mails e ids longos mascarados,
  inclusive os valores das variáveis de segredo do ambiente) e `system.triage.restart {plugin}`
  (o `system.plugin.restart` do kernel, no máximo uma vez a cada 10 min por plugin). Ao conectar,
  a triagem recupera do `system.log` os erros dos 10 min anteriores (na partida os plugins sobem
  juntos e o kernel só repete um erro depois de 10 min) sem contar duas vezes. Tentativas do dia
  esgotadas: o dono ouve uma vez, as repetições só contam.
- Troubleshooter: seção "problema do sistema" (log → chave/programa → `needs_owner`; plugin
  recém-instalado → `proposal` de voltar a versão de `data/proposals/<id>/previous/`; passageiro →
  reinicia uma vez e confere; bug → `proposal`).
- Correções genéricas achadas no teste ao vivo: o `system.plugin.restart` do kernel lia o `id` só no
  topo do payload (quem chama pelo caminho padrão manda `{name, input:{id}}`); o MCP só ligava o
  log ao barramento no primeiro evento, então um servidor que falhava na partida nunca virava
  `system.error`.
- Diferenças do plano: C4 (voltar versão) e C5 (falha repetida no código) ficam como `proposal` do
  troubleshooter, sem capacidade nova de rollback; os itens 2 e 3 desta fase já tinham entrado na
  Fase 2.
- Teste ao vivo (kernel isolado): MCP com comando inexistente → recuperado na conexão →
  `#1 Precisa de você: o programa … não está instalado` sem LLM; dashboard derrubado 4× → kernel
  desiste → `#2` → o troubleshooter leu o log, reiniciou e conferiu → `✅ Resolvido`; o assistant
  respondeu "teve algum problema hoje?" com os dois.

### Fase 4 — Governança e saúde (A6, B4, E1–E3, F2–F4)
1. `system.health`, checagem na partida e pós-atualização, workflows presos, aprovações vencendo.
2. Runbook aprendido (com aprovação), relatórios de bug (G).
3. Ao vivo: partida sem uma chave → 📌 imediata; "como está o sistema?".

**Implementado (03/12/2026).**
- `system.health` (na triagem, só leitura): plugins de pé/parados, incidentes do dia (resolvidos,
  abertos, esperando o dono), workflows rodando e presos, aprovações pendentes com o vencimento,
  orçamentos esgotados, bloqueios de segurança do dia (lidos do log do kernel, agrupados) e o nível.
- Varredura (a primeira 2 min depois de conectar, depois a cada 15 min) sobre o mesmo
  `system.health`: plugin parado sem incidente → incidente (runbook/troubleshooter); workflow
  `RUNNING` há 60 min → troubleshooter (B4: status → cancelar e rodar de novo se for rotina);
  aprovação vencendo em 12 h → `🔔` uma vez (E2); orçamento diário esgotado → `📊` só no detalhado
  (E1); o mesmo bloqueio de segurança 3× no dia → `🛡️`, nunca contornado (E3).
- Checagem na partida (F3): o Boot escreve no `system.log` "Kiwi starting" e cada chave de LLM
  faltando como `[ERROR] [boot] environment variable X is not set`; a triagem os lê ao conectar
  (runbook → `⚠️ #N Precisa de você` na hora) e fecha com ✅ o problema de partida que a partida
  seguinte não repetiu. Um problema `owner` que volta depois de resolvido é dito de novo.
- Runbook aprendido: `system.triage.learn {id, action: avisar|ignorar|esquecer}` — pedido pelo
  dono ("aprenda o #N"), que é a aprovação; guarda a assinatura e a resposta do incidente no
  estado da triagem; o fechamento "precisa de você"/"proposta" de um problema do sistema sugere a
  frase. Rotinas não são aprendidas (são consertadas).
- Fechar um resolvido: `system.triage.resolve {id, note}` — quando o dono diz que voltou ("o #7
  está resolvido") ou o troubleshooter confirma, num caso que não é a rodada da própria triagem
  (essa fecha sozinha). Sem aviso ao dono (quem fechou conta); um incidente em andamento fica com
  a triagem. Antes dele, um "precisa de você" que se resolvia sozinho ficava aberto para sempre.
- Relatórios de bug (G): a persona do troubleshooter escreve `incidentes/<data>-<fonte>.md` no
  workspace (arquivo novo) quando o problema é do kernel, do runtime ou das ferramentas.
- Diferenças do plano: F4 (pós-atualização) é a mesma checagem F3, que roda a cada partida — sem
  chamar uma tool por plugin (custo e efeitos); A6 (lacuna recorrente de pedidos) fica para depois:
  os pedidos passam pelo assistant e não chegam à triagem; o runbook aprendido fica em
  `data/triage.json` (não em `mind/runbook.json`).
- Teste ao vivo (kernel isolado): partida com `OPENROUTER_API_KEY` em branco → `#1 Precisa de você:
  falta a variável OPENROUTER_API_KEY…` logo na partida; partida seguinte com a chave → `#1`
  resolvido sozinho; "como está o sistema?" → o assistant resumiu pelo `system_health`.

### Correções após o uso real (03/12: "altere o plugin do telegram para rich text")

O pedido de evolução do plugin Telegram rodou em círculo: assistant → aprovação → troubleshooter
→ creator → troubleshooter, sem nunca produzir a proposta. Causas e correções (kernel intocado):

| Falha | Causa | Correção |
|---|---|---|
| A chamada certa (com `summary`) bloqueada como repetição | `agent/MissionRunner`: a chave de repetição era só os 200 primeiros caracteres dos argumentos | a chave é o argumento inteiro |
| Creator abortou no Step M ("leitura truncada") | toda saída de tool era cortada em 12 000 caracteres; `TelegramPlugin.java` tem 16 000 | `agent.toolResultMax` por agente (padrão 12 000); creator 80 000; creator e coder com `maxTokens` 16 384 |
| Assistant pediu aprovação para o que o dono pediu | o prompt não separava aprovações (agentes em segundo plano) do pedido direto | R4 cobre "altere o plugin X": creator com `modify=true`, sem aprovação antes |
| Assistant disse "a autorização falhou" | contou o próprio erro de entrada como falha da tool | regra "erro de tool, contado como veio" |
| Troubleshooter pediu a mesma frase três vezes | sem caminho para evolução nem para falha do próprio creator | seção nova: evolução → `proposal` que o assistant inicia na hora; creator quebrado → relatório de bug e `needs_owner` |
| `system.triage.restart` falhou com `TELEGRAM` | o log nomeia o plugin em maiúsculas; o id é minúsculo | a triagem normaliza o id e acha o incidente em qualquer caixa |

---

## 9. Mudanças em componentes existentes

| Componente | Mudança | Fase |
|---|---|---|
| assistant (`persona.md`) | rota R6; R4 sem exigir "recorrente" | 1 |
| workflow | `onceAt` nas rotinas | 1 |
| heartbeat | deixa de repassar `system.error` (passa à triagem) | 3 |
| canais (`helpers/Channel.java`) | com a triagem de pé, não mostram o `system.error` cru (a triagem abre o incidente) | 3 |
| assistant (`mind.md`) | nível de aviso de problemas como preferência do `User.md`; consultas "problemas abertos" / "#N" | 2 |
| steward | remove `action=incident` e a seção da persona | 3 |
| budget (`budget.json`) | limites do `troubleshooter` | 1 |
| docs | USER_MANUAL (pt/en) seção nova "Quando algo dá errado"; PROMPTS; PLUGIN_MANUAL (contrato); este documento vira "implementado" por fase | 1–4 |
| kernel / `agent/` | **nada** previsto; se algo faltar, só correção genérica | — |

---

## 10. Como medir

- % de incidentes resolvidos sem o dono (`resolved`) e por classe.
- Chamadas de LLM por incidente (meta: zero para incidentes repetidos).
- Tempo entre o problema e a 📌.
- Pedidos que terminaram em "não consigo" sem passar pelo troubleshooter (meta: zero).

## 11. Em aberto

1. ~~O troubleshooter fala com o dono só por 📌?~~ Resolvido em §4: incidentes numerados com
   abertura, etapas e fechamento; em pedidos, segundo plano com o resultado na conversa.
2. Modelo: o mesmo barato do planner, ou um melhor para diagnóstico?
3. Relatórios de bug (G) no workspace ou em `mind/incidentes/`?
4. Quantas tentativas por dia por assinatura (proposta: 2)?
5. Como o canal sabe que a triagem está de pé para deixar de mostrar o `system.error` cru?
   (proposta: a triagem publica `triage.ready` ao subir e os canais passam a ignorar o cru enquanto
   receberem o batimento dela; sem batimento, voltam ao aviso cru.)
