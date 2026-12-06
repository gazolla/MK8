# Casos de Uso do Kiwi

Em que situações o Kiwi é útil **hoje**, na configuração que vem no repositório, e como usá-lo
em cada uma. Para instalar e rodar, veja o [Manual de Uso](USER_MANUAL.md); para escrever plugins
à mão, o [Manual de Plugins](PLUGIN_MANUAL.md).

Cada caso diz: **quando usar**, **como pedir**, **o que acontece por dentro** e **limites**.
O que ainda não funciona está marcado com ⚠️, com o contorno possível.

**Sumário**

1. [O que o Kiwi é, em uma página](#1-o-que-o-kiwi-é-em-uma-página)
2. [O que as pessoas fazem com agentes pessoais (X e Reddit)](#2-o-que-as-pessoas-fazem-com-agentes-pessoais-x-e-reddit)
3. [Os modos de uso do Kiwi](#3-os-modos-de-uso-do-kiwi)
4. [Casos de uso: conversa, pesquisa e documentos](#4-casos-de-uso-conversa-pesquisa-e-documentos)
5. [Casos de uso: criar e evoluir plugins com o Kiwi](#5-casos-de-uso-criar-e-evoluir-plugins-com-o-kiwi)
6. [Casos de uso: workflows](#6-casos-de-uso-workflows)
7. [Workflows contínuos: o Kiwi está pronto?](#7-workflows-contínuos-o-kiwi-está-pronto)
8. [Objetivos de longo prazo (steward)](#8-objetivos-de-longo-prazo-steward)
9. [Integrações: MCP, Telegram, e-mail](#9-integrações-mcp-telegram-e-mail)
10. [Quando não usar o Kiwi](#10-quando-não-usar-o-kiwi)
11. [Lacunas e próximos passos sugeridos](#11-lacunas-e-próximos-passos-sugeridos)

---

## 1. O que o Kiwi é, em uma página

| Peça | O que faz | Onde |
|---|---|---|
| **assistant** | Conversa com você (console ou Telegram), decide quem envolver, é a única voz | `agents/assistant` |
| **researcher** | Pesquisa com busca (Brave), Wikipedia, RSS e navegador; devolve achados com fontes | `agents/researcher` |
| **writer** | Escreve relatórios/artigos em Markdown no `workspace/`, a partir de templates | `agents/writer` |
| **planner** | Transforma um pedido de várias etapas num **DAG** (tarefas, dependências, paralelismo) | `agents/planner` |
| **creator** + **coder** | Geram, revisam, testam e instalam **plugins novos**; propõem mudanças em plugins existentes | `agents/creator`, `agents/coder` |
| **steward** | Guarda um **objetivo de longo prazo**, um diário com busca, e age sozinho em pequenos passos reversíveis | `agents/steward` |
| **workflow** | Executa DAGs de forma **durável** (SQLite): sobrevive a reinício, não repete efeitos colaterais | `system/workflow` |
| **heartbeat** | Acorda o steward a cada intervalo (padrão 1 h) enquanto há objetivo ativo | `system/heartbeat` |
| **budget** | Limites diários e **aprovações do dono** para tudo que é irreversível | `system/budget` |
| **plugin-installer** | Instalação transacional: staging → build → **smoke test em kernel isolado** → troca com rollback | `system/plugin-installer` |
| **vault** | Segredos criptografados; a LLM nunca os vê | `system/vault` |
| **mcp** | Qualquer servidor MCP externo vira capacidade (`mcp.<servidor>.<tool>`) | `system/mcp` |
| **tools** | busca, wikipedia, rss, navegador, clima, data/hora, cripto, arquivos, e-mail, renderização (PNG/PDF) | `tools/` |
| **dashboard** | Painel local (`127.0.0.1:8080`): missões ao vivo, traces, logs, blackboard | `system/dashboard` |

O que diferencia o Kiwi de um agente "monolítico": cada peça é um **processo separado** que fala
pelo barramento do kernel. Uma tool que quebra não derruba o resto; um plugin novo entra sem
reiniciar (exceto plugins de sistema persistentes, ver §5.3); e as travas de segurança (orçamento,
aprovações, sandbox de arquivos) ficam **fora** da LLM, nos componentes que executam.

---

## 2. O que as pessoas fazem com agentes pessoais (X e Reddit)

Levantamento de dezembro de 2026 sobre agentes pessoais de código aberto (OpenClaw, Hermes Agent)
— os mais discutidos no X e no Reddit. Os relatos vieram, na maior parte, de compilações de posts
(blogs e um artigo no X que reúne 30 dias de Reddit/X/YouTube), não de uma contagem própria;
trate como **retrato qualitativo**.

| Uso relatado | Frequência | Depende de | O Kiwi hoje |
|---|---|---|---|
| **Briefing diário** (notícias, inbox) entregue no Telegram/Discord | o mais citado; "o cron mais comum depois do heartbeat" | agendamento + canal | ⚠️ parcial — ver §7 |
| **Monitores** (preço, notícia, concorrente) que avisam só quando algo muda | comum | agendamento + memória do que já foi visto | ⚠️ parcial — ver §7 |
| **Relatórios semanais** (conteúdo, SEO, métricas) | comum | agendamento + escrita | ⚠️ parcial |
| **Pesquisa e relatório sob demanda** | comum | busca + escrita | ✅ researcher + writer |
| **Escrever as próprias skills/tools** (controle do carro, sync de saúde, integrações) | comum entre devs | geração de código | ✅ creator, com smoke test |
| **Orquestrar outros agentes de código** (Claude Code por SSH, frota de agentes) | crescente | processos, agendamento | ➖ não é o foco; dá para fazer via tool/MCP |
| **Assistente da família** no WhatsApp | relatos isolados | canal multiusuário | ⚠️ só Telegram e console; um dono |
| **Logins/compras com cofre de senhas** | raro; "o item mais arriscado" | navegador + credenciais | ❌ não suportado (e não recomendado) |
| **Operações de negócio** (leads, CRM, conciliação) | grande em empresas pequenas | APIs externas | ✅ via MCP ou tool criada |

O que os mesmos relatos apontam como **problema**:

- **Falhas silenciosas** em jobs noturnos (rate limit 429, tempestade de retentativas, uma etapa
  que derruba as seguintes) e **custo que dispara** quando o agente entra em laço.
- **Contexto que estoura** em tarefas longas (o agente "esquece" o objetivo na etapa 18 de 25).
- **Segurança**: skills de terceiros com exfiltração de dados, painéis expostos sem senha
  vazando chaves, bots abertos para qualquer um.
- Sistemas com **muitos agentes** propagam erros entre si; o que funciona em produção é escopo
  estreito, falhas tratadas explicitamente e um humano para escalar.

Onde o Kiwi já responde bem a essas queixas: **orçamento fora da LLM**, **aprovação por DAG
exato**, **workflow durável que não repete efeitos colaterais**, **smoke test + suíte de
regressão antes de instalar código**, **Telegram negado por padrão**, **painel só em loopback**,
**vault** e guarda contra SSRF nas tools que abrem URLs. Onde fica atrás: **agendamento** e
**entrega recorrente** (§7).

---

## 3. Os modos de uso do Kiwi

| # | Modo | Para quem | Como começa | Maturidade |
|---|---|---|---|---|
| A | **Assistente de conversa** | qualquer um | `jbang projects/Kiwi/Start.java` ou Telegram | ✅ pronto |
| B | **Pesquisador + redator** | quem produz relatórios, estudos, artigos | "Pesquise X e escreva um relatório" | ✅ pronto |
| C | **Fábrica de plugins** | devs; quem precisa de uma integração nova | "Crie uma tool que …" | ✅ tools · ⚠️ agentes e sistema (§5) |
| D | **Executor de workflows sob demanda** | tarefas de várias etapas, com paralelismo | "Faça A e B em paralelo e depois C" | ✅ pronto |
| E | **Workflows recorrentes** | briefings, monitores, relatórios periódicos | agendador externo + `dev/Dev.java` | ⚠️ funciona com contorno (§7) |
| F | **Guardião de objetivo** (steward) | metas de semanas/meses | "Novo objetivo: …" | ✅ pronto, com limites deliberados (§8) |
| G | **Hub de integrações** (MCP) | quem já tem servidores MCP | `data/mcp.json` | ✅ pronto |
| H | **Plataforma para construir agentes** (MK8) | devs Java | `docs/pt/PLUGIN_MANUAL.md` | ✅ pronto |

Os modos se combinam: o caso mais rico hoje é **C → D → F** — o Kiwi cria a tool que faltava, usa
num workflow, e o steward passa a usá-la sozinho no ciclo dele.

---

## 4. Casos de uso: conversa, pesquisa e documentos

### 4.1 Perguntas rápidas com ferramentas
- **Quando:** clima, hora num fuso, cotação de cripto, um fato da Wikipedia, as manchetes de um feed.
- **Como pedir:** "Como está o tempo em Curitiba amanhã?", "Quanto está o bitcoin?".
- **Por dentro:** o assistant chama a tool direto; tools de leitura são `idempotent`, então a
  mesma pergunta em poucos minutos sai do cache, sem custo.
- **Limite:** feed RSS com mais de 7 dias é marcado `stale` e o agente vai para a busca.

### 4.2 Pesquisa com fontes
- **Quando:** levantar o estado de um tema, comparar opções, checar se uma API ainda existe.
- **Como pedir:** "Pesquise as alternativas ao X em 2026, com fontes." Peça "pesquisa
  aprofundada" para mais rodadas.
- **Por dentro:** assistant → `agent.research` (busca Brave, Wikipedia, RSS, navegador).
- **Requisito:** `BRAVE_API_KEY` (ambiente ou vault).

### 4.3 Relatórios, artigos, tutoriais
- **Quando:** você quer um **arquivo**, não só uma resposta.
- **Como pedir:** "Escreva um relatório executivo sobre … e salve como `relatorio-x.md`."
- **Por dentro:** researcher → writer, que escolhe um template (relatório de pesquisa,
  comparativo, brief executivo, how-to, tutorial, artigo técnico, docs de API). O arquivo vai
  para `projects/Kiwi/workspace/`; no Telegram, chega como documento.
- **Combine com e-mail:** "…e mande para fulano@exemplo.com" (uma pessoa por e-mail, anexo só do
  workspace; a primeira vez pede a senha SMTP pelo vault).

### 4.4 Memória sobre você
- **Quando:** sempre. Na primeira conversa faça a configuração guiada; depois diga fatos
  duradouros ("prefiro respostas curtas", "trabalho com Java").
- **Por dentro:** `User.md` e `Soul.md` em `mind/`, lidos no começo de cada conversa.

---

## 5. Casos de uso: criar e evoluir plugins com o Kiwi

O creator é o caso de uso mais forte do Kiwi frente aos agentes populares: o código gerado
**passa por revisão, build e smoke test num kernel isolado antes de existir no sistema**, e uma
mudança numa tool instalada precisa passar em **todos** os testes que a versão anterior passou.

### 5.1 Criar uma tool (pronto ✅)

- **Quando:** falta uma integração (uma API pública, um cálculo, uma conversão de formato) e
  você vai usá-la mais de uma vez.
- **Como pedir — seja específico, isso decide o resultado:**

  > Crie uma tool `cep-tool` com a capacidade `tool.cep.lookup` que recebe `cep` (texto, 8
  > dígitos) e devolve logradouro, bairro, cidade e UF usando a API pública ViaCEP
  > (`https://viacep.com.br/ws/<cep>/json/`). Erro claro para CEP inválido ou inexistente.
  > Smoke test: cep 01001000, a resposta deve conter "São Paulo".

  Inclua: **nome**, **capacidade**, **campos de entrada**, **de onde vêm os dados**, **o que
  responder em erro**, e **um caso de teste com um texto esperado** (vira o 1º item da suíte de
  regressão).
- **Por dentro:** creator → (researcher, se há API externa: confere endpoint atual) →
  `agent.code.generate` → `agent.code.review` (até 1 nova tentativa) → `tool.plugin.install`
  (staging, `jbang build`, smoke test em kernel isolado, troca com backup) → `system.catalog.refresh`.
  A tool já pode ser usada na mesma conversa.
- **Se precisar de chave de API:** diga o nome do segredo ("a chave vem do vault como
  `OPENWEATHER_KEY`"). Tools que dependem de segredo podem instalar só com o teste
  "sobe e registra", sem chamada real.
- **Verificar:** `jbang projects/Kiwi/dev/Dev.java --invoke tool.cep.lookup '{"cep":"01001000"}'`
  e a pasta `projects/Kiwi/tools/cep-tool/` (com `regression.json`).

### 5.2 Melhorar uma tool existente (pronto ✅, duas aprovações)

- **Quando:** a tool funciona mas falta um campo, um formato, um tratamento de erro.
- **Como pedir:** "Melhore a `datetime`: aceite `format=time` para devolver só a hora."
- **Por dentro:** creator em modo `modify` lê a versão instalada, gera a nova e só **propõe**
  (`tool.plugin.propose`): build + suíte de regressão inteira + o caso novo. Você recebe o diff em
  `projects/Kiwi/data/proposals/<id>/diff.txt` ("mostra o diff"). Aplicar é um segundo pedido
  ("aplique a proposta"); a versão antiga fica em `previous/`.
- **Garantias:** a nova versão não pode remover uma capacidade declarada nem pular a suíte; se a
  versão instalada mudou desde a proposta, a aplicação é recusada.

### 5.3 Criar um agente ou um plugin de sistema (⚠️ funciona, com menos garantias)

| | Tool | Agente | Sistema |
|---|---|---|---|
| Revisão de código pelo coder | ✅ | ✅ (persona/plugin.json) | ✅ |
| Build no staging | ✅ | ✅ | ✅ |
| **Smoke test em kernel isolado** | ✅ | ❌ não se aplica | ❌ não se aplica |
| Suíte de regressão | ✅ | ❌ | ❌ |
| Fica disponível sem reiniciar | ✅ (on-demand) | ✅ se `on-demand` | ⚠️ um plugin **persistente** só é lançado pelo `Boot` — **reinicie o Kiwi** depois de instalar |

- **Agente** — quando: uma "especialidade" com persona própria (um revisor jurídico, um tradutor
  técnico, um analista de logs). Peça descrevendo o papel, o que ele **não** faz, e quais tags de
  tools ele vê. Depois teste com `Dev.java --invoke agent.<nome> '{...}'`.
- **Sistema** — quando: algo que roda em segundo plano (um agendador, um monitor, um canal novo
  como Discord). Prefira escrever com o [Manual de Plugins](PLUGIN_MANUAL.md) §10–11 e usar o
  creator só como rascunho; revise o código antes de reiniciar.

### 5.4 Usar o Kiwi como "par" para escrever plugins à mão
- **Quando:** o plugin é grande demais para o creator (várias capacidades, estado, threads).
- **Como:** peça ao assistant "gere o código de uma tool que … e salve no workspace, **sem
  instalar**"; edite; instale pedindo "instale a tool a partir de `workspace/<arquivo>.java`"
  (o installer só aceita fontes do `workspace/`). O mesmo gate de smoke test vale.

### 5.5 Dicas que mais evitam falha
1. Uma capacidade por tool, campos de entrada simples (texto/número).
2. Sempre um **smoke test com `contains`**; sem ele a tool só prova que sobe.
3. APIs **sem autenticação** primeiro; chave via vault depois.
4. Ao falhar, leia `projects/Kiwi/logs/` (o installer e o creator dizem a etapa) e peça de novo
   com o erro no texto — o creator tem só um ciclo de correção por pedido.

---

## 6. Casos de uso: workflows

Um workflow é um **DAG** de tarefas: cada tarefa chama uma capacidade; tarefas sem dependência
entre si rodam em paralelo; a saída de uma entra na outra por `{{T1.output.result}}`.

### 6.1 Sob demanda, pelo planner (pronto ✅)
- **Quando:** o pedido tem etapas claras, algumas independentes.
- **Como pedir:** "Pesquise as notícias de IA e de cripto desta semana, em paralelo, depois
  escreva um resumo único e salve como `semana.md`."
- **Por dentro:** assistant → planner (gera o DAG com padrões: linear, fan-out, fan-in, diamante,
  opcional, retry) → `system.workflow.submit` → você recebe "em andamento" e, ao terminar, a
  resposta na mesma conversa.
- **Acompanhar:** dashboard (aba Traces), "qual o status do workflow?", ou
  `Dev.java --invoke system.workflow.status '{}'`. **Cancelar:** "cancele o workflow".

### 6.2 Um DAG fixo, sem LLM no planejamento (pronto ✅)
Quando você já sabe as etapas, submeta o DAG direto — mais barato e previsível (o mesmo DAG
sempre; só as tarefas que são agentes usam LLM):

```json
{"dag": {"tasks": [
  {"id": "T1", "capability": "tool.rss.fetch",   "input": {"url": "https://g1.globo.com/rss/g1/tecnologia/"}},
  {"id": "T2", "capability": "tool.search.query", "input": {"query": "inteligência artificial notícias hoje", "type": "news"}},
  {"id": "T3", "capability": "agent.write", "dependsOn": ["T1", "T2"],
   "onDependencyFailure": "skipWithNull",
   "input": {"topic": "Briefing de tecnologia do dia",
             "findings": "RSS: {{T1.output.result}}\n\nBusca: {{T2.output.result}}",
             "filename": "briefing.md", "language": "pt"}},
  {"id": "T4", "capability": "system.telegram.send", "dependsOn": ["T3"],
   "input": {"message": "{{T3.output.result}}"}}
]}}
```

```powershell
jbang projects/Kiwi/dev/Dev.java --invoke system.workflow.submit (Get-Content briefing-dag.json -Raw)
```

### 6.3 O que o motor garante
- **Durável:** estado em SQLite antes de cada chamada; reiniciou, continua. Uma tarefa em voo só
  é reenviada se for `idempotent` ou tiver `onFailure: retryTask` — **um e-mail nunca sai duas
  vezes**.
- **Um escritor por arquivo:** dois DAGs que escrevem `briefing.md` não se atropelam; o segundo
  espera.
- **Padrões:** `system.workflow.patterns` mostra sequências repetidas 3+ vezes em 7 dias —
  candidatas a virar **uma** capacidade (o steward usa isso para propor criar uma tool).

---

## 7. Workflows contínuos: o Kiwi está pronto?

**Resposta curta: ainda não como recurso nativo; sim com um contorno simples.**

### 7.1 O que existe
| Recurso | Existe? |
|---|---|
| Executar um DAG uma vez, com durabilidade | ✅ |
| Detectar trabalho repetido (`workflow.patterns`) | ✅ |
| Algo periódico dentro do Kiwi | ✅ só o **heartbeat**, e só para **um alvo** (o ciclo do steward) |
| **Salvar** um workflow com nome e rodá-lo de novo | ✅ rotinas (`system.workflow.routine.save/run`) |
| **Agendar** (cron: "todo dia às 7h") | ✅ só diário `at` HH:MM ou a cada N horas, como o dono da rotina (hoje o steward as cria) |
| Aprovação **permanente** para um DAG recorrente | ❌ — aprovação vale para aquele DAG, **uma vez**, 24 h |
| Lembrar "o que já avisei" entre execuções (monitor sem repetição) | ⚠️ só via arquivos no workspace ou o diário do steward |

### 7.2 Por que o steward não resolve isso sozinho
O steward age a cada hora, mas por desenho: no máximo 4 workflows e 16 tarefas por dia, **só
capacidades reversíveis**, escreve só no rascunho dele, **nunca fala com você**. Mandar algo para
o Telegram ou e-mail, ou pôr um arquivo no seu workspace, é irreversível → **pede aprovação a
cada vez**. Para um briefing diário isso vira uma aprovação por dia. Ele serve para **perseguir
um objetivo**, não para **rodar uma rotina**.

### 7.3 Contorno que funciona hoje: agendador do sistema operacional + `Dev.java`

1. Deixe o Kiwi rodando: `jbang projects/Kiwi/Boot.java --dev` (ou `Start.java`). **Importante:**
   se o Kiwi não estiver no ar, o `Dev.java` sobe um sistema temporário e o derruba ao sair — o
   DAG morreria junto. Confira com `jbang projects/Kiwi/dev/Health.java`.
2. Salve o DAG (§6.2) num arquivo, p.ex. `C:\kiwi-jobs\briefing-dag.json`.
3. Crie `C:\kiwi-jobs\briefing.ps1`:
   ```powershell
   Set-Location C:\Java\MK8
   jbang projects/Kiwi/dev/Dev.java --invoke system.workflow.submit (Get-Content C:\kiwi-jobs\briefing-dag.json -Raw)
   ```
4. Agende (todo dia às 7h):
   ```powershell
   schtasks /Create /TN "Kiwi Briefing" /SC DAILY /ST 07:00 /TR "pwsh -NoProfile -File C:\kiwi-jobs\briefing.ps1"
   ```
   No Linux/macOS, uma linha de `cron` com o mesmo comando.

Variações:
- **Com o assistant no meio** (mais flexível, mais caro):
  `Dev.java --prompt "Faça o briefing de tecnologia do dia e mande no Telegram"` — o assistant
  planeja a cada vez; o resultado varia mais.
- **Monitor com memória:** uma tarefa lê `workspace/monitor-estado.md` (`tool.filesystem.op`),
  um agente compara com o novo dado, outra tarefa reescreve o arquivo, e o envio só acontece se
  houver novidade — peça ao **creator** uma tool que faça a comparação de forma determinística.

Por que esse contorno é seguro: o submitter é o cliente de dev (não um agente com política de
orçamento), então o DAG roda **como você o escreveu** — nenhuma LLM decide enviar outra coisa. A
contrapartida: **não há limite de orçamento** para ele; mantenha DAGs pequenos e revise-os.

### 7.4 Contorno dentro do Kiwi: um plugin de sistema "agendador"
Peça ao creator (ou escreva com o Manual de Plugins §10) um plugin de sistema persistente que
lê `data/schedules.json` (`{nome, cron, dag}`) e chama `system.workflow.submit` na hora certa.
Funciona com a arquitetura atual, mas: sem smoke test para plugins de sistema, e só começa a
rodar **depois de reiniciar** o Kiwi. É o caminho natural para virar recurso nativo (§11).

---

## 8. Objetivos de longo prazo (steward)

- **Quando:** uma meta que leva semanas e se beneficia de trabalho de fundo e de um diário —
  "acompanhar o mercado de bancos de dados vetoriais e montar um comparativo", "estudar para a
  certificação X", "mapear fornecedores de Y".
- **Como pedir:** "Novo objetivo: … até <data>, <com que frequência>; quero receber <o quê>;
  vigie <o quê>". O objetivo vira um contrato (Prazo, Ritmo, Entregáveis, Vigiar, marcos com
  data); o que você não disser ele propõe. Depois: "Como vai o objetivo?", "Traga o
  entregável", "O que já tentamos sobre X?", "Pause/retome o objetivo".
- **Por dentro:** a cada hora (se o objetivo está ativo e há orçamento), um ciclo: lê objetivo,
  resumo, últimas entradas; trabalha no marco mais urgente — atualiza o entregável
  (`<pasta>/entregavel.md`), observa o que está em Vigiar (`<pasta>/observacoes.csv`) ou
  pesquisa — sempre **um passo pequeno e reversível**, no rascunho dele; registra no diário (buscável,
  FTS5). Passos irreversíveis viram 🔔 pedido de aprovação em todos os canais. Pode propor criar
  uma tool que falta (§5) — com sua aprovação.
- **Teste rápido:** `MK8_HEARTBEAT_SECONDS=60` para ver ciclos em minutos (custa LLM).
- **Limites:** 12 ciclos / 4 workflows / 16 tarefas por dia (em
  `system/budget/plugin.json`); só um objetivo ativo.

---

## 9. Integrações: MCP, Telegram, e-mail

- **MCP** — quando: você já usa servidores MCP (notas, GitHub, banco de dados, calendário).
  Liste-os em `projects/Kiwi/data/mcp.json`; cada tool vira `mcp.<servidor>.<tool>` para o
  assistant e o planner. O servidor roda isolado (sem socket do kernel, sem vault). O steward
  precisa de aprovação para usá-los.
- **Telegram** — quando: usar o Kiwi pelo celular e receber arquivos/notificações. Sempre com
  `TELEGRAM_ALLOWED_USERS`; nunca `*`. É também o destino natural dos workflows recorrentes
  (`system.telegram.send`).
- **E-mail** — quando: entregar um relatório a uma pessoa. Um destinatário por envio, anexos só
  do workspace, credenciais no vault.

---

## 10. Quando não usar o Kiwi

- **Comprar, logar em sites com sua senha, mexer em dinheiro** — não há suporte, e os relatos
  sobre outros agentes mostram que é o uso mais arriscado.
- **Vários usuários** (família, equipe) — o modelo é **um dono**; o Telegram até aceita vários
  ids, mas todos têm o poder do dono (instalar plugins, ler o vault).
- **Tarefas de alta frequência ou tempo real** (segundos) — cada etapa com LLM custa segundos e
  tokens; use uma tool ou plugin de sistema sem LLM.
- **Painel exposto na rede** — o dashboard não tem autenticação; mantenha em `127.0.0.1`.
- **Rotinas que precisam rodar sem você supervisionar o código** — enquanto não houver
  agendador nativo com orçamento (§11), revise todo DAG agendado.

---

## 11. Lacunas e próximos passos sugeridos

Ordenados pelo que destrava mais casos de uso do §2:

1. **Workflows nomeados** (✅ em parte: rotinas, sem `vars`) — `system.workflow.save {name, dag}` / `system.workflow.run {name, vars}`,
   guardados no `workflows.db`. O planner passa a reutilizar em vez de replanejar.
2. **Agendador nativo** (✅ em parte: o motor de workflows roda as rotinas, sem cron nem sujeito próprio) — plugin de sistema `scheduler` (cron + fuso), submetendo workflows
   nomeados com um **sujeito de orçamento próprio** (limites diários por agendamento) e
   reportando falhas por `owner.notify` (resolve a "falha silenciosa noturna").
3. **Aprovação permanente com limite** — aprovar um DAG recorrente uma vez, com validade e número
   máximo de execuções (`maxUses`, `expiresAt`), em vez de uma aprovação por execução.
4. **Entrega ao dono como capacidade** — `owner.deliver {text, file?}` que escolhe o canal ativo,
   para o steward e os agendamentos não precisarem conhecer o Telegram.
5. **Estado de monitor** — um pequeno KV persistente por agendamento ("último item visto"), para
   avisar só quando há novidade.
6. **Plugins de sistema instalados em runtime** — o installer pedir ao kernel para lançar um
   plugin persistente recém-instalado (hoje só o `Boot` lança) e um smoke test "sobe e
   conecta" para eles.

Com 1–3 o Kiwi cobre o caso de uso nº 1 dos agentes pessoais (briefing/monitor recorrente)
mantendo o que já o diferencia: limites e aprovações aplicados fora da LLM.
