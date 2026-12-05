# Concorrência no Kiwi — plano

> Status: **planejado** (nada implementado). Vem **antes** do modo multiusuário
> ([family-design.md](family-design.md)), que o pressupõe.
> Método: KISS e DRY, abordagem evolutiva — cada passo é pequeno, independente, tem testes e smoke
> próprios e vira um commit; nada de infraestrutura nova (sem filas externas, sem banco novo, sem
> trava distribuída). Kernel intocado; em `agent/`, só correção genérica.

## 0. Por que agora (e não só no family)

O Kiwi **já é concorrente com uma pessoa só**: o heartbeat roda rotinas enquanto o dono conversa,
um workflow dispara tarefas em paralelo, vários agentes gravam no mesmo workspace, o dono pode
falar pelo Telegram e pelo console ao mesmo tempo. As lacunas abaixo já existem hoje; o family só as
torna frequentes. Fechá-las antes separa os problemas: um bug na Fase 2 do family será de
privacidade, não de concorrência.

## 1. O que já está pronto (conferido no código)

| Peça | Como lida com concorrência |
|---|---|
| Agentes (`agent/AgentCore.java`) | uma trava por sessão: as mensagens de uma conversa vão uma de cada vez; conversas diferentes correm em paralelo (threads virtuais) |
| Canais (`helpers/Channel.java`, Telegram) | cada mensagem recebida ganha uma thread; o agente serializa por sessão |
| `context` (mind) | trava + **versão otimista** (`version` = hash do arquivo; salvar com versão velha é recusado: "recarregue, junte, salve") + gravação atômica (temporário + renomear) |
| `vault` | trava + gravação atômica |
| `budget` | trava única: autorizar e registrar o gasto é atômico; duas aprovações do mesmo item → uma vale |
| `workflow` | trava por workflow + SQLite em WAL com `busy_timeout` |
| LLM | o cliente tenta de novo (`maxRetries`); o `triage` trata 429 como "espere" |

## 2. As lacunas

| # | Lacuna | Efeito hoje | Efeito no family |
|---|---|---|---|
| L1 | A tool de arquivos grava direto (`Files.writeString`): sem versão, sem gravação atômica | dois agentes (ou uma rotina e uma conversa) editam o mesmo arquivo → a última gravação vence, sem aviso; um leitor pode ver o arquivo pela metade | a lista de compras do espaço `familia` editada por duas pessoas perde mudanças |
| L2 | Ordem de mensagens seguidas da mesma conversa não é garantida (uma thread por mensagem no canal; trava por sessão sem fila justa no agente) | duas mensagens mandadas em milissegundos podem ser atendidas invertidas | o mesmo, com mais gente |
| L3 | `SessionStore` usa uma conexão SQLite compartilhada sem `synchronized` | funciona (comandos isolados; o driver serializa), mas é sorte, não contrato | mais sessões em paralelo no mesmo agente |
| L4 | Não sabemos o limite: quantas conversas em paralelo antes de ficar lento ou estourar o limite da LLM; quanto atrasa o trabalho de fundo (um ciclo do steward por vez) | — | 5–10 pessoas com rotinas próprias |

**Fora deste plano:** orçamento por pessoa (não existe sem pessoas — family, Fase 2); paralelizar o
heartbeat ou criar filas por pessoa (YAGNI: só se o C0 mostrar um número ruim).

## 3. Passos

### C0 — Mapa e medição (sem mudar comportamento)
- Na tabela de dados do [componentes.md](componentes.md) §4, uma coluna **"Como trava"** para cada
  dado (trava, versão, atômico, WAL, nada). É o mapa — não uma lista nova (DRY).
- Smoke `dev/` de carga: N sessões em paralelo (N = 1, 5, 10) mandando prompts curtos a uma instância
  isolada; registra latência, erros e 429. Mais uma rotina disparando no meio, para medir o atraso
  do trabalho de fundo.
- Teste que **reproduz** L2 (duas mensagens seguidas, resposta fora de ordem). Se não reproduzir em
  muitas tentativas, L2 desce para "documentado" e o C3 não acontece.
- Saída: os números no fim deste documento e a decisão sobre L4 (nada a fazer, ou um passo novo).

### C1 — Gravação atômica num lugar só
- `Workspace.writeAtomic(Path, String)` no helper que já existe (`helpers/Workspace.java`, já incluído
  pela tool de arquivos e pela maioria dos plugins): temporário + renomear, como o `context` faz.
- A tool de arquivos passa a usá-la em `write` (o caminho do workspace e o do scratch).
- `context`, `budget`, `triage`, `vault` já têm a sua versão: **migram só quando forem mexidos**, sem
  refatorar por refatorar.
- Testes: um leitor em laço nunca vê um arquivo parcial durante gravações grandes; `write` continua
  igual para quem chama.

### C2 — Versão otimista nos arquivos
- `Workspace.version(Path)` (o mesmo cálculo do `context`: hash curto do conteúdo; `"new"` se não
  existe) — o `context` passa a chamar este quando for mexido.
- `read` devolve `{result, version}`; `write` aceita `version` **opcional**: se veio e não bate,
  recusa com a mesma frase do `context` ("mudou desde que você leu: leia de novo, junte, grave com a
  versão nova"). Sem `version`, o comportamento é o de hoje — nada quebra.
- `append` não usa versão: uma trava por arquivo basta (acrescentar não perde o que já está lá).
- A descrição da tool ensina o agente a mandar a versão ao editar um arquivo que leu.
- O family (Fase 2) torna a versão **obrigatória** em espaços compartilhados — uma linha lá, não
  uma regra nova aqui.
- Testes: duas gravações com a mesma versão → a segunda é recusada e nada se perde em silêncio;
  gravação sem versão funciona como antes; `append` concorrente não perde linhas.

### C3 — Ordem por conversa (só se o C0 reproduzir L2)
- No helper `Channel` (todos os canais herdam): as mensagens de uma mesma conversa entram no
  barramento em ordem (uma fila por conversa; conversas diferentes seguem em paralelo).
- Se o teste mostrar que a inversão também acontece no agente, a trava por sessão em `agent/` vira
  uma fila justa (correção genérica, pequena).
- Teste: o do C0, agora passando.

### C4 — `SessionStore` seguro por contrato
- `synchronized` em `loadInto`, `save`, `prune` e `clear` (`agent/SessionStore.java`). Correção
  genérica de poucas linhas.
- Teste: N sessões salvando em paralelo no mesmo agente; histórico de cada uma íntegro e separado.

## 4. Testes (resumo)

| # | Passo | Cenário | Esperado |
|---|---|---|---|
| T1 | C1 | leitor em laço enquanto um arquivo grande é regravado | nunca vê conteúdo parcial |
| T2 | C2 | dois escritores leem a versão v1 e gravam | um grava, o outro é recusado e relê |
| T3 | C2 | `write` sem `version` | igual a hoje |
| T4 | C2 | dois `append` concorrentes no mesmo arquivo | todas as linhas presentes |
| T5 | C3 | duas mensagens seguidas na mesma conversa | respondidas na ordem |
| T6 | C4 | N sessões gravando histórico ao mesmo tempo | nenhuma mistura, nenhum erro |
| T7 | C0 | carga com N = 10 sessões + uma rotina | números registrados; sem erro além de 429 tratado |

## 5. O que não muda
- Kernel e interceptors.
- O contrato das tools (`version` é opcional e aditivo).
- O modelo de sessão: uma conversa = uma sessão = uma fila.

## 6. Resultados (preencher no C0)
_Pendente._
