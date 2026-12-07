# Kiwi — Plano de colaboração entre agentes

> Documento de design (rascunho, dez/2026). Objetivo: os agentes deixarem de agir como
> departamentos isolados que dizem "não é comigo" e passarem a **resolver juntos**, com o dono
> sempre informado. Princípios do projeto mantidos: kernel fechado, `agent/` só com correções
> genéricas, KISS, DRY, evolução por fases, testes, smoke e docs em cada fase.

---

## 0. O caso que motivou (03/12, "use rich text no Telegram")

| Passo | Quem | O que fez | O que uma boa equipe faria |
|---|---|---|---|
| 1 | assistant | chamou o creator e **esperou 7 min** com o chat travado | entregar o trabalho, dizer "estou cuidando", seguir conversando |
| 2 | researcher | achou a API nova `sendRichMessage` | — (fez bem o trabalho dele) |
| 3 | coder | a biblioteca do plugin (pengrad 8.3.0) não tem esse método → "spec insuficiente", 2× | propor o caminho que a biblioteca suporta (`parse_mode` HTML) ou HTTP direto, dizendo a suposição |
| 4 | creator | repetiu o mesmo passo; na falha, resumiu "não produziu artefatos" e **perdeu o motivo** | decidir entre as alternativas (é o dono da tarefa) e, sem saída, devolver o motivo exato |
| 5 | troubleshooter | sem o motivo e proibido de chamar o creator → relatório de bug com palpite errado | diagnosticar e **delegar ao creator** com a spec corrigida |
| 6 | dono | não viu nenhum passo; recebeu só o "não deu" final | ver o andamento: "creator → coder: gerando…", "coder: a biblioteca não tem X; usando HTML" |

---

## 1. Diagnóstico — quatro defeitos, todos de organização (prompts), não de modelo

