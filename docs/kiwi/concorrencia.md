# Concorrência no Kiwi — plano

> Status: **concluído** (C-1 a C4, dez/2026) — resultados no §6; um achado fica registrado (L6). Vem **antes** do modo multiusuário
> ([family-design.md](family-design.md)), que o pressupõe.
> Método: KISS e DRY, abordagem evolutiva — cada passo é pequeno, tem testes e smoke próprios e
> vira um commit (a ordem entre eles está no §3); nada de infraestrutura nova (sem filas externas, sem banco novo, sem
> trava distribuída). Kernel intocado; em `agent/`, só correção genérica.

## 0. Por que agora (e não só no family)

O Kiwi **já é concorrente com uma pessoa só**: o heartbeat roda rotinas enquanto o dono conversa,
um workflow dispara tarefas em paralelo, vários agentes gravam no mesmo workspace, o dono pode
falar pelo Telegram e pelo console ao mesmo tempo. As lacunas abaixo já existem hoje; o family só as
torna frequentes. Fechá-las antes separa os problemas: um bug na Fase 2 do family será de
privacidade, não de concorrência.

## 1. O que já está pronto (conferido no código)

**Premissa que sustenta tudo: um processo por plugin.** O kernel nunca sobe dois processos do mesmo
plugin (`PluginInterceptor`: um plugin sob demanda que já roda é reaproveitado; duas subidas ao
mesmo tempo viram uma). Por isso uma trava **dentro do processo** basta para o `context`, o
`budget`, o cofre e a tool de arquivos — sem trava entre processos. Confirmado no C0 (`KernelTests`: 6 chamadas
simultâneas a um plugin parado → um processo), depois de corrigir uma corrida na partida sob
demanda (ver C0). Vale **por instância**: duas instâncias nunca dividem dados — o Boot recusa isolamento parcial (C-1).

| Peça | Como lida com concorrência |
|---|---|
| Agentes (`agent/AgentCore.java`) | uma trava por sessão: as mensagens de uma conversa vão uma de cada vez; conversas diferentes correm em paralelo (threads virtuais) |
| Canais (`helpers/Channel.java`, Telegram) | cada mensagem recebida ganha uma thread; o agente serializa por sessão |
| `context` (mind) | trava + **versão otimista** (`version` = hash do arquivo; salvar com versão velha é recusado: "recarregue, junte, salve") + gravação atômica (temporário + renomear) |
| `vault` | trava + gravação atômica |
| `budget` | trava única: autorizar e registrar o gasto é atômico; duas aprovações do mesmo item → uma vale |
| `workflow` | trava por workflow + SQLite em WAL com `busy_timeout` |
| blackboard (kernel) | versão otimista com conferir-e-gravar numa operação só (`store.compute`): o modelo que o C2 segue |
| LLM | o cliente tenta de novo (`maxRetries`); o `triage` trata 429 como "espere" |

## 2. As lacunas

| # | Lacuna | Efeito hoje | Efeito no family |
|---|---|---|---|
| L1 | A tool de arquivos grava direto (`Files.writeString`): sem versão, sem gravação atômica | dois agentes (ou uma rotina e uma conversa) editam o mesmo arquivo → a última gravação vence, sem aviso; um leitor pode ver o arquivo pela metade | a lista de compras do espaço `familia` editada por duas pessoas perde mudanças |
| L2 | Ordem de mensagens seguidas da mesma conversa não é garantida (uma thread por mensagem no canal; trava por sessão sem fila justa no agente) | duas mensagens mandadas em milissegundos podem ser atendidas invertidas | o mesmo, com mais gente |
| L3 | `SessionStore` usa uma conexão SQLite compartilhada sem `synchronized` | funciona (comandos isolados; o driver serializa), mas é sorte, não contrato | mais sessões em paralelo no mesmo agente |
| L4 | Não sabemos o limite: quantas conversas em paralelo antes de ficar lento ou estourar o limite da LLM; quanto atrasa o trabalho de fundo (um ciclo do steward por vez); se o envio do Telegram bate no limite dele (o plugin não trata 429 ao enviar) | — | 5–10 pessoas com rotinas próprias e avisos para todos |
| L5 | Outros escritores do workspace além da gravação da tool: o `promote` (rascunho → workspace) usa `Files.copy` com sobrescrita, não atômico; o browser salva arquivos; o plugin-installer grava | um leitor pode ver um arquivo promovido pela metade | o mesmo |

Estado: L1, L2, L3 e L5 **fechadas** (C1–C4); L4 **medida** — nada a fazer para 10 conversas
simultâneas (§6); L7 **fechada** (achada no RoutingEval de 05/12/2026); L6 **registrada**:

