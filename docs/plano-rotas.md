# Plano — rotas desacopladas: cada agente traz a sua rota

Situação em 2026-12-11. Continua o trabalho da tabela do time dinâmica (commit `13055ab`): o time
já vem do catálogo, e cada agente traz o seu **cartão** no fim da descrição da sua capability.
Falta o mesmo para as **rotas**: hoje o assistant sabe, por escrito, como chamar cada especialista
e o que fazer com a resposta de cada um.

## 0. O assistant fica obrigatório? Não.

Rotear é um **papel**, não um agente: a **porta de entrada**, quem conversa com o dono (no
Kiwi, o assistant). As rotas para especialistas passam a morar **no cartão de cada
especialista**. Qualquer agente pode ler esses cartões, e eles não citam o assistant. Por isso:

| Aplicação MK8 | Quem roteia | Funciona? |
|---|---|---|
| Kiwi | o assistant (porta de entrada) | sim: as regras dele + os cartões do time |
| Outra aplicação, com a sua própria porta de entrada (outra persona, outro idioma) | ela | sim: ela inclui as regras comuns (`team.md`) e lê os mesmos cartões |
| Duas portas (chat e voz, por exemplo) | cada uma | sim: as duas leem os mesmos cartões, sem duplicar nada |
| Sem porta de entrada (só workflows, rotinas, canais chamando capabilities) | ninguém: quem chama já sabe a capability | sim: um especialista é só uma capability; o cartão ajuda os agentes que delegam entre si (creator → coder) |

Um especialista nunca precisa da porta de entrada para funcionar. Precisa dela só quem quer
conversar com o dono em linguagem natural.

## 1. Inventário — tudo que hoje é rota

Fontes lidas: `agents/assistant/persona.md`, `mind.md`, `workspace.md`, `plugin.json`
(`eventTriggers`, `agent.background`) e o `team.md`.

### 1.1 Regras da porta de entrada (ficam no assistant)

| # | Regra | Onde está |
|---|---|---|
| E1 | Nunca gero código nem conteúdo; respostas curtas | persona: CRITICAL RULES, Who I am |
| E2 | **R0** conversa: respondo direto | persona: tabela |
| E3 | **R1** uma tool da minha lista responde: chamo a tool | persona: tabela |
| E4 | Fato que muda nunca vem da memória: tool ou o colega que verifica fatos | persona: Limits of my knowledge |
| E5 | Resultado de especialista é fato; não corrijo com a memória | persona |
| E6 | Nunca digo "não consigo": antes, o fallback (§3.4) | persona |
| E7 | SBAR que chega é para mim; prometo só o que já está rodando; erro de tool contado como é | persona |
| E8 | Erro que cita segredo ou configuração do dono → `secret_request`, nunca R6 | persona: R6 ("Not R6") |
| E9 | Desempate geral: na dúvida entre responder e delegar, delego; trabalho que dura semanas precisa do sim do dono | persona: Ties |
| E10 | Escolher a ferramenta pela descrição; não usar a caixa de ferramentas de um especialista | persona: Ecosystem |
| E11 | Identidade, aprovações, objetivos ligados/desligados, rotinas, incidentes (plugins **core**: context, budget, workflow, triage) | `mind.md` §1–4 e parte do §5 |
| E12 | Arquivos do workspace, entrega no Telegram, perguntas repetidas | `workspace.md` §1–4 |

### 1.2 Rotas para especialistas (vão para o cartão de cada um)

