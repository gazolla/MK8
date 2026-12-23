# Kiwi — Componentes, helpers e dados

> Mapa do que existe no Kiwi e de onde cada coisa se encaixa. Serve para entender a estrutura e
> para decidir onde algo novo deve morar sem "estragar" o desenho (§5).

---

## 0. Dois andares: o motor e a distribuição

| | **MK8** (o motor) | **Kiwi** (a distribuição) |
|---|---|---|
| O que é | o núcleo genérico: leva mensagens de um plugin a outro | um assistente completo montado **em cima** do motor |
| O que define | os **tipos** de peça (agente, sistema, tool) e as regras do barramento | as **peças concretas** de cada tipo, o código comum e os dados |
| Sabe o que é e-mail, objetivo, família? | **não** | sim |
| Onde fica | `kernel/`, `agent/` | `projects/Kiwi/` |

É como no Linux: o **kernel** é o motor; **Ubuntu** ou **Fedora** são distribuições montadas em
cima dele. O Kiwi é a distribuição do MK8. Ou, em programação: o MK8 dá a **classe** ("um agente é
um plugin com LLM que conversa e usa tools"), o Kiwi cria as **instâncias** (o `assistant`).

Na estrutura há dois tipos de coisa:

- **Peças** — fazem algo: plugins (agentes, sistema, tools) e os interceptors do kernel.
- **Dados** — são informação: a Soul, o perfil, os arquivos, as chaves, os históricos.

E, entre elas, os **helpers**: código comum que os plugins incluem para não repetir (não são peças
nem dados).

---

## 1. O motor (MK8)

### 1.1 Kernel e interceptors (`kernel/`)

O kernel é o **barramento**: todo pedido e resposta é um `KernelEvent` (tipo, payload, origem,
`correlationId`, `sessionId`…). O `sessionId` é **opaco**: o kernel o leva de ponta a ponta sem
saber o que significa. Cada evento passa por uma cadeia de interceptors:

| Interceptor | Papel |
|---|---|
| Idempotency | descarta pedidos repetidos e junta pedidos iguais em andamento |
| Security | aplica as regras declaradas nos manifestos (`allowedCallerTypes`, `internal`…) — genérico, sem domínio |
| Capability | o catálogo vivo de capabilities: registro, roteamento e leilão entre provedores |
| Plugin | descobre os `plugin.json`, publica o catálogo, sobe e derruba processos (persistentes e sob demanda) |
| Blackboard | quadro compartilhado chave→valor, com escopos `session`, `workflow` e global |
| Log | junta os logs de todos (`logs/`); um ERROR não resolvido vira `system.error` |

### 1.2 Os tipos de plugin

Todo plugin tem um `plugin.json` (o **manifesto**) com `type`, capabilities e ciclo de vida:

| Tipo | O que é | Ciclo de vida típico |
|---|---|---|
| **agent** | tem LLM, persona e tools; conversa ou executa missões | `persistent` (sempre de pé) ou `on-demand` (sobe quando chamado) |
| **system** | infraestrutura da distribuição, sem LLM | quase sempre `persistent` |
| **tool** | uma ação concreta, chamada por agentes ou workflows | `on-demand` |

### 1.3 O runtime de agentes (`agent/`)

O código comum de **todo** agente: o laço de conversa e de missão, a chamada ao LLM e às tools, o
roteamento de capabilities, a leitura de skills (os `.md` da persona) e o histórico por sessão
(`SessionStore`). Um agente do Kiwi é, na prática, um `plugin.json` + arquivos `.md` — o código é
este runtime.

---

## 2. As peças do Kiwi

### 2.1 Agentes (tipo **agent**)

| Agente | Ciclo | Papel |
|---|---|---|
| `assistant` | persistente | a **porta de entrada**: conversa com o dono e delega aos especialistas |
| `planner` | sob demanda | transforma uma tarefa de vários passos num plano (DAG) para o workflow |
| `operator` | sob demanda | usa sites num navegador de verdade (preenche, escolhe, envia arquivo, entra na conta) e para antes de qualquer passo que não se desfaz até o dono dizer sim; guarda uma tarefa como rotina (da sessão, ou gravando o dono numa janela) e conserta a rotina que quebrou |
| `researcher` | sob demanda | pesquisa um assunto e devolve achados estruturados |
| `writer` | sob demanda | escreve artigos e relatórios em Markdown a partir da pesquisa |
| `coder` | sob demanda | gera e revisa código Java de plugins |
| `creator` | sob demanda | cria plugins novos: gera → revisa → instala → sobe |
| `steward` | sob demanda | o **guardião dos objetivos** de longo prazo; trabalha em segundo plano e propõe próximos passos |
| `troubleshooter` | sob demanda | resolve problemas: acha outro caminho quando algo falha ou um plugin cai |

Cada agente mora em `agents/<id>/` com `plugin.json` e seus `.md` (persona, regras, skills);
`agents/team.md` é a parte comum a todos ("como trabalho em time"): só as regras, sem nomes. Quem
está no time vem do catálogo — o runtime monta a seção "The team" com os agentes instalados, cada um
com o **cartão** que ele mesmo escreve no fim da descrição da sua capability. Instalou ou removeu um
agente, o time muda na hora.

### 2.2 Plugins de sistema (tipo **system**)

| Plugin | Papel |
|---|---|
| `telegram` | **canal**: as conversas do Telegram viram sessões `tg-<chat>`; onboarding pelo chat (token do @BotFather no cofre ou no `.env`, link de pareamento de um toque `t.me/<bot>?start=<código>`), status editado na resposta, reações, efeitos, arquivos e voz nos dois sentidos ([README](https://mk8.tools/plugins/telegram)) |
| `discord` | **opcional, fora das receitas** (instala-se a pedido); **canal**: o Kiwi no Discord (DM, menção num canal de servidor ou `/ask`), sessões `dc-<usuário>`; onboarding pelo chat (token no cofre, link de convite, código de pareamento de uso único), status animado que vira a resposta, reações, embeds, enquetes, arquivos e voz nos dois sentidos, segredos num formulário privado do Discord ([README](https://mk8.tools/plugins/discord)) |
| `console` | **canal**: o terminal interativo |
| `context` | dono da **identidade**: Soul, perfil do dono, objetivos, diário e a busca na memória |
| `vault` | o **cofre** de segredos (chaves e senhas nunca vão para o manifesto nem para a LLM); desde a 1.5, `secret.take` lê e apaga — um código de uso único |
| `budget` | limites diários, listas de capabilities permitidas, **aprovações** do dono e combinados |
| `workflow` | executa planos (DAGs) e **rotinas** agendadas |
| `heartbeat` | o **relógio**: acorda o steward para os objetivos ativos, dentro do orçamento |
| `gmail-watch` | o **vigia do Gmail**: uma conexão IMAP IDLE à caixa de entrada avisa o dono (`owner.notify`) na hora em que chega e-mail que importa (padrão: `category:primary` escrito por pessoas), com remetente, assunto, um trecho e o id; horário de silêncio e `mute` seguram os avisos e mandam um resumo depois; sem os segredos, espera calado; controlado pelo chat (`system.gmail.watch.status`, `.mute`, `.config`; [README](https://mk8.tools/plugins/gmail-watch)) |
| `google-calendar` | **opcional, fora das receitas** (instala-se a pedido): o Google Calendar do dono em qualquer conversa: agenda, criar (convidados, Meet, lembretes, recorrência), remarcar, apagar, responder convites, achar horários livres; aviso antes de cada reunião e agenda do dia de manhã; onboarding pelo chat (cliente Google do próprio dono, depois um link de login) ([README]) |
| `triage` | primeira linha para problemas, sem LLM: cada erro vira um **incidente** `#N` |
| `mcp` | liga servidores MCP externos: cada tool deles vira a capability `mcp.<servidor>.<tool>` |
| `plugin-installer` | instala/atualiza plugins com validação, compilação e teste num kernel isolado (confere antes o `requires`); aceita um plugin inteiro numa pasta do workspace (`bundlePath`, p.ex. um pacote do mk8.tools); **remove** um plugin (`tool.plugin.remove`, nunca os marcados `core`) e **confere** um plugin sem instalar (`tool.plugin.check`); um plugin persistente instalado já sobe na hora |
| `dashboard` | o **painel** web (HTTP + SSE) |

### 2.3 Tools (tipo **tool**)

| Tool | Capability | O que faz |
|---|---|---|
| `tool-filesystem` | `tool.filesystem.op`, `tool.workspace.promote` | arquivos: escreve só no workspace (`op:ls` com `details: true` lista arquivos recentes com data e tamanho); agentes escrevem no seu scratch até o dono aprovar |
| `tool-browser` | `tool.browser.fetch`, `tool.browser.session`, `tool.browser.commit`, `tool.browser.sites`, `tool.browser.login`, `tool.browser.routine`, `tool.browser.replay`, `tool.browser.watch` | busca páginas e arquivos públicos da internet; `op:read` abre a página num navegador de verdade (Edge/Chrome) e devolve Markdown; `op:download` aceita `preview: true` para dados intermediários ; desde a 2.0 também age: uma sessão por página com os elementos numerados, só nos sites que o dono permitiu; o passo que não se desfaz é preparado (resumo + captura) e só um workflow o executa (`tool.browser.commit`), depois do sim do dono; login por janela visível ou pela senha do cofre (`WEB_LOGIN_*`), nunca vista pelo modelo; desde a 2.1, rotinas web repetidas sem LLM (`tool.browser.replay`, só por workflow; um passo quebrado para e avisa o dono) e vigias de página (`tool.browser.watch`: mudou, contém, abaixo de, acima de — avisa uma vez); persistente, o navegador fecha quando ocioso; desde a 2.2 numera iframes e o que só o cursor de mão mostra clicável, desenha os números (ou uma régua) na captura para a visão, age por ponto `{x, y}` (um ponto sem nome só por prepare) e digita o código que o site mandou (`login op:code`: o dono responde na conversa, o código vai ao cofre e é usado uma vez) |
| `tool-search` | `tool.search.query` | busca na web, imagens e notícias (Brave) |
| `rss-news-tool` | `tool.rss.fetch` | notícias via RSS/Atom |
| `tool-weather` | `tool.weather.get` | previsão do tempo (Open-Meteo) |
| `tool-datetime` | `tool.datetime.now` | data e hora em qualquer fuso |
| `email-sender-tool` | `tool.email.send` | envia um e-mail por SMTP; conta e senha vêm do cofre |
| `mk8-registry` | `tool.registry.search`, `.inspect`, `.fetch`, `.publish` | o repositório público de plugins [mk8.tools](https://mk8.tools): busca (palavras-chave em inglês), detalhes (autor, verificado, versões, segredos) e download de uma versão exata com SHA-256 conferido, descompactado com segurança em `workspace/registry/`; o `fetch` resolve o `requires` (baixa e confere também as dependências que estão no mk8.tools e monta um workflow só, dependências primeiro; o que é da aplicação aparece em `missing`); `search {installed: true}` lista os plugins instalados com a situação de cada um (publicado, atualização disponível, alterado aqui, não publicado); `publish` empacota, confere e — só com o sim do dono e o token `MK8_TOOLS_TOKEN` — publica um plugin daqui. Não instala nada: a resposta diz como pedir o sim do dono e passar o `bundlePath` ao instalador ([README](https://mk8.tools/plugins/mk8-registry)) |
| `gmail` | `tool.gmail.search`, `.read`, `.send`, `.reply`, `.forward`, `.organize`, `.labels`, `.attachments`, `.digest`, `.unsubscribe` | o Gmail do dono por IMAP (extensões X-GM: busca com a sintaxe do Gmail, labels, threads) + SMTP; rascunhos, resposta na thread, encaminhar com anexos, organizar em lote (nunca apaga de vez), anexos salvos no workspace, resumo da caixa, descadastro one-click; usa a mesma conta e senha de app do `email-sender-tool` (código comum em `helpers/Gmail.java`, também usado pelo `gmail-watch`; [README](https://mk8.tools/plugins/gmail)) |
| `crypto-quote-tool` | `tool.crypto.quote` | cotação de criptomoedas |
| `tool-render` | `tool.render` | SVG, HTML, Markdown, Mermaid e Vega-Lite → PNG ou PDF no workspace, num navegador local sem rede; `preview` grava sem enviar ao dono; o steward grava no seu scratch |
| `tool-audio` | `tool.audio.transcribe`, `tool.audio.speak` | fala → texto de um áudio do workspace (ogg/opus, mp3, wav, m4a, flac, webm; até 25 MB; `openai/whisper-large-v3-turbo`) e texto → MP3 falado (`microsoft/mai-voice-2.1-flash`, voz do idioma); via OpenRouter, com a mesma `OPENROUTER_API_KEY`; o canal usa para as mensagens de voz |
| `tool-compute` | `tool.compute` | roda um programa Java curto escrito pelo agente: números exatos e dados grandes lidos de arquivo, só o resultado volta; sem rede nem arquivos além das entradas; bibliotecas só de uma lista fixa; runs guardados 7 dias em `logs/compute/` |

### 2.4 Papéis próprios do Kiwi (dentro dos tipos do MK8)

O Kiwi cria **papéis** sem criar tipos novos — são convenções, não peças novas do motor:

| Papel | É, no MK8 | O que o define |
|---|---|---|
| **Canal** | plugin de sistema | segue o contrato do helper `Channel` (sessões, allow-list, segredos, avisos ao dono) |
| **Agente de conversa** | agente | persistente, fala com o dono (o `assistant`) |
| **Especialista** | agente | sob demanda, chamado como tool por outro agente (`planner`, `researcher`…) |
| **Agente de fundo** | agente | acordado pelo relógio, propõe e não executa sozinho (o `steward`) |
| **Tool externa** | capability | vem de um servidor MCP pela ponte `mcp` |

---

## 3. Helpers (`helpers/`) — código comum

Não são plugins: são arquivos Java incluídos (`//SOURCES`) por quem precisa, para ninguém repetir
a mesma lógica nem conhecer as convenções dos outros.

| Helper | Quem usa | O que resolve |
|---|---|---|
| `Channel` | canais (telegram, console) | o contrato de canal: sessões, allow-list, captura de segredos, comandos, avisos ao dono, mensagens de voz (transcritas no idioma do usuário; enquanto ele fala por voz, a resposta também vem falada) |
| `KernelClient` | quem precisa de uma pergunta/resposta avulsa ao kernel | abre uma conexão curta, invoca uma capability e espera a resposta |
| `SecretClient` | tools que usam chaves | lê um segredo do cofre (por cima do `KernelClient`) |
| `Workspace` | plugins que produzem arquivos | onde fica o workspace e o caminho para entregar arquivos ao dono |
| `Net` | tools que buscam URLs | HTTP de saída com proteção (só internet pública, nada de localhost/rede interna) |

---

## 4. Dados — o que é informação, e quem é o dono

Cada dado tem **um dono** (o único que escreve); os demais leem pelo dono ou por um helper. Os
caminhos abaixo são relativos a `projects/Kiwi/`; as variáveis `MK8_*` mudam o lugar (por exemplo,
numa instância de teste).

Como cada dado se protege de gravações simultâneas (trava, versão, gravação atômica) e as lacunas
conhecidas estão em [concorrencia.md](concorrencia.md).

| Dado | Onde | Dono | O que é | Como trava ([concorrência](concorrencia.md)) |
|---|---|---|---|---|
| Identidade | `mind/` (`MK8_MIND_DIR`) | `context` | `Soul.md` (quem o Kiwi é), `User.md` (perfil do dono), `goals/<Pasta>.md` (objetivos), `Journal.md` (diário), `Lessons.md` (lições da equipe), `memory.db` (índice de busca do diário) | trava no `context` + **versão otimista** nos saves de arquivo inteiro + gravação atômica; `memory.db` em WAL com métodos `synchronized` |
| Arquivos do dono | `workspace/` (`MK8_WORKSPACE_DIR`) | `tool-filesystem` | o que o dono recebe; `workspace/incidentes/` guarda relatórios de bug | gravação atômica + trava por arquivo; **versão opcional** (`read` com `withVersion` → `write` com `version`: recusa se mudou); o browser baixa para um temporário e renomeia |
| Rascunhos dos agentes | `scratch/<agente>/` (`MK8_SCRATCH_DIR`) | `tool-filesystem` | o que um agente escreveu e ainda não foi aprovado para o workspace | o mesmo da tool de arquivos (versão do arquivo que o agente leu); o `promote` com sobrescrita é atômico |
| Segredos | `~/.kiwi/secrets.enc` (`MK8_VAULT_DIR`) | `vault` | chaves e senhas, criptografadas | trava no `vault` + gravação atômica |
| Orçamento e aprovações | `data/budget.json` (`MK8_BUDGET_FILE`) | `budget` | gasto do dia, aprovações e combinados | trava única no `budget` (autorizar e registrar juntos) + gravação atômica |
| Workflows e rotinas | `data/workflows.db` (`MK8_WORKFLOW_DB`) | `workflow` | planos em andamento e rotinas agendadas | trava por workflow + store `synchronized` + SQLite WAL com `busy_timeout` |
| Incidentes | `data/triage.json` (`MK8_TRIAGE_FILE`) | `triage` | incidentes `#N`, nível de aviso, regras aprendidas | métodos `synchronized` no `triage` + temporário e renomear |
| Histórico das conversas | `data/sessions-<agente>.db` (`MK8_SESSIONS_DIR`) | runtime de agentes | o histórico de cada sessão, por agente | uma conexão por agente, métodos `synchronized` |
| Servidores MCP | `data/mcp.json` (`MK8_MCP_CONFIG`) | `mcp` (configuração do dono) | quais servidores externos ligar | só leitura para o Kiwi (o dono edita) |
| Propostas de melhoria | `data/proposals/` | `plugin-installer` | o diff de cada plugin proposto, para o dono ler antes de aprovar | uma pasta por proposta (id único); instalar usa staging/backup com renomear atômico |
| Histórico do terminal | `data/console-history.txt` | `console` | os comandos digitados no console | um processo só (o console) |
| Logs | `logs/` (`MK8_LOGS_DIR`) | kernel | `system.log` (interceptor de Log) e `<plugin>.log`, a saída de cada processo (interceptor de Plugin) | anexados pelo sistema operacional (saída de cada processo) e pelo interceptor de Log |
| Ambiente | `.env` | o dono | variáveis como as chaves de LLM e o token do Telegram | só leitura (o dono edita) |

---

## 5. Inicialização e ferramentas de desenvolvimento

| Arquivo | Papel |
|---|---|
| `launcher/Boot.java` (plataforma) | o único mecanismo de partida: sobe o kernel com os interceptors e os plugins persistentes (os sob demanda sobem quando chamados) |
| `Start.java` | partida interativa: o `Boot` + o console |
| `dev/` | ferramentas de desenvolvimento: `Dev` (conversar/invocar sem console), `Stop`, `Health`, `TeamReport`, `InspectSchemas` |

---

## 6. Onde encaixar algo novo sem estragar a estrutura

| A coisa nova… | Vira | Exemplo |
|---|---|---|
| **faz algo** com LLM (conversa, decide, escreve) | um **agente** (`agents/<id>/`: `plugin.json` + `.md`) | o `troubleshooter` |
| **faz algo** sem LLM e é infraestrutura | um **plugin de sistema** | a `triage` |
| **faz uma ação** concreta e pontual | uma **tool** | `tool-weather` |
| é **informação** | um **dado** com **um dono** (um plugin que já cuida do assunto) e, se outros precisam ler, um **helper** de leitura | o registro de pessoas planejado no `family-design.md`: `data/users.json`, dono `context`, lido pelo helper `People` |
| é **código repetido** entre plugins | um **helper** | `SecretClient` |
| é uma regra **genérica** do barramento, que vale para qualquer distribuição | o **kernel** (raro, e nunca com conceitos do Kiwi) | a idempotência |

Regras que mantêm o desenho:

1. **O motor não conhece o domínio.** "E-mail", "objetivo", "pessoa" nunca entram no kernel.
2. **Um dono por dado.** Um só escreve; os outros leem pelo dono ou por um helper.
3. **Papel antes de tipo.** Precisa de algo diferente? Primeiro veja se é um papel novo dentro de um
   tipo existente (como "canal"), não um tipo novo.
4. **Declarar no manifesto.** O kernel lê o `plugin.json` e ignora campos que não conhece; o Kiwi
   pode acrescentar campos seus sem mudar o motor.