| # | Lacuna | Efeito | Decisão |
|---|---|---|---|
| L7 | No Windows, o kernel lia e escrevia cada conexão com duas virtual threads; um socket esperado pelas duas ao mesmo tempo pode perder o aviso "pode escrever" (problema do `wepoll` no JDK, discutido na lista loom-dev em fev/2026; não acontece no Linux/WSL) | a escrita daquela conexão fica parada para sempre: o cliente não recebe mais nada (no RoutingEval, o observador parou no caso 24 com a resposta já dada; o dashboard também é observador) | **fechada:** a thread de escrita de cada conexão é de plataforma (`Kernel.java`). Reprodução isolada: travou 3 de 3 com duas virtual threads, 0 com a escrita de plataforma (2 min, 32 conexões) e 0 no WSL com o código antigo; `KernelTests` "big frames keep flowing" falhou 2 de 2 antes e passa depois. Não veio do C0–C4 |
| L6 | Um plugin sob demanda desligado por inatividade no mesmo instante em que chega um pedido para ele | o pedido roteado ao processo que morre fica sem resposta até o tempo limite do kernel (45 min no Kiwi) | raro (o plugin precisa estar parado há 5–10 min e o pedido chegar no milissegundo do desligamento); fica registrado. Correção, se aparecer: o kernel responder com erro os pedidos em andamento de um plugin que ele mesmo parou |

**Fora deste plano:** orçamento por pessoa (não existe sem pessoas — family, Fase 2); paralelizar o
heartbeat ou criar filas por pessoa (YAGNI: só se o C0 mostrar um número ruim).

## 3. Passos

**Precedência:**

```
C-1 (pré-requisitos: partida do JBang, isolamento de instâncias)   ✅ feito
 │
C0 (mapa + medição + reproduzir L2)                                ✅
 ├── C4 (SessionStore)        independente: pode vir logo depois     ✅
 ├── C1 (gravação atômica) ──► C2 (versão)                           ✅ ✅
 └── C3 (ordem)               o C0 reproduziu a inversão             ✅
```

Ordem sugerida: **C0 → C4 → C1 → C2 → C3 (condicional)**; depois, a Fase 0 do family. Antes do C0
nada bloqueia; o único custo é a carga do C0, que chama a LLM de verdade — instância isolada,
prompts curtos, de preferência um modelo barato.