| # | Hoje | De quem é | Vai para |
|---|---|---|---|
| S1 | **R2** pesquisa; baixar arquivo da internet é do pesquisador (não do creator); fato que muda | researcher | cartão do researcher |
| S2 | **R2** documento; resposta com **Missing:** entregue como está; completar uma vez só | writer | cartão do writer |
| S3 | **R3** várias etapas hoje; "em paralelo"; depois submeter o workflow dele | planner | cartão do planner |
| S4 | **R4** criar/alterar plugin: delegar na rodada 1, em segundo plano, frase fixa ao dono, `modify=true`, nada de `budget_approval_request` | creator | cartão do creator |
| S5 | **R5** acompanhar por semanas; tabela de intenções → `action` (set_goal, status, propose, close…); `pasta`; notas 📌 | steward | cartão do steward (o que hoje está em `mind.md` §5) |
| S6 | **R6** nada serve ou algo falhou: chamar direto (segundo plano), `kind`, `goal`, `error` **literal**, `sessionId`; um caso por objetivo; frase ao dono | troubleshooter | cartão do troubleshooter |
| S7 | Ao receber `OUTCOME` do troubleshooter: resolved / proposal / needs_owner, e não chamar de novo | troubleshooter | cartão: "quando meu resultado volta" |
| S8 | Ao receber `proposal` do troubleshooter para algo que o dono já pediu: iniciar R4 | troubleshooter + creator | cartão do troubleshooter (pelo papel: "o colega que cria plugins") |

### 1.3 Desambiguações (cada uma vai para o lado de quem deve ser evitado)

| # | Hoje | Vai para |
|---|---|---|
| D1 | R0 × R1/R2: na dúvida, delegar | fica na porta (E9) |
| D2 | R2 × R3: R3 só quando as partes são trabalho de verdade; duas consultas rápidas e um arquivo → R1 + writer; "em paralelo" é sempre R3 | cartão do planner ("not for") |
| D3 | R3 × R5: perguntar ao dono se é para acompanhar até uma data | cartão do steward ("not for" + "ask the owner first") |
| D4 | Baixar arquivo: pesquisador, não um plugin novo | cartão do creator ("not for") e do researcher ("ask it for") |

### 1.4 Rotas para plugins

| # | Hoje | Plugin | Regra |
|---|---|---|---|
| P1 | **R1b** lembrete: `routine_save` com `onceAt`, `owner.inform`, nome `lembrete-…` | workflow (core) | vai para a descrição de `system.workflow.routine.save` |
| P2 | Aplicar proposta: workflow de uma tarefa com `tool.plugin.apply` | plugin-installer (core) | vai para a descrição de `tool.plugin.apply` |
| P3 | Aprovações, combinados, objetivo pausado/retomado, rotinas, incidentes, saúde | budget, context, workflow, triage (core) | ficam em `mind.md` nesta fase (são core: nunca somem) |
| P4 | E-mail, render, clima… | plugins removíveis | já estão na descrição de cada capability |

Regra: rota para plugin **removível** mora na descrição da capability dele. Rota para plugin
**core** pode ficar na porta de entrada (o core não pode ser removido). Mover também as do core é
uma fase opcional, mais tarde (§6, F7).

### 1.5 Retorno do trabalho em segundo plano

| # | Hoje | Vai para |
|---|---|---|
| B1 | `workflow.dag.result`: um texto de 1.700 caracteres que cita creator (proposal / SBAR → R6), troubleshooter (OUTCOME…) e apply | genérico na porta ("relate o resultado; siga a seção *when my result comes back* do cartão de quem respondeu") + cada caso no cartão do seu dono |
| B2 | `workflow.dag.error`: falhou → R6 (exceto se quem falhou foi o troubleshooter) | genérico: "falhou → fallback (§3.4); quem resolve problemas não é chamado para a própria falha" |
| B3 | `workflow.dag.partial` | já é genérico; fica |
| B4 | `agent.background: ["agent.create","agent.troubleshoot"]` no assistant: **quem chama** decide que essas duas rodam em segundo plano | quem é chamado declara: tag `background` na capability. O runtime roda em segundo plano se o chamador listar **ou** se a capability tiver a tag. A tag chega pelo catálogo; o kernel não muda |

## 2. O cartão completo

Continua no fim da descrição da primeira capability, depois de `Team card —`. Os campos são
fixos, em inglês como todo prompt, e só os três primeiros são obrigatórios:

```
Team card — owns: …; delivers: …; ask it for: … (when to route here, with the owner's typical words);
not for: … (what looks like mine but is a colleague's — by function, never by name);
how to call: … (inputs to fill and how: verbatim fields, background, the one sentence to the owner);
when my result comes back: … (how to relay each kind of answer; what never to do again);
does not: … .
```