1. **Silos.** Os prompts mandam parar no primeiro obstáculo ("errors stop the pipeline… do not
   search, retry, or compensate"; "if past Step 1, do not search"; troubleshooter: "never create or
   change a capability"). Cada agente cumpre o checklist dele e devolve o problema.
2. **Escalonamento errado.** Quem trava não pede ajuda a quem sabe resolver: devolve ao chamador
   uma frase para o **dono** repetir. O design do troubleshooter dizia "constrói/corrige pelo
   creator"; a fase 1 trocou isso por "a frase que o dono diz".
3. **Ninguém informado.** O motivo real se perde a cada nível (resumos, logs truncados); o dono
   só vê o fim. Entre os agentes, só o assistant passa um contexto curto (6 linhas no blackboard).
4. **Trabalho longo síncrono.** Criar/alterar plugin é chamada direta: o chat trava até 10 min.

O que **não** é problema: as funções de cada agente estão boas, a verificação técnica existe
(revisão, build, smoke gate, regressão num kernel isolado, diff aprovado pelo dono) e o orçamento
só controla workflows em segundo plano — não proíbe delegação direta.

---

## 2. Práticas de gestão que se aplicam

| Prática | De onde | O que significa aqui |
|---|---|---|
| **Ponto único de contato** | ITIL (service desk) | só o **assistant** conversa com o dono; os outros falam com ele por resultados e notas |
| **Dono do caso** (*case ownership*) | ITIL / atendimento | quem recebe um trabalho é dono dele **até devolver um resultado** — não o repassa como problema |
| **Swarming** | KCS (*Intelligent Swarming*) | em vez de escalar por níveis, o dono do caso **chama direto** o colega que sabe ("o researcher sabe a API", "o coder sabe a biblioteca") |
| **Intenção do comandante** | *Mission command* (militar) | toda delegação leva o **porquê** e o resultado esperado, não só a ordem — quem executa adapta ("rich text" = mensagens formatadas aparecem formatadas) |
| **Subsidiariedade** | gestão / direito | decide quem está mais perto do problema; sobe só o que excede a **autoridade** dele |
| **Matriz de alçadas** | gestão | por escrito: o que cada um decide sozinho, o que pede ao chamador, o que só o dono decide |
| **"Traga a solução, não o problema"** | gestão | quem escala leva diagnóstico, o que tentou e **uma recomendação** |
| **SBAR** | hospitais (passagem de caso) | formato fixo de escalonamento: Situação, Contexto, Avaliação, Recomendação |
| **RACI** | gestão de projetos | por tipo de trabalho: quem faz (R), quem responde (A), quem é consultado (C), quem é informado (I) |
| **Gestão à vista / Andon** | Toyota (Kanban) | o andamento é visível para todos o tempo todo; quem trava "puxa a corda" na hora, não no fim |

---

## 3. O modelo proposto

### 3.1 Duas vias: o trabalho anda na horizontal, a informação sobe

- **Trabalho → direto ao colega (via kernel).** Precisa de algo que é função de outro? Delegue a
  ele, com a intenção. Não volte ao assistant para isso.
- **Decisão fora da minha alçada → a quem me chamou.** Em SBAR, com recomendação. O chamador
  decide ou sobe mais um nível; o topo é o assistant, e só ele fala com o dono.
- **Andamento → visível a todos, automaticamente.** Cada delegação aparece na conversa do dono
  (linha de status) e fica no diário do caso.

Resposta direta à pergunta "mando para quem?": **o trabalho, direto para quem sabe; a decisão,
de volta para quem me chamou**. Nunca para o dono por fora do assistant.

### 3.2 Atribuições — quem faz o quê (todos os agentes)

**Agentes (LLM)**

| Agente | Função única | Faz | Não faz | Chama hoje | Modelo |
|---|---|---|---|---|---|
| **assistant** | balcão único: conversa com o dono | entende o pedido, escolhe a rota, responde fatos simples com uma tool, cuida das identidades (Soul/User), aprovações, entrega de arquivos e lembretes | não pesquisa, não escreve documentos, não gera código | todos os especialistas; workflows | gpt-6-luna |
| **researcher** | buscar fatos e arquivos na web | busca, lê páginas, baixa arquivos, verifica com fonte | não escreve documento nem código; não delega | ninguém | haiku-5.5 |
| **writer** | redigir documentos | compõe Markdown a partir do que recebe e salva no workspace | não pesquisa, não valida fatos; não delega | ninguém | sonnet-5.5 |
| **planner** | planejar tarefas de várias etapas | transforma o pedido num DAG com as capacidades do catálogo | não executa nem espera resultados | ninguém | haiku-5.5 |
| **coder** | escrever e revisar código de plugin | gera plugin.json + Java; revisa código contra as convenções | não instala, não roda, não pesquisa a web | ninguém | gpt-6.2-sol |
| **creator** | entregar um plugin novo ou alterado | orquestra pesquisa → código → revisão → instalação (ou proposta com diff) | não escreve código; não aplica proposta | researcher, coder, instalador | gpt-6.1-terra |
| **troubleshooter** | resolver o que travou | diagnostica (logs), corrige entrada, tenta outra capacidade, reinicia plugin, conserta rotina | hoje: não pode acionar o creator (ver §1) | planner (pouco usado) | haiku-5.5 |
| **steward** | cuidar dos objetivos de longo prazo | contrato do objetivo, diário, próximo passo, ciclos em segundo plano | não conversa com o dono (só 📌) | planner; creator (com aprovação) | gpt-6-luna |

**Equipe de apoio (plugins de sistema, sem LLM)**

| Plugin | Função única |
|---|---|
| **triage** | primeira linha de problemas: incidente numerado, soluções conhecidas sem LLM, aciona o troubleshooter |
| **heartbeat** | relógio dos objetivos: dispara os ciclos do steward |
| **workflow** | executa DAGs e rotinas (sem LLM por execução) |
| **budget** | limites diários, listas permitidas e aprovações do dono |
| **plugin-installer** | instala com segurança: build, smoke gate num kernel isolado, regressão, rollback; propostas com diff |

### 3.2.1 Sobreposições encontradas

| # | Onde | Situação | Proposta |
|---|---|---|---|
| S1 | **coder gera e revisa o próprio código** | não é sobreposição entre agentes, é falta de segregação de funções ("quatro olhos"): o autor aprova o próprio trabalho | manter: a verificação independente de verdade é a do **instalador** (build, smoke, regressão) e o diff do dono. Registrar isso no prompt do creator: a revisão do coder é de convenções, não a garantia |
| S2 | **melhorar um plugin existente** é pedido por 3 agentes (assistant, steward, troubleshooter) | não há sobreposição de **execução**: quem executa é sempre o creator; os outros são **clientes** dele | deixar explícito: "alterar/criar plugin = só o creator executa" |
| S3 | **planejar**: planner, e o steward ("propose") | o steward já delega o DAG ao planner; ele decide **o quê** (o próximo marco), o planner **como** (o DAG) | sem mudança — escrever a divisão nos dois prompts |
| S4 | **rotinas**: assistant (lembretes) e troubleshooter (consertar rotina) salvam rotinas | ambos usam a mesma tool para fins diferentes; o dono de cada rotina fica registrado nela | sem mudança |
| S5 | **problemas**: triage, troubleshooter (e antes o steward) | já resolvido nas fases do troubleshooter: triage classifica, troubleshooter resolve, steward saiu | sem mudança |
| S6 | **lacuna**: o coder não pode perguntar nada a ninguém | sem acesso à web e sem delegação, quando a pesquisa não basta ele só pode recusar | o coder **devolve a pergunta exata** ao creator, dono do caso, que consulta o researcher (o coder continua sem delegar — evita cadeias longas) |

Conclusão: as funções estão bem separadas. A única sobreposição real (S1) é de controle, e o
controle independente já existe no instalador. O que falta não é redistribuir funções, e sim
**como eles trabalham juntos** (§3.1, §3.3–3.5).

### 3.2.2 Trabalhos simples não mudam

| Pedido | Caminho hoje | Depois |
|---|---|---|
| conversa, opinião | assistant responde | igual |
| "que horas são?", cotação, clima | assistant + 1 tool | igual |
| "notícias sobre IA", "foto do carro X" | assistant → researcher | igual + 1 linha de status "🔄 assistant → researcher" (a mensagem "⏳" que já existe é editada; nenhuma mensagem nova) |
| documento | assistant → researcher/writer | igual + linhas de status |
| lembrete | assistant → rotina | igual |

As regras novas (dono do caso, alternativas, SBAR) só entram em ação **quando algo trava**: num
pedido que dá certo de primeira não há chamada a mais, nem LLM a mais. Custo fixo: a seção comum
"Como trabalho em equipe" no prompt de cada agente — mantida curta (≈ 15 linhas).

### 3.2.3 Matriz RACI por tipo de trabalho

| Trabalho | R (faz) | A (responde) | C (consultado) | I (informado) |
|---|---|---|---|---|
| Conversa, entender o pedido | assistant | assistant | — | dono |
| Fato / pesquisa | researcher | quem pediu | — | assistant (status) |
| Documento | writer | assistant | researcher | dono |
| Tarefa com etapas | planner (plano) + workflow | assistant | especialistas | dono |
| Criar / alterar plugin | creator | creator | researcher, coder | assistant, dono |
| Código | coder | creator | researcher (via creator) | creator |
| Algo falhou / sem caminho | troubleshooter | troubleshooter | qualquer especialista, **creator** | assistant, dono |
| Objetivo de longo prazo | steward | steward | planner, especialistas | dono (📌) |
| Incidente do sistema | triage → troubleshooter | triage | logs, plugin | dono (#N) |

### 3.2.4 Atribuições propostas (depois da reestruturação)

As funções não mudam; muda **como cada um age quando trava** e **com quem fala**. Colunas:
*alçada* = o que decide sozinho; *consulta direto* = trabalho horizontal, pelo kernel; *escala
para* = a quem devolve uma decisão que não é sua (em SBAR, §3.4).

| Agente | Função (dono de quê) | Alçada — decide sozinho | Consulta direto | Escala para | Muda em relação a hoje |
|---|---|---|---|---|---|
| **assistant** | balcão único; dono de todo pedido do dono até a resposta | escolher a rota; responder com 1 tool; **agir sobre a recomendação de um SBAR** dentro da alçada (ex.: iniciar a proposta corrigida) | todos os especialistas; workflow | o dono (só o que é alçada dele) | trabalho longo (plugin) em segundo plano; age no SBAR antes de falar com o dono; conta ao dono o que foi feito, as suposições e o que depende dele |
| **researcher** | dono da busca de fatos | fontes, estratégia de busca | ninguém | quem pediu ("não achei X; consultei A, B") | atende **consulta pontual** de colega (pergunta exata → resposta curta, sem relatório) |
| **writer** | dono do documento | estrutura, tom, extensão | ninguém | quem pediu (falta o dado X) | só a seção comum de equipe |
| **planner** | dono do plano (DAG) | decomposição, dependências | ninguém | quem pediu (lacuna: capacidade X não existe) | só a seção comum de equipe |
| **coder** | dono do código | **abordagem técnica**: API ausente na biblioteca → usa o que ela suporta ou HTTP direto, declarando a suposição | ninguém | o creator: **a pergunta exata** quando falta informação | recusa só quando nenhuma implementação honesta existe; nova seção `-- assumptions --` |
| **creator** | dono do caso "plugin novo ou alterado" até a proposta/instalação | interpretar pedido ambíguo pela intenção; trocar de abordagem; **até 3 abordagens** | researcher (dúvida exata), coder, instalador | quem chamou, em SBAR com o **texto exato** do coder/instalador | sai "do not search / do not compensate"; decide entre alternativas; nunca perde o motivo |
| **troubleshooter** | dono do caso "travou" até resolver ou provar que é do dono | diagnosticar (logs, diário do caso); corrigir entrada; outra capacidade; reiniciar 1×; **pedir ao creator uma proposta** com spec corrigida (reversível) | creator (1× por caso), researcher, planner, qualquer especialista | o assistant (pedidos) ou a triage (incidentes), em SBAR | volta ao design original (constrói/corrige pelo creator); modelo **sonnet-5.5** (haiku de reserva); delegações 2 → 4, tools 12 → 20 |
| **steward** | dono dos objetivos de longo prazo | trabalho reversível no ciclo, dentro do orçamento (D4) | planner, especialistas; creator com aprovação | o dono, por 📌 (via assistant) | só a seção comum de equipe e SBAR; a alçada D4 não muda |

**Para todos, automático (runtime):** cada delegação aparece como linha de status na conversa do
dono (decisão 1) e o motivo exato de uma falha nunca é resumido.

### 3.3 Matriz de alçadas

| Alçada | O quê | Quem |
|---|---|---|
| **Decido sozinho** | ler, pesquisar, gerar, revisar, **propor** (`agent.create modify=true` gera só proposta com diff), corrigir uma entrada, tentar outra alternativa razoável, reiniciar um plugin 1× | todos, dentro da sua função |
| **Decido e aviso** | escolher uma interpretação de pedido ambíguo, trocar a abordagem técnica (ex.: HTML em vez de API nova) — **dizendo a suposição** no resultado | creator, coder, troubleshooter |
| **Pergunto a quem me chamou** | mudar o objetivo do pedido, gastar além do meu orçamento, algo que contradiz a intenção | todos |
| **Só o dono** | instalar/aplicar uma proposta, enviar a terceiros, gastar dinheiro, segredos, configuração, Soul | — (o assistant pergunta) |

A proibição atual do troubleshooter ("never create or change a capability") cai para o nível
certo: ele **pode propor** pelo creator; **aplicar** continua sendo do dono.

### 3.4 Escalonamento em SBAR

Todo resultado de falha (e todo pedido de decisão) vem neste formato curto:

```
SITUAÇÃO: o que eu não consegui (1 linha)
CONTEXTO: o que me pediram e a intenção
AVALIAÇÃO: o motivo exato (texto de quem recusou/errou, sem resumir) e o que já tentei
RECOMENDAÇÃO: o que eu faria / quem deveria fazer o quê
```

O chamador **age** sobre a recomendação dentro da alçada dele; só sobe se não puder.

### 3.5 Visibilidade (gestão à vista)

1. **Status ao vivo, automático** (correção genérica em `agent/`, sem LLM): ao delegar dentro de
   uma conversa, o runtime publica `chat.thinking` na sessão do dono — o canal já edita a linha
   de status: `🔄 creator → coder: gerar código`, `🔄 coder → researcher: API do Telegram`.
   Custo zero de tokens; funciona para todos os agentes sem mudar prompts.
2. **Diário do caso** (blackboard, escopo da sessão, já existe o mecanismo): cada agente anexa uma
   linha por decisão relevante ("coder: pengrad 8.3.0 não tem sendRichMessage → HTML"). Quem é
   chamado depois lê o diário antes de agir — ninguém trabalha às cegas.
3. **Resultado final** diz o que foi feito, as suposições e quem fez o quê, em 2–4 linhas.

### 3.6 Trabalho longo não trava a conversa

Criar/alterar plugin (e qualquer delegação que costuma passar de ~1 min) vira **workflow de uma
tarefa em segundo plano**: o assistant responde "estou cuidando", o status ao vivo mostra o
andamento e o resultado chega na mesma conversa. O planner continua para tarefas com várias
etapas — uma tarefa só não precisa de plano.

### 3.7 Freios (para colaborar sem entrar em círculo)

- **Um dono por caso**: quem recebeu o pedido do assistant. Os demais ajudam; não abrem caso novo.
- **Nunca o mesmo pedido à mesma pessoa duas vezes** sem informação nova (já é regra do runtime:
  repetição idêntica é bloqueada).
- **Profundidade**: no máximo 3 níveis de delegação (assistant → creator → coder → researcher).
- **Tentativas**: cada dono de caso tem um número de abordagens diferentes (creator 3,
  troubleshooter 2). Esgotou → SBAR ao chamador.
- **Quem escalou não é chamado de volta** para o mesmo caso (o creator não chama o
  troubleshooter; o troubleshooter pode chamar o creator **uma** vez com spec corrigida).

---

## 4. Mudanças por agente (prompts)

| Agente | Muda |
|---|---|
| **assistant** | R4 e trabalho longo → workflow em segundo plano; ao receber SBAR, age na recomendação dentro da alçada (ex.: iniciar a proposta corrigida) antes de falar com o dono; ao dono: o que foi feito, as suposições, o que depende dele |
| **creator** | deixa de ser checklist: é **dono do caso** de criar/alterar plugin. Recusa do coder → lê o motivo, consulta o researcher **sobre a dúvida exata**, escolhe uma alternativa viável com as dependências do plugin e manda gerar de novo (até 3 abordagens). Remove "do not search / do not compensate". Falha → SBAR com o texto exato do coder |
| **coder** | recusa só quando **nenhuma** implementação honesta existe. API ausente na biblioteca → usa o que a biblioteca suporta ou HTTP direto e declara a suposição (`-- assumptions --`). Dúvida de API → devolve a pergunta exata, para o creator consultar o researcher (S6) |
| **troubleshooter** | volta ao design: diagnostica (lê logs e o diário do caso), **delega ao creator** com spec corrigida (proposta, reversível), ou ao especialista certo; desculpa só para o que é do dono. Mais chamadas de tool, modelo melhor para diagnóstico |
| **researcher** | responde consultas pontuais de colegas ("a pengrad 8.3.0 tem X?") curto e direto, sem relatório |
| **todos** | seção comum "Como trabalho em equipe" (DRY: um texto só, incluído por todos): duas vias, alçadas, SBAR, diário do caso, freios |

---

## 5. Mudanças de código (mínimas, genéricas)

| Onde | O quê | Por quê |
|---|---|---|
| `agent/MissionRunner` | ao delegar numa sessão de conversa, publicar `chat.thinking` "🔄 <eu> → <colega>: <capacidade>" | visibilidade sem custo de LLM |
| `agent/` (prompt comum) | anexar `agents/_shared/equipe.md` ao prompt de todo agente (se existir) | DRY da seção "Como trabalho em equipe" |
| `agents/*/plugin.json` | creator `maxDelegations` 7 → 10; troubleshooter `maxDelegations` 2 → 4, `maxToolCalls` 12 → 20, modelo sonnet-5.5 (haiku de reserva) | dar fôlego para tentar alternativas |
| kernel | **nada** | — |

---

## 6. Fases (cada uma: testes, teste ao vivo, smoke, docs, commit)

1. **Visibilidade**: status ao vivo nas delegações + diário do caso + SBAR nos resultados de falha
   + prazo visível (§9 item 13). Só isso já mostra ao dono o que acontece e dá a todos o motivo real.
2. **Equipe**: seção comum de colaboração com o contrato de passagem (intenção + definição de
   pronto) e a regra de desempate pelo dono do caso (§9 itens 17 e 23); creator dono do caso
   (alternativas, consulta ao researcher); coder com suposições em vez de recusa.
3. **Escalonamento**: troubleshooter delega ao creator; assistant age no SBAR; trabalho longo em
   segundo plano.
4. **Medição e aprendizado**: KPIs por agente, casos de colaboração no RoutingEval, lições
   aprendidas lidas antes de agir (§9 itens 6, 22, 24, 25, 27).

Teste ao vivo de aceitação: o mesmo pedido de 03/12 ("use rich text no plugin do Telegram") deve
terminar numa **proposta com diff** usando o que a biblioteca suporta, com o dono vendo cada passo
e o chat livre.

---

### Fase 1 — implementada (03/12)

- `agent/MissionRunner`: a cada delegação feita para um pedido do dono, `chat.thinking`
  "🔄 <eu> → <capacidade>" na sessão dele e uma linha no **diário do caso** com o começo do
  resultado exato (`BlackboardClient.journalLine`).
- `agent/BlackboardClient`: diário `case.journal` (sessão, 12 linhas, 1 h), escrito com trava
  otimista (`expectedVersion`), até 3 tentativas para tarefas em paralelo; todo especialista
  chamado recebe o diário no topo da tarefa (`AgentCore.runActualMission`).
- Correções genéricas achadas no caminho: o runtime não recebia `blackboard.write.ok/conflict`
  (a escrita condicional nunca respondia); o blackboard devolvia texto ainda codificado em JSON
  (aspas e `
` escapados) — agora decodificado na leitura, o que limpa também o contexto da
  conversa e o cache de pesquisa.
- Telegram: a linha de status é **editada** no lugar (antes cada status criava uma mensagem nova).
- Prompts: falha do creator em SBAR com o texto exato do coder/instalador; o troubleshooter lê o
  diário antes de diagnosticar; o assistant passa a resposta do especialista **inteira** ao
  troubleshooter.
- Agentes que delegam (assistant, creator, troubleshooter, steward) declaram `chat.thinking`;
  `AgentPluginsTests` exige isso.
- Teste ao vivo (Kiwi isolado): duas pesquisas na mesma sessão → status "🔄 assistant →
  agent.research" a cada uma, diário com 2 linhas limpas, respostas normais.

### Fase 2 — implementada (03/12)

- `agent/`: chave genérica `agent.include` — arquivos `.md` compartilhados, anexados ao prompt
  depois dos do agente (`SkillLoader`). Nenhum nome de agente no código.
- `agents/team.md` (≈ 30 linhas, incluído pelos 8 agentes): duas vias, um dono por caso,
  **contrato de passagem** (intenção + definição de pronto), **desempate** pelo dono do caso
  segundo a intenção, alçadas, diário do caso, freios, SBAR.
- creator: dono do caso com **até 3 abordagens** diferentes; recusa/revisão negada/build quebrado
  → lê o motivo exato, consulta o researcher com a pergunta exata, escolhe o que a biblioteca do
  plugin suporta (depois HTTP, depois outra biblioteca) e gera de novo. Saíram "do not search /
  do not compensate" e "if past Step 1, do not search". Finais na hora: timeout, "já existe",
  segredo/permissão. `maxDelegations` 7 → 10. Relatório de sucesso traz as **suposições**.
- coder: decide a abordagem técnica pela intenção e declara em `-- assumptions --`; recusa só
  quando não há implementação honesta, devolvendo **a pergunta exata** (S6).
- researcher: modo **consulta** (pergunta exata → Answer/Source/Confidence, sem relatório).
- Testes: `AgentTests` (include anexado depois, ausente não quebra); `AgentPluginsTests` exige
  que todo agente inclua `team.md` e confere arquivos e tools citados também nos incluídos.
- creator, Step M: se o plugin não está na pasta do `type` recebido, procura em tools/agents/system
  e usa o tipo real (o assistant tinha pedido `tool/telegram`; o Telegram é `system`).
- Teste ao vivo (Kiwi isolado, o pedido de 03/12 "rich text no Telegram"): o creator achou o
  plugin em `system/`, consultou o researcher (resposta: `parse_mode=HTML`), o coder **gerou** a
  versão com HTML (antes recusava), a revisão negou com problemas reais (status sem HTML, parser
  frágil) e o creator começou a 2ª tentativa com esses problemas — tudo visível na linha de status
  e no diário. Foi cortado pelo limite de 600 s da delegação síncrona, e o assistant respondeu
  "estou procurando outro caminho" sem fazer nada. **Os dois são itens da fase 3** (trabalho longo
  em segundo plano; assistant age no SBAR / não promete o que não fará).

### Fase 3 — implementada (04/12)

- `agent/`: chave genérica `agent.background` — delegações listadas ali viram **workflow de uma
  tarefa** (`CapabilityRouter.invokeInBackground`): o chamador fica livre na hora, a linha de
  status continua mostrando cada passo (o workflow passa a sessão adiante) e o resultado volta
  pelos gatilhos `workflow.dag.*` do chamador. O assistant usa `["agent.create"]`. Decidido no
  runtime, não no LLM: no primeiro teste o gpt-6-luna ignorou a R4 escrita e delegou direto.
- `agent/`: chave genérica `agent.delegationTimeoutSeconds` (padrão 600); o troubleshooter usa 1800
  para esperar uma proposta do creator.
- assistant: R4 em segundo plano ("Estou cuidando disso…"); gatilho de resultado age no SBAR do
  creator (R6 com o relatório inteiro) e anuncia a proposta (id, o que muda, suposições,
  "aplique a proposta <id>"); "aplique a proposta p-…" do dono → workflow `tool.plugin.apply`
  (antes não havia caminho do dono até aplicar); só promete o que já está rodando.
- troubleshooter: pede ao creator **uma** proposta por caso, com spec corrigida (é reversível);
  sonnet-5.5 (haiku e gpt-6-luna de reserva); delegações 2 → 4, tools 12 → 20.
- Achados dos testes ao vivo, corrigidos: o coder lia o `TelegramPlugin.java` **cortado** (limite
  de 12 mil caracteres por resultado de tool) e por isso perguntava o resto — `toolResultMax`
  80000; o creator mandava ao researcher uma dúvida sobre arquivo local — agora lê ele mesmo; o
  coder não conseguia **escrever** o arquivo inteiro em 120 s por chamada ao LLM (repetia e
  travava) — chave genérica `llm.timeoutSeconds`, coder 360; o kernel desligava coder/creator por
  ociosidade (600 s) no meio do trabalho — `idleTimeoutSeconds` 1800; a oferta de configurar o
  perfil aparecia dentro de relatórios de falha — só em respostas diretas.
- Teste ao vivo (Kiwi isolado, "rich text no Telegram"): resposta ao dono em **8 s** ("Estou
  cuidando… o resultado chega nesta conversa"), `agent.create` como workflow, status do creator e
  dos colegas chegando na conversa. Numa rodada anterior, com o creator síncrono estourando 600 s,
  o assistant levou o caso ao troubleshooter em segundo plano e o troubleshooter pediu ao creator
  uma proposta com o pedido corrigido — o caminho completo da fase 3.

### Fase 4 — implementada (04/12)

- **Indicadores (§9 itens 6, 27)**: o runtime escreve uma linha `[TEAM]` por delegação (quem → qual
  capacidade, duração, resultado ok · negado · SBAR · erro · estouro, modo conversa · segundo
  plano · tarefa — `MissionRunner.teamLine`). `projects/Kiwi/dev/TeamReport.java` soma por
  capacidade e por agente e mede os coletivos de §7 (conversa presa > 60 s, parcela de falhas);
  sinaliza quem falha em metade de 3+ chamadas — trocar modelo ou prompt é decisão do dono.
- **Lições aprendidas (itens 24, 25)**: `mind/Lessons.md` (escopo `lessons` do `context`; antes `equipe/licoes.md` no workspace, que não é perene), uma linha por caso
  que precisou de mais de uma tentativa ("telegram: … → …"); as que casam com a tarefa chegam a todo agente no início da missão (`agent.briefing` →
  `context.load {scope: lessons, about}`); o creator e o troubleshooter escrevem ao fechar. Formato e regra uma vez só, em `agents/team.md`.
- **Avaliação (item 22)**: o RoutingEval classifica um workflow de uma tarefa pela tarefa (o
  `agent.create` em segundo plano continua R4), ganhou a R6 e casos de colaboração com
  `maxSeconds` (a primeira resposta tem de vir em até N s: a conversa fica livre); `--from N`
  roda só a partir do caso N. Cada avaliação e teste ao vivo grava seus logs à parte
  (`MK8_LOGS_DIR`), para não misturar indicadores com os do dono.
- **Achado no caminho**: o **kernel** responde com timeout toda chamada sem resposta em 600 s
  (`mk8.idempotency.inFlightSeconds`, do `IdempotencyInterceptor`) — era o limite escondido que
  cortava o creator mesmo dentro do workflow. Sem mudar o kernel: o `Boot` do Kiwi o inicia com
  2700 s.
- **Achado no caminho — por que toda primeira tentativa falhava**: o ciclo gerar → revisar girava
  sem fim. O coder reescrevia o canal inteiro (parser novo, divisão de mensagens, UTF-16) e
  errava; a revisão negava até por perfeição; e o creator **descartava o `fixedCode`** que a
  revisão já trazia, gerando tudo de novo. Corrigido nos prompts: numa alteração, a **menor
  mudança** que entrega o pedido; a revisão nega só o que **bloqueia** (não compila, quebra o
  contrato, regride), o resto vira `notes`; revisão negada **com** `fixedCode` → o creator o usa e
  segue para a proposta (o instalador e o diff do dono são o juiz — S1).
- **Teste de aceitação (o pedido de 03/12), passou**: Kiwi isolado, "Altere o plugin do Telegram
  para usar rich text…". Resposta ao dono em 7 s, chat livre; creator → researcher → coder (gerar,
  revisar, gerar, revisar com `fixedCode`) → proposta; em 920 s a conversa recebe "A proposta
  **p-telegram-…** adiciona negrito, itálico e links… com fallback para texto simples… para
  aplicá-la, diga 'aplique a proposta …'". Diff de 153 linhas. `TeamReport` da rodada: 6
  delegações, 0 falhas, 0 min de chat preso, revisão 2/2 negada (com correção usada).

### Fase 5 — a reestruturação da equipe toda (04/12)

As fases 2–4 mexeram nos prompts de 4 agentes (assistant, creator, coder, troubleshooter) e no
`team.md`; writer, planner e steward não tinham mudado. A auditoria dos 8 mostrou que cada um
conhecia o **próprio** cargo, mas **ninguém conhecia o dos colegas** (só a descrição de uma linha
de cada tool) — por isso o trabalho voltava ao assistant em vez de ir direto a quem sabe.

- **Itens 7, 8, 9 (competências, cargos, RACI)**: a tabela "quem é dono de quê" entrou em
  `agents/team.md`, lida pelos 8: dono de quê, o que entrega (pronto), o que não faz, o que pedir
  a cada um; o apoio sem LLM numa linha. R/A = "dono", C = "peça a ele", I = linha de status e
  diário do caso.
- **Escalonamento uniforme**: "o que não consigo entregar volta a quem me chamou em SBAR, nunca
  some nem é inventado" para todos; writer, planner e researcher passaram a usá-lo (antes: frase
  solta, "anoto a lacuna"). O writer devolve **Missing:** e o assistant busca o que falta com o
  researcher e pede ao writer que complete, uma vez.
- **Item 13 (prazos)**: os limites existem e valem (abaixo); estourar um deles volta como erro de
  tempo a quem chamou, que segue a regra de SBAR / R6 — nunca silêncio.

  | Canal | Prazo |
  |---|---|
  | resposta na conversa | imediata; trabalho longo responde "Estou cuidando" e segue em segundo plano |
  | uma tool | 90 s |
  | um colega (delegação) | 600 s (troubleshooter → creator: 1800 s) |
  | uma chamada ao LLM | 120 s (coder: 360 s) |
  | trabalho em segundo plano (workflow) | 2700 s, depois o kernel responde com timeout |
  | incidente | a triage abre #N na hora |

- **Item 16 (quadro único)**: o painel de workflows do dashboard estava **morto** — esperava o
  evento `workflow.dag`, que o MK8 não publica. Agora o card nasce da primeira tarefa e mostra
  **quem está com o caso e há quanto tempo** ("🔄 creator → agent.code.review · há 3 min"), ligando a
  linha de status da conversa ao workflow dela (o `workflow.dag.task.start` passou a levar a sessão).
- **Item 22 (avaliação individual)**: o RoutingEval imprime, no fim de cada rodada, o relatório da
  equipe (`TeamReport`) daquela rodada — por agente: chamadas, recusas, falhas, tempo.

**O que a avaliação ao vivo achou (e foi consertado):**

- **Um agente perdia a mensagem calado.** O runtime roda cada evento numa thread do executor; um
  `Error` (não `Exception`) que escapasse sumia dentro do `Future` — sem log, sem resposta, e o
  dono esperando para sempre. Na rodada, o assistant engoliu três conversas assim. Agora
  `Agent.handle` registra tudo o que escapa, e a chamada ao LLM trata `Error` como falha: quem
  espera recebe a mensagem de erro (e o R6 pode agir), nunca silêncio.
- **As lições nunca eram gravadas** (itens 24/25): o `op:append` do filesystem recusava arquivo
  inexistente, e `equipe/licoes.md` não existe até a primeira lição. Agora o append cria o
  arquivo, como qualquer append.
- **A própria avaliação travava e sujava o repositório**: `receive()` bloqueia sem prazo, então um
  Kiwi calado prendia a rodada; e os plugins criados pelos casos R4 ficavam em `tools/` e
  `agents/`. Agora um alarme encerra o caso no prazo ("timeout" = falha, o dono ficou sem
  resposta), cada erro mostra a resposta que o dono viu, e a rodada remove os plugins que criou.
  Duas "falhas" eram da avaliação, não do assistant: uma consulta a `routine.list` contada como
  R3, e um DAG enviado como texto JSON (que o engine aceita) não reconhecido.

### Fase 6 — o que os logs do uso real mostraram (04/12)

Caso analisado: "as notícias de tecnologia vieram sem formatação" → "pode ser corrigido?" →
proposta → "aplique a proposta". O resultado chegou (o `rss-news-tool` ganhou o campo `text` e a
rotina das 9h passou a usá-lo), sem chat travado, com SBAR literal e R6 uma vez só. Mas:

- **Um arquivo interno chegou ao dono.** O troubleshooter gravou `equipe/licoes.md` na sessão do
  dono; o canal entrega ao dono todo arquivo do workspace anunciado na sessão dele, e o Telegram
  mandou o documento. Agora `equipe/` entra na lista de pastas internas que o canal nunca entrega
  (como `mind/`, `data/`, `logs/`, `scratch/`) — `helpers/Channel.java`.
- **O dono teve de repetir uma frase.** O troubleshooter pediu ao creator o plugin `rss`; o creator
  listou as pastas, viu `rss-news-tool/` e mesmo assim falhou ("not installed"), porque a Step M só
  aceitava o nome exato; o troubleshooter, com "uma vez por caso" gasta, devolveu "diga 'modifique
  o plugin rss-news-tool…'". Agora a Step M do creator aceita a **única** pasta que contém o nome,
  ou o único plugin que fornece a capability citada, e diz a suposição no relatório.
- **O assistant errava o JSON do workflow.** Para acionar o troubleshooter (R6) ele escrevia o DAG
  à mão, com o SBAR inteiro dentro de uma string: 3 de 6 envios recusados por JSON inválido. Agora
  `agent.troubleshoot` está no `background` do assistant, como o `agent.create`: ele chama
  `agent_troubleshoot` direto e o runtime monta o workflow (de quebra a delegação aparece na linha
  de status, no diário do caso e no `TeamReport`, que antes não a contava).
- **Um timeout parecia "feed inexistente".** O smoke gate do creator falhou porque o `hnrss.org`
  não respondeu, e o `rss-news-tool` disse "No RSS/Atom feed found" — creator e coder leram como
  defeito de código. Agora um site inacessível é um erro que diz o que é: "Could not reach … (timed
  out after 10 s): a network problem, not a missing feed. Try again later."