### C-1 — Pré-requisitos ✅ (dez/2026)
Achados ao preparar o plano; já derrubavam plugins com uma pessoa só.
- **Partida do JBang (Windows).** O `jbang.cmd` grava em `<cache do jbang>/%RANDOM%.jbang.tmp`, e o
  cmd sorteia o `%RANDOM%` a partir do relógio em segundos: dois JBang iniciados no mesmo segundo
  pegam o mesmo arquivo e o perdedor morre ("O arquivo já está sendo usado por outro processo").
  Vale até para execuções **em sequência** no mesmo segundo: o arquivo apagado pela anterior ainda
  fica preso por um instante (provavelmente o antivírus) — o smoke reproduziu isso.
  Derrubou o `context` 4 vezes e o `budget` 3 (incidentes #1 e #4) e o smoke do SimpleProject. O
  espaçamento antigo era de 800 ms e só dentro de um processo. Agora `kernel/Jbang.java`: o
  `Jbang.cmd(...)` de um comando jbang espera até a última partida **na máquina** — de qualquer
  processo: kernel, Boot, instalador, outra instância — ter 1100 ms (um carimbo `mk8-launch.stamp`
  ao lado dos temporários, lido e gravado sob trava de arquivo). Ninguém espaça à mão: quem monta o
  comando com `Jbang.cmd` já ganha isso (o `tests/Smoke.java`, que chamava o `jbang.cmd` direto,
  passou a usá-lo). Teste: `KernelTests` ("jbang: launches paced across processes").
- **Isolamento de instâncias.** Uma instância de teste com parte das variáveis `MK8_*` gravou nos
  `logs/` e no `triage.json` do dono (a receita do `dev/README.md` (hoje `launcher/README.md`) não tinha `MK8_TRIAGE_FILE` nem
  `MK8_MCP_CONFIG`). Agora é tudo ou nada: numa instância com socket próprio, todas as variáveis de
  estado (`Boot.INSTANCE_VARS`) definidas; na do dono, nenhuma. Um conjunto parcial faz o Boot
  recusar a partida, dizendo o que falta (`BootHelper.missingIsolationVars`). Receita do
  `dev/README.md` (hoje `launcher/README.md`) e o `RoutingEval` completados. Teste: `SecurityTests` ("partial isolation refused").
- **Regressão que dependia da internet.** No `ToolsTests`, um caso que não alcança a API pública
  (timeout, DNS, conexão recusada) conta como SKIP, com o motivo, e não como falha da tool.

### C0 — Mapa e medição ✅
- Na tabela de dados do [componentes.md](componentes.md) §4, uma coluna **"Como trava"** para cada
  dado (trava, versão, atômico, WAL, nada). É o mapa — não uma lista nova (DRY).
- Smoke `dev/` de carga: N sessões em paralelo (N = 1, 5, 10) mandando prompts curtos a uma instância
  isolada; registra latência, erros e 429. Mais uma rotina disparando no meio, para medir o atraso
  do trabalho de fundo.
- Teste da **premissa** (§1): duas chamadas simultâneas a um plugin sob demanda parado → um processo
  só; e a borda: o plugin sendo desligado por inatividade quando chega um pedido novo (o pedido
  não pode se perder nem cair em dois processos).
- No mapa, os outros escritores do workspace (L5): o browser e o plugin-installer mudam só se o
  mapa mostrar risco.
- Na carga, também os envios do Telegram (avisos para todos): aparece 429? (L4)
- Teste que **reproduz** L2 (duas mensagens seguidas, resposta fora de ordem). Se não reproduzir em
  muitas tentativas, L2 desce para "documentado" e o C3 não acontece.
- Saída: os números no fim deste documento e a decisão sobre L4 (nada a fazer, ou um passo novo).

**Feito:** a coluna "Como trava" no [componentes.md](componentes.md) §4 (o browser já baixa para um
temporário e renomeia, e o instalador grava cada proposta numa pasta própria: de L5 sobrou só o
`promote`). O teste da premissa achou uma **corrida na partida sob demanda**: o kernel olhava "já
roda?" e só depois marcava "subindo", e uma segunda chamada podia passar entre os dois e subir outro
processo; agora marca primeiro e olha depois (`PluginInterceptor.spawnEntry`, correção genérica).
A medição ao vivo é `tests/LoadEval.java` (como o `RoutingEval`: instância própria, LLM real, fora da
suíte rápida). Achado sobre o desligamento por inatividade: L6.

### C1 — Gravação atômica num lugar só ✅
- `Workspace.writeAtomic(Path, String)` no helper que já existe (`helpers/Workspace.java`, já incluído
  pela tool de arquivos e pela maioria dos plugins): temporário + renomear, como o `context` faz.
- A tool de arquivos passa a usá-la em `write` (o caminho do workspace e o do scratch) e no
  `promote` com sobrescrita (copiar para um temporário ao lado + renomear, no lugar do `Files.copy`).
- `context`, `budget`, `triage`, `vault` já têm a sua versão: **migram só quando forem mexidos**, sem
  refatorar por refatorar.
- Testes: um leitor em laço nunca vê um arquivo parcial durante gravações grandes; `write` continua
  igual para quem chama.

**Feito:** `Workspace.writeAtomic`/`copyAtomic` (temporário único ao lado + renomear) usados pela tool
de arquivos no `write` (workspace e scratch) e no `promote`. Achado do teste: **no Windows, renomear
por cima de um arquivo que alguém está lendo falha** (AccessDenied); a troca é tentada de novo por
até ~2 s — uma leitura dura milissegundos. O `context` não sofre disso: quem lê o `mind/` é ele mesmo,
sob a mesma trava.

### C2 — Versão otimista nos arquivos ✅
- `Workspace.version(Path)` (o mesmo cálculo do `context`: hash curto do conteúdo; `"new"` se não
  existe) — o `context` passa a chamar este quando for mexido.
- `read` com `withVersion: true` devolve `{result, version}` — opcional, para não mudar o `read`
  de quem já o usa (workflows passam o texto lido adiante); `write` aceita `version` **opcional**. Conferir e gravar são
  **um passo só**: uma trava por arquivo, e dentro dela compara a versão e grava (C1) — como o
  `store.compute` do blackboard. Conferir fora da trava deixaria duas gravações passarem. Se a
  versão veio e não bate, recusa com a mesma frase do `context` ("mudou desde que você leu: leia de novo, junte, grave com a
  versão nova"). Sem `version`, o comportamento é o de hoje — nada quebra.
- `append` não usa versão: uma trava por arquivo basta (acrescentar não perde o que já está lá).
- A descrição da tool ensina o agente a mandar a versão ao editar um arquivo que leu.
- O family (Fase 2) torna a versão **obrigatória** em espaços compartilhados — uma linha lá, não
  uma regra nova aqui.
- Testes: duas gravações com a mesma versão → a segunda é recusada e nada se perde em silêncio;
  gravação sem versão funciona como antes; `append` concorrente não perde linhas.

**Feito:** `Workspace.version`/`lockOf`; a tool de arquivos (manifesto 1.2.0) compara e grava sob a
trava do arquivo; um agente isolado edita "o arquivo que leu" (a cópia dele, senão a do dono). O
`write` devolve a versão nova, para editar de novo. `WorkspaceTests`: 8 editores da mesma versão →
exatamente 1 grava, 7 são avisados.

### C3 — Ordem por conversa ✅
- No helper `Channel` (todos os canais herdam): as mensagens de uma mesma conversa entram no
  barramento em ordem (uma fila por conversa; conversas diferentes seguem em paralelo).
- Se o teste mostrar que a inversão também acontece no agente, a trava por sessão em `agent/` vira
  uma fila justa (correção genérica, pequena).
- Teste: o do C0, agora passando.

**Feito:** a inversão acontecia nos dois pontos. No agente (`agent/Agent.java`, genérico): o laço que
lê o socket já recebe tudo em ordem; agora ele enfileira os `chat.prompt` por sessão (`inOrder`) — só
eles: respostas de tools nunca esperam atrás de um turno (seria um impasse). No Telegram: uma fila
por chat (`TelegramPlugin.inOrder`); o console já é uma thread só. Testes: `AgentTests`,
`TelegramTests`; ao vivo, `LoadEval` (§6).

### C4 — `SessionStore` seguro por contrato ✅
- `synchronized` em `loadInto`, `save`, `prune` e `clear` (`agent/SessionStore.java`). Correção
  genérica de poucas linhas.
- Teste: N sessões salvando em paralelo no mesmo agente; histórico de cada uma íntegro e separado.

**Feito:** métodos `synchronized`; `AgentTests` (12 sessões × 15 gravações em paralelo).

## 4. Testes (resumo)

| # | Passo | Cenário | Esperado |
|---|---|---|---|
| T1 | C1 | leitor em laço enquanto um arquivo grande é regravado | nunca vê conteúdo parcial |
| T2 | C2 | dois escritores leem a versão v1 e gravam | um grava, o outro é recusado e relê |
| T3 | C2 | `write` sem `version` | igual a hoje |
| T4 | C2 | dois `append` concorrentes no mesmo arquivo | todas as linhas presentes |
| T5 | C3 | duas mensagens seguidas na mesma conversa | respondidas na ordem |
| T6 | C4 | N sessões gravando histórico ao mesmo tempo | nenhuma mistura, nenhum erro |
| T7 | C0 | carga com N = 1, 5, 10 sessões (`LoadEval`) | números registrados (§6) |
| T8 | C0 | duas chamadas simultâneas a um plugin sob demanda parado | um processo só; as duas respondidas |
| T9 | C1 | `promote` com sobrescrita enquanto um leitor lê o destino | nunca vê conteúdo parcial |

## 5. O que não muda
- Kernel e interceptors.
- O contrato das tools (`version` e `withVersion` são opcionais e aditivos).
- O modelo de sessão: uma conversa = uma sessão = uma fila.

## 6. Resultados (C0, 05/12/2026, `tests/LoadEval.java`, LLM real, instância isolada)

| Medida | Resultado |
|---|---|
| Memória de uma instância | ~1,2–1,4 GB em 33–38 processos (11–13 JVMs), três medições |
| Ordem (L2), antes do C3 | 3 de 6 pares invertidos (e 1 de 2 numa rodada curta) — reproduzido |
| Ordem (L2), depois do C3 | 10 de 10 pares na ordem (com 10 conversas ao mesmo tempo logo depois: todas respondidas, mediana 5,0 s) |
| Carga N = 1 / 5 / 10 conversas ao mesmo tempo | todas respondidas; mediana 4,3 / 3,6 / 3,8 s; máximo 4,3 / 4,6 / 4,6 s |
| 429 (limite da LLM) | nenhum |

**Decisão sobre L4:** nada a fazer para 5–10 pessoas — 10 conversas simultâneas custam o mesmo que
uma. **Não medido**, e por quê: o envio do Telegram com avisos para todos (exigiria mandar mensagens
reais ao dono; com 10 chats o Kiwi fica muito abaixo do limite do Telegram, e um 429 viraria
incidente do triage, que o trata como "espere") e o atraso do trabalho de fundo (heartbeat desligado
na instância de teste; um ciclo do steward por vez, como já documentado). Ficam para quando o uso
real mostrar.

A memória confirma a decisão 13 do [family-design.md](family-design.md): um Kiwi por pessoa custaria
~1,3 GB cada.

**Regressão de comportamento depois do C0–C4** (`tests/RoutingEval.java`, 27 casos, LLM real, instância
isolada, ~10 min): 1ª rodada 24/27 (89 %) — o planner, no primeiro pedido logo depois de subir, montava o DAG
sem a lista "Capabilities in the system" (a missão lia o prompt antes de buscar o catálogo; bug antigo,
não do C0–C4) e respondia com SBAR. Corrigido em `agent/` (prompt e tools lidos juntos, depois do catálogo;
teste em `AgentTests`). 2ª rodada: **26/27 (96 %)**, 0 de 32 delegações com falha — a linha de base para o
V0 do family. O caso restante (frete dos Correios) foi o assistant pedir os CEPs antes: variação aceitável.