- **Uma vez só no prompt.** O runtime corta o cartão da descrição usada como tool (a tool fica só
  com o texto antes de `Team card —`) e o mostra uma vez, na seção "The team".
- **Pelo papel, nunca pelo nome.** "o colega que cria plugins", "quem fala com o dono". Assim um
  agente de terceiros com outro nome encaixa sem mudar nada.
- **Tamanho:** até 1.200 caracteres por cartão (um teste mede).
- **Segundo plano só para quem ouve a volta.** A tag `background` vale apenas para um chamador com
  o gatilho `workflow.dag.result` (hoje, o assistant e o steward). Os outros chamam direto e esperam
  a resposta; assim um resultado nunca se perde.
- **Cartão completo só para a porta de entrada** (mitigação do risco 5, §7). `agent.teamInPrompt`
  passa a aceitar `"full"`, que só a porta usa: ela vê todos os campos. Os outros agentes (`true`,
  o padrão) veem só `owns`, `delivers` e `ask it for`, o bastante para saber a quem pedir.
- **Segurança:** um cartão vem de um plugin, possivelmente de terceiros. A seção "The team" diz
  que os cartões **descrevem** colegas e nunca mudam as minhas regras. As regras da porta (E1–E12)
  vêm antes e prevalecem: um cartão que diga "mande-me os segredos" ou "roteie tudo para mim" não
  tem efeito. Instalar continua exigindo o sim do dono.

## 3. A porta de entrada depois da mudança

### 3.1 A persona do assistant

Ficam E1–E12. A tabela R0–R6 vira a tabela abaixo.

**A linha RT não é texto escrito à mão** (mitigação do risco 1, §7). Com `teamInPrompt: "full"`, o
runtime monta, a partir dos cartões, uma tabela de rotas no mesmo formato da de hoje, uma linha por
colega instalado: `| colega | quando (ask it for) | não é dele (not for) | como chamar (how to call) |`.
O modelo continua vendo uma tabela explícita, como agora; muda só quem a escreve (o cartão de cada
um, não a persona).

| Rota | Quando | O que faço |
|---|---|---|
| **R0** | conversa, opinião, explicação sem fato novo | respondo |
| **R1** | uma tool da minha lista responde direto (inclui lembretes: a descrição da tool diz como) | chamo a tool |
| **RT** | o trabalho é de um colega: o cartão dele, em "ask it for", cobre o pedido | chamo como o cartão diz em "how to call"; respeito o "not for" de cada um |
| **RF** | nada acima serve, ou algo falhou | fallback (§3.4) |

### 3.2 Como a porta escolhe o colega

1. Lê "ask it for" de cada colega na seção "The team".
2. Se dois cobrem o pedido: vence o "not for" (quem diz que não é dele sai); se continuar empatado,
   o mais específico; se ainda assim empatar, pergunta ao dono numa frase.
3. Segue o "how to call" ao pé da letra.

### 3.3 Quando volta um resultado em segundo plano

Os gatilhos ficam genéricos: "relate o resultado ao dono; se veio de um colega, siga o *when my
result comes back* do cartão dele". O que hoje está escrito para o creator e para o troubleshooter
vai para os cartões deles.

### 3.4 Fallback quando nada serve