- **O creator procurava as lições no lugar errado.** Às vezes pedia `workspace/equipe/licoes.md`
  (o filesystem já começa no workspace) e, com "arquivo não encontrado", seguia sem as lições —
  visto no uso real e de novo no RoutingEval. O `team.md` agora dá o caminho exato
  (`equipe/licoes.md`, nunca `workspace/equipe/…`).

O que **não** era defeito: o creator gerou o código de novo na segunda tentativa porque a missão
anterior não guarda o código (as sessões internas `cap-…` não são persistidas) — não havia o que
reaproveitar.

### Desacoplamento de prompts (`refactor/decouple-prompts`)

- Removidas dos `.md` e `promptTemplate` (`assistant`, `steward`, `troubleshooter`, `creator`,
  `planner`) as referências diretas a tools opcionais, especialistas e eventos internos (`tool_render`,
  `tool_compute`, `tool_filesystem_op`, `tool.email.send`, `agent.research`, `agent_plan`,
  `agent.create`, `agent_troubleshoot`, `workspace.file.updated`, `approval.decided`), passando a
  guiar pela descrição viva do catálogo (`system.capability.list`).
- Validação na branch: todas as 18 suítes unitárias/integração aprovadas, `Smoke OK` e
  `RoutingEval` com **28/28 (100%)**, 34 delegações com **0 falhas** e **7** trabalhos em
  segundo plano.