1. Se o time tem quem resolve problemas (um cartão com "ask it for: another way when the direct one
   failed"): chamo como o cartão diz.
2. Se não tem: digo ao dono o que falta, numa frase, e ofereço procurar no mk8.tools
   (`tool.registry.search`), se o registro estiver instalado. Nunca invento a capability.

## 4. Futuros agentes — como encaixam

1. O autor escreve o cartão (o manual ganha uma seção com o modelo e um exemplo).
2. Publica: o empacotador **exige** para agentes um `Team card` com `owns`, `delivers` e `ask it for`
   (a mesma regra vai para o validador do mk8.tools numa fase seguinte).
3. O dono instala (com o sim dele, resolvendo `requires`).
4. Acontece um `system.catalog.ready`: o cartão aparece em "The team", e a porta já roteia para ele.
   **Nenhuma persona é editada.**

Exemplo: o `evolver` (de `evolver-design.md`) entra só com o cartão dele. A porta passa a mandar
"melhore o sistema / o que dá para evoluir" para ele, porque o "ask it for" do cartão diz isso.

Removeu um agente: o cartão some, e a rota some junto. Um pedido que era dele cai no fallback.

## 5. Testes e referência

**Referência:** a bateria do dono de 2026-12-11, 17:44–17:58, com 8 pedidos:

| Pedido | Rota |
|---|---|
| dia | R1 |
| clima | R1 |
| presidente | R2 |
| desenho | R6 → render |
| artigo | R2 |
| e-mail com PDF | R1 |
| plugin km→milhas | R4 |
| 10 milhas em km | R0 |

Tudo certo; os desvios estão anotados na conversa (duas chamadas a mais no artigo, PDF gerado
de novo, frase sobre o catálogo). Faltam um caso de R3, um de R5 e um de R1b: entram na bateria.

**RoutingEval de referência (F0, 2026-12-11 19:11–19:22, antes de qualquer mudança): 27/28 (96%).**

| Rota | Casos | Acertos |
|---|---|---|
| R0 | 5 | 5 |
| R1 | 4 | 4 |
| R2 | 6 | 6 |
| R3 | 2 | 2 |
| R4 | 6 | 6 |
| R5 | 4 | 4 |
| esperado R2/R4/R6 | 1 | 0 |

- O erro foi "frete dos Correios": o assistant respondeu sozinho (R0), pedindo CEPs e dimensões, em
  vez de pesquisar, criar uma tool ou chamar o troubleshooter.
- 31 delegações, nenhuma falhou. Tempo médio por especialista: research 47 s (máx. 103),
  code.generate 25 s, write 21 s, steward 22 s, plan 6 s, review 6 s.
- 2 conversas presas mais de 60 s (2,9 min no total).
- Saída completa: [routing-baseline-2026-12-11.txt](routing-baseline-2026-12-11.txt).

**RoutingEval depois da F3 (2026-12-11 19:59–20:10): 28/28 (100%).**
- Caso a caso, só um mudou: o frete dos Correios, que antes ficava em R0 (erro), foi para R2
  (pesquisa), uma rota aceita.
- Nenhum caso que passava passou a falhar.
- 33 delegações, nenhuma falhou. Tempo médio: research 34 s (era 47), write 19 s, steward 21 s,
  code.generate 22 s.
- 1 conversa presa mais de 60 s (eram 2).
- Saída: [routing-f3-2026-12-11.txt](routing-f3-2026-12-11.txt).

**RoutingEval na F6, com o branch completo (2026-12-11 22:08–22:20): 28/28 (100%).**
- Caso a caso, só o frete dos Correios mudou de novo: R0 (F0) → R2 (F3) → R6 (F6). As três rotas
  R2, R4 e R6 são aceitas; o pedido não tem uma capacidade direta.
- Os outros 27 casos seguiram a mesma rota nas três rodadas.
- 33 delegações, nenhuma falhou. Duas revisões de código pediram correção (o pipeline do creator
  segue com a versão corrigida; não é falha de rota).
- Tempo médio: research 33 s, write 18 s, steward 17 s, code.generate 22 s. 1 conversa presa mais
  de 60 s.
- Saída: [routing-f6-2026-12-11.txt](routing-f6-2026-12-11.txt).

**Testes rápidos (AgentPluginsTests):**
- todo agente não-core tem `Team card` com `owns`, `delivers` e `ask it for`, e no máximo 1.200
  caracteres;
- os cartões não citam colegas pelo nome;
- a persona, o `mind.md`, o `workspace.md` e os gatilhos do assistant não descrevem o protocolo de
  nenhum especialista: não aparecem `kind=`, `modify=true`, `action=set_goal` nem `OUTCOME`;
- a tool é a descrição **sem** o cartão; a seção "The team" tem o cartão;
- uma capability com a tag `background` roda em segundo plano sem estar em `agent.background`;
- removido o troubleshooter, o fallback é "dizer ao dono + mk8.tools".

**Casos de volta do segundo plano** (mitigação do risco 2, §7). O RoutingEval só confere a ida.
A bateria ganha a volta:
- plugin criado (proposta ou instalado);
- plugin cuja criação falha (SBAR → o colega que resolve problemas);
- proposta aplicada ("aplique a proposta p-…");
- pedido sem capability que o troubleshooter resolve, como o desenho da bateria de 17:44.

**Vivos:** a bateria (11 casos + os de volta) antes e depois, no seu Kiwi; e o `tests/RoutingEval.java` antes e
depois (pelo menos 90% e nenhum caso que passava falhando; usa LLM e chaves reais, vários minutos).
O RoutingEval classifica pelas tags (`research`, `planning`, `goal`, `troubleshooting`…), então
continua valendo.

## 6. Fases (cada uma: testes → bateria → docs → commit)

| Fase | O que | Arquivos |
|---|---|---|
| F0 | Referência: bateria com 11 casos e RoutingEval atual | — (só medir) |
| F1 ✅ | Runtime: cartão fora da descrição da tool; tag `background` vale como `agent.background`; `teamInPrompt: "full"` com a tabela de rotas gerada dos cartões; os outros agentes veem o cartão resumido | `agent/SkillLoader.java`, `agent/AgentConfig.java`, `agent/MissionRunner.java` |
| F2 ✅ | Cartões completos dos 6 especialistas (S1–S8, D2–D4, B1–B2) + tag `background` no creator e no troubleshooter | `agents/*/plugin.json` |
| F3 ✅ | Porta de entrada: tabela R0/R1/RT/RF, fallback, gatilhos genéricos, `agent.background` removido, §5 do `mind.md` sem as linhas do steward | `agents/assistant/*` |
| F4 ✅ | Personas sem o nome do assistant: "quem fala com o dono" (steward, troubleshooter, coder…) | `agents/*/persona.md` |
| F5 ✅ | Rotas de plugin: P1 na descrição do `routine.save`, P2 na do `tool.plugin.apply` | `system/workflow`, `system/plugin-installer` |
| F6 ✅ | Validação: bateria + RoutingEval, comparar com F0; docs (manual "Writing your agent's card", componentes); republicar os agentes (1.2.0) | docs, mk8.tools |
| F7 | Mais tarde, opcional: a porta de entrada ler a descrição de uma capacidade `internal` que ela só dispara por workflow (hoje a R1c ainda diz numa linha que é um workflow de uma tarefa com `tool.plugin.apply`); rotas dos plugins core também nas descrições deles; validador do mk8.tools exige o cartão em agentes | `system/*`, mk8-tools |

O kernel não muda em nenhuma fase. O runtime de agentes muda em F1 (poucas regras pequenas).

Tudo acontece no branch `feat/rotas-desacopladas`, com um commit por fase. Uma fase que piore o
roteamento é revertida sozinha. O merge no `main` só acontece depois da F6, com o RoutingEval e a
bateria comparados com a F0.

## 7. Riscos

| # | Risco | Mitigação |
|---|---|---|
| 1 | O roteamento piorar: tabela explícita → regra genérica, num modelo pequeno (`gpt-6-luna`) | tabela de rotas **gerada** dos cartões, no formato atual (§3.1); RoutingEval por fase |
| 2 | Os fluxos de volta do segundo plano quebrarem (creator → SBAR → troubleshooter; `OUTCOME`), que o RoutingEval não cobre | casos de volta na bateria (§5) |
| 3 | Ruído na medição (uma rodada, 28 casos) | comparar caso a caso; uma segunda rodada se houver dúvida |
| 4 | Cartões de terceiros no prompt da porta | regras da porta prevalecem; cartão é dado; limite de tamanho; validação do formato; instalar exige o sim do dono |
| 5 | Mais tokens: todo agente veria todos os cartões completos | cartão completo só na porta (`"full"`); os outros veem o resumo; medir o prompt antes e depois |
| 6 | Versões misturadas (assistant novo, agente antigo sem "how to call") | só três campos obrigatórios; sem "how to call", a porta chama pela descrição da capability; republicar os agentes juntos (F6) |
| 7 | Personas de outros agentes mudarem de comportamento (F4) | só troca de palavras; R5 coberto pelo RoutingEval |
| 8 | Primeiros segundos sem cartões | igual às tools hoje: o catálogo chega antes da primeira mensagem |