## 7. Como medir

- % de pedidos que terminam em resultado (resolvido ou proposta pronta) sem o dono repetir nada.
- Respostas "não consigo" / "diga tal frase" ao dono (meta: só quando é alçada dele).
- Motivo exato presente no resultado final de toda falha (meta: 100%).
- Tempo de chat travado (meta: zero acima de ~1 min).

---

## 8. Decisões

Tomadas pelo dono (03/12):
1. Status ao vivo: **só as delegações** entre agentes.
2. Creator: até **3 abordagens** diferentes antes de devolver em SBAR.

3. Troubleshooter: **sonnet-5.5**, com haiku-5.5 de reserva (diagnostica e escreve a spec
   corrigida para o creator; é chamado poucas vezes por dia).

---

## 9. Conferência com as boas práticas de gestão de equipes (27 passos)

Legenda: ✅ já existe · 🟡 o plano cobre · ➕ lacuna — entra no plano · ⚪ não se aplica a agentes

| # | Prática | Aqui | Como |
|---|---|---|---|
| 1 | Dimensionar a equipe | ✅ | 8 agentes, cada um com função única (§3.2); `maxConcurrentMissions` por agente |
| 2 | Recrutar para lacunas | ✅ | o creator cria agente/tool quando falta uma capacidade (planner/steward apontam a lacuna) |
| 3 | Onboarding (cultura, processos) | 🟡 | seção comum "Como trabalho em equipe" no prompt de todos |
| 4 | Objetivo central | 🟡 | "resolver o pedido do dono", escrito na seção comum |
| 5 | Metas compartilhadas | 🟡 | cada caso tem uma intenção e um dono; todos trabalham para ela (§3.1) |
| 6 | KPIs individuais e coletivos | 🟡➕ | coletivos em §7; **individuais**: por agente, falhas, escalonamentos e motivo ausente, contados dos logs (fase 4) |
| 7 | Mapear competências | ✅ | `description` de cada capacidade no catálogo; os agentes escolhem por ela |
| 8 | Descrição de cargo com limites | 🟡 | §3.2.4 (dono de quê, alçada, não faz) |
| 9 | RACI | 🟡 | §3.2.3 |
| 10 | Recursos antes de cobrar | 🟡 | tools, orçamento, `maxDelegations`/`maxToolCalls` ajustados (§5); limite de leitura do creator já corrigido |
| 11 | Treinamento | 🟡 | os prompts e as referências (`refs/`, guias) são o treinamento; reescritos nas fases 2–3 |
| 12 | Canais por urgência | ✅🟡 | já há: conversa, 📌 nota, #N incidente, 🔔 aprovação; **novo**: linha de status (o mais leve) |
| 13 | SLAs de resposta | ➕ | **prazo por delegação**: hoje um timeout escondido de 10 min. Proposta: tarefa que passa de ~1 min vai para segundo plano; o status mostra quem está com o caso há quanto tempo; estourou o prazo → SBAR a quem chamou, nunca silêncio |
| 14 | Cadência de reuniões | ⚪ | agentes não fazem reunião; o equivalente é o ciclo do heartbeat (objetivos) e a varredura da triage |
| 15 | Pauta e ata | 🟡 | a "ata" é o **diário do caso** (§3.5): quem decidiu o quê |
| 16 | Quadro visual único (Kanban) | 🟡 | diário do caso + status ao vivo; para o dono, `system_health` já lista o que está em andamento |
| 17 | Critérios de passagem entre etapas | ➕ | **contrato de passagem**: toda delegação leva *intenção* + *definição de pronto* (o que conta como entregue); todo retorno diz *entregue* ou SBAR. Hoje o pedido vai sem o "pronto" e o retorno pode ser um resumo vago |
| 18 | Cocriação / resolução conjunta | 🟡 | swarming: o dono do caso chama direto quem sabe (§3.1) |
| 19 | Revisão por pares | ✅ | revisão do coder + gate do instalador (build, smoke, regressão) + diff aprovado pelo dono (S1) |
| 20 | Contingência (backup) | ✅ | cada agente tem modelo de reserva (`fallbacks`); plugin caído → triage reinicia; o troubleshooter cobre quem trava |
| 21 | Níveis de autonomia | 🟡 | matriz de alçadas (§3.3) |
| 22 | One-on-ones (feedback individual) | ✅➕ | `tests/RoutingEval.java` avalia o assistant com casos reais; **novo**: casos de colaboração (o pedido do Telegram como teste de aceitação) |
| 23 | Mediar conflitos na hora | ➕ | **quem desempata**: quando dois colegas discordam (pesquisa diz X, coder diz que a biblioteca não tem X), decide o **dono do caso**, pela intenção; sem saída, SBAR a quem chamou. Hoje ninguém desempata — cada um repete a sua posição |
| 24 | Retrospectiva | ➕ | ao fechar um caso que precisou de escalonamento, uma linha de lição no diário ("pengrad 8.3.0 não tem sendRichMessage → usar parse_mode HTML") (fase 4) |
| 25 | Base de lições aprendidas | ➕ | as lições ficam num arquivo único lido pelo creator e pelo troubleshooter antes de agir — o mesmo erro não se repete (fase 4). A triage já faz isso para incidentes (regras aprendidas) |
| 26 | Recompensas e promoções | ⚪ | não se aplica; o análogo é o item 27 |
| 27 | Realocação / desligamento | ⚪➕ | o análogo é **trocar o modelo ou reescrever o prompt** de um agente que não entrega, decidido pelos KPIs individuais (item 6) — decisão do dono, não automática |

**Necessários agora** (entram nas fases 1–3): 13 (prazos), 17 (contrato de passagem), 23 (quem
desempata) — além do que o plano já tinha. **Úteis depois** (fase 4): 6 individual, 22, 24, 25,
27. **Não se aplicam**: 14, 26 (e 15/16 viram o diário do caso e o status).
