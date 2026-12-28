# Mapa de Capacidades do Kiwi

[English](../en/CAPABILITY_MAP.md) · Português

O Kiwi de referência é a receita `kiwi` 1.1.22: 37 plugins, 9 deles agentes. Este manual mostra como as
capacidades se juntam para atender um pedido: quais participam, em que ordem são chamadas e o que chega
ao dono. Os pedidos prontos para copiar estão nos [Exemplos de Pedidos](PROMPTS.md); os comandos, no
[Manual de Comandos](COMMANDS.md).

**Como ler as sequências.** `→` quer dizer "depois"; `+` quer dizer "ao mesmo tempo ou em qualquer
ordem"; `[ ]` marca um passo que só acontece quando é preciso. Quem decide é um modelo, guiado pelas
fichas dos agentes: a sequência é a esperada, não um roteiro fixo. A do [artigo](#1-artigo-ou-relatório)
foi conferida no registro de uma execução real; as outras vêm das fichas, dos textos dos agentes e do
código dos plugins.

## O começo é sempre o mesmo

1. A mensagem chega por um canal (Console ou Telegram) ao `assistant` (`chat.respond`).
2. Ele lê a memória e as lições do time: `context.load`.
3. Ele escolhe um caminho:

| Caminho | Quando | O que ele faz |
|---|---|---|
| Conversa | opinião, explicação sem fato novo | responde, sem ferramenta |
| Fato rápido | uma ferramenta responde sozinha | chama essa ferramenta |
| Caminho do plugin | lembrete, rotina | faz o que a descrição da ferramenta manda |
| Proposta | "aplique a proposta p-…" | aplica ou desfaz; a mensagem do dono é a aprovação |
| Time | o trabalho é de um colega | chama o colega pela ficha dele |
| Outro caminho | nada serve, ou algo deu erro | chama o `troubleshooter` com o erro completo |

**Trabalho em segundo plano.** Pesquisa, escrita, criação de plugins e solução de problemas demoram.
Nesses casos o assistant não espera: `system.workflow.submit` → `budget.authorize` → o agente trabalha →
o resultado volta como uma mensagem nova → o assistant responde. A conversa fica livre enquanto isso.

## Os contextos num relance

| Contexto | Quem conduz | Capacidades centrais |
|---|---|---|
| [1. Artigo ou relatório](#1-artigo-ou-relatório) | assistant → researcher → writer | `agent.research`, `agent.write`, `tool.render` |
| [2. Pesquisa com fontes](#2-pesquisa-com-fontes) | researcher | `tool.search.query`, `tool.browser.fetch` |
| [3. Fato rápido](#3-fato-rápido) | assistant | `tool.weather.get`, `tool.datetime.now`, `tool.crypto.quote` |
| [4. Números, gráficos e diagramas](#4-números-gráficos-e-diagramas) | researcher + assistant | `tool.compute`, `tool.render` |
| [5. Várias etapas de uma vez](#5-várias-etapas-de-uma-vez) | planner | `agent.plan`, `system.workflow.submit` |
| [6. Lembretes e rotinas](#6-lembretes-e-rotinas) | assistant | `system.workflow.routine.save` |
| [7. E-mail](#7-e-mail) | assistant | `tool.gmail.*`, `system.gmail.watch.*` |
| [8. Voz](#8-voz) | canal | `tool.audio.transcribe`, `tool.audio.speak` |
| [9. Fotos, arquivos e listas](#9-fotos-arquivos-e-listas) | assistant | `tool.vision.*`, `tool.filesystem.op`, `lists.*` |
| [10. Fazer algo num site](#10-fazer-algo-num-site) | operator | `tool.browser.session`, `tool.browser.commit` |
| [11. Vigiar uma página](#11-vigiar-uma-página) | assistant | `tool.browser.watch` |
| [12. Objetivo de longo prazo](#12-objetivo-de-longo-prazo) | steward | `context.goal.status`, `budget.approval.request` |
| [13. Criar ou mudar um plugin](#13-criar-ou-mudar-um-plugin) | creator → coder | `agent.code.generate`, `tool.plugin.install` |
| [14. Instalar do registro](#14-instalar-do-registro) | assistant | `tool.registry.search`, `tool.plugin.install` |
| [15. Chaves e contas](#15-chaves-e-contas) | assistant + canal | `secret.request` |
| [16. Problemas e saúde](#16-problemas-e-saúde) | troubleshooter | `system.health`, `system.logs.tail` |

## 1. Artigo ou relatório

**Pedido:** "Escreva um artigo sobre IA generativa, com fontes, em PDF."

**Quem faz o quê.** O `writer` não pesquisa: recebe os achados prontos. Por isso o `researcher` vem antes.

| Passo | Quem | Capacidade | Para quê |
|---|---|---|---|
| 1 | assistant | `context.load` | memória e lições |
| 2 | assistant | `tool.filesystem.op` (`ls`) | já existe um artigo recente igual? |
| 3 | assistant | `system.workflow.submit` → `agent.research` | pesquisa em segundo plano |
| 4 | researcher | `context.load` | lições sobre o tema |
| 5 | researcher | `tool.search.query` (uma ou mais vezes) | achar as fontes |
| 6 | researcher | `tool.browser.fetch` (`read`) + [`tool.datetime.now`] + [`tool.rss.fetch`] | ler as melhores páginas |
| 7 | assistant | recebe os achados | nova mensagem na conversa |
| 8 | assistant | `system.workflow.submit` → `agent.write` | escrita em segundo plano, com os achados |
| 9 | writer | `tool.filesystem.op` (`read`) | ler o modelo de documento |
| 10 | writer | `tool.filesystem.op` (`write`, [`append`]) | gravar o texto |
| 11 | writer | [`tool.render`], [`tool.compute`], [`agent.research`] | figura, conta ou um fato que faltou |
| 12 | assistant | `tool.filesystem.op` (`touch`) | entregar o arquivo |
| 13 | canal | `tool.render` | gerar o PDF e enviar |

**O dono recebe** o arquivo no workspace e no canal, com uma linha de resumo.

**Conferido em uma execução real** (Kiwi no Telegram, 2026-12-27): do pedido à entrega, menos de dois
minutos. Naquela vez, a pesquisa foi dividida em duas e nenhum passo opcional da linha 11 foi usado.

**Se faltar algo**, o documento sai com uma parte "Missing:" e o assistant diz numa linha o que faltou.

## 2. Pesquisa com fontes

**Pedido:** "O que mudou no Java 26?"

**Sequência:** `agent.research` → `context.load` → `tool.search.query` → `tool.browser.fetch` (`read`) em
duas ou três páginas → [`tool.rss.fetch`] para notícias → [`tool.browser.fetch` (`download`) →
`tool.compute`] quando há dados para calcular.

**O dono recebe** a resposta com as fontes. O researcher não escreve documentos nem chama colegas.

## 3. Fato rápido

**Pedido:** "Vai chover amanhã em Curitiba?"

| Assunto | Capacidade |
|---|---|
| tempo, até 16 dias à frente | `tool.weather.get` |
| data e hora | `tool.datetime.now` |
| preço de criptomoeda | `tool.crypto.quote` |
| conta exata | `tool.compute` |

**Sequência:** uma chamada e a resposta, sem colega.

## 4. Números, gráficos e diagramas

**Pedido:** "Gere um gráfico do bitcoin nos últimos 30 dias, com a variação exata."

**Sequência:** `agent.research` → `tool.browser.fetch` (`download`) guarda a série num arquivo →
`tool.compute` calcula → `tool.render` desenha → o canal entrega a imagem.

Só o resultado entra na conversa: os dados ficam no arquivo. Um diagrama pedido em palavras vai direto a
`tool.render`.

## 5. Várias etapas de uma vez

**Pedido:** "Pesquise Lisboa, Porto e Madri em paralelo e escreva um comparativo."

**Sequência:** `agent.plan` devolve o plano → `system.workflow.submit` com o plano sem mudanças →
três `agent.research` ao mesmo tempo → `agent.write` com os três resultados → o assistant resume.

**Diferença para o artigo:** no contexto 1, o assistant liga a pesquisa à escrita passo a passo. Aqui o
plano inteiro é montado antes, e o motor de workflow passa o resultado de uma tarefa à outra
(`{{T1.output.result}}`). O planner só entra quando há partes independentes ou o dono pede "em
paralelo". Acompanhe com `system.workflow.status`; interrompa com `system.workflow.cancel`.

## 6. Lembretes e rotinas

**Pedido:** "Me lembre amanhã às 8h de ligar para o banco." / "Todo dia às 7h, mande a previsão."

| Tipo | Sequência |
|---|---|
| Lembrete | [`tool.datetime.now`] → `system.workflow.routine.save` com `onceAt`; some depois de rodar |
| Rotina | `system.workflow.routine.save` com `at` ou `everyHours` → [`system.workflow.routine.run`] para testar |
| Ver e apagar | `system.workflow.routine.list` · `system.workflow.routine.delete` |

A rotina roda sem modelo no agendamento, por isso não gasta com ele (a não ser que uma etapa seja um
agente). Três falhas seguidas a suspendem; salvar de novo a retoma.

## 7. E-mail

**Pedido:** "Como está meu e-mail?" / "Responda ao João que aceito."

| Objetivo | Sequência |
|---|---|
| Resumo | `tool.gmail.digest` |
| Achar e ler | `tool.gmail.search` → `tool.gmail.read` → [`tool.gmail.attachments`] |
| Responder | `tool.gmail.search` → `tool.gmail.read` → `tool.gmail.reply` com `draft` → o dono confirma → envio |
| Escrever ou encaminhar | `tool.gmail.send` · `tool.gmail.forward` |
| Arrumar | `tool.gmail.labels` · `tool.gmail.organize` · `tool.gmail.unsubscribe` |
| Ser avisado | `system.gmail.watch.status` · `system.gmail.watch.config` · `system.gmail.watch.mute` |
| Sem Gmail | `tool.email.send` (um destinatário por vez) |

Enviar não tem volta: sem texto e destinatário já aprovados pelo dono, o caminho é o rascunho.

## 8. Voz

**Pedido:** uma mensagem de voz no Telegram.

**Sequência:** o canal chama `tool.audio.transcribe` → a conversa segue como se fosse digitada → o canal
responde também em áudio. Para um áudio pedido em texto ("leia em voz alta…"), o assistant chama
`tool.audio.speak`.

## 9. Fotos, arquivos e listas

**Pedido:** a foto de uma nota fiscal com "quanto deu?", ou "ponha leite na lista de compras".

| Objetivo | Sequência |
|---|---|
| Entender uma foto | `tool.vision.describe` |
| Tirar dados de imagens | `tool.vision.extract` → [`tool.compute`] |
| Da foto para a lista | `tool.vision.describe` → `lists.add` |
| Listas | `lists.show` · `lists.find` · `lists.done` · `lists.remove` |
| Arquivos | `tool.filesystem.op` com `ls`, `read`, `write`, `append`, `delete` |

## 10. Fazer algo num site

**Pedido:** "Preencha o formulário de inscrição no site X com estes dados."

1. O dono libera o site uma vez ("pode agir no X"): `tool.browser.sites`.
2. `agent.operate` abre a página e trabalha: `tool.browser.session` (`open`, `type`, `click`…).
3. [`tool.browser.login`] quando o site pede entrada; a senha nunca passa pelo modelo.
4. Antes do passo sem volta, o operator para em `prepare` e responde READY, com resumo e foto da tela.
5. O assistant pergunta "Posso confirmar?".
6. Com o sim: `system.workflow.submit` → `tool.browser.commit`.

**Para repetir depois:** `tool.browser.routine` guarda os passos; `tool.browser.replay` refaz sem modelo,
uma vez ou com hora marcada por `system.workflow.routine.save`.

## 11. Vigiar uma página

**Pedido:** "Me avise quando este produto baixar de 300."

**Sequência:** `tool.browser.watch` (`add`) com o endereço e a condição → verificações periódicas sem
modelo → aviso ao dono quando a condição acontece.

## 12. Objetivo de longo prazo

**Pedido:** "Acompanhe o mercado de baterias até março e me avise do que importa."

**Ao registrar:** `agent.steward` (`set_goal`) → `context.save` → o assistant confirma.

**A cada ciclo, sozinho** (o `heartbeat` chama quando chega a hora):

`agent.steward` (`cycle`) → `context.status` + `context.load` + `budget.status` + `budget.approval.list`
→ um passo que pode ser desfeito, por `system.workflow.submit` → `context.save` → [`owner.inform`].

**Quando o passo não tem volta:** `budget.approval.request` → 🔔 ao dono → `budget.approval.decide` →
`system.workflow.submit` com a aprovação, que vale só para aquele plano exato. `budget.approval.revoke`
cancela um combinado.

**Para encerrar:** `context.goal.status` → `agent.steward` (`close`) → `context.goal.archive`. O material
pronto vai para o dono com `tool.workspace.promote`.

## 13. Criar ou mudar um plugin

**Pedido:** "Crie uma ferramenta que consulte CEP."

**Criar:** `agent.create` → [`agent.research`, se há uma API externa] → `agent.code.generate` →
`agent.code.review` → `tool.plugin.install`. São até três tentativas; o que se aprendeu vai para as
lições com `context.save`.

**Mudar um que já existe:** o mesmo começo, lendo antes a versão atual → `tool.plugin.propose` com a
diferença e os testes → **o dono diz "aplique a proposta p-…"** → `tool.plugin.apply`. Se algo piorar,
`tool.plugin.rollback`. O `evolver` acompanha o resultado: `system.evolver.status`.

## 14. Instalar do registro

**Pedido:** "Tem algum plugin para o Notion?"

**Sequência:** `tool.registry.search` → `tool.registry.inspect` → `tool.registry.fetch` (baixa e confere
o SHA-256, sem instalar) → o dono confirma → `system.workflow.submit` → `tool.plugin.install` →
[`secret.request`]. O que o plugin exige vem junto, com a mesma confirmação.

**Outros:** `tool.plugin.check` compila e testa um plugin sem instalar; `tool.plugin.remove` retira;
`tool.registry.publish` publica um plugin seu, só com confirmação. Servidores MCP externos aparecem em
`system.mcp.status`.

## 15. Chaves e contas

**Pedido:** nenhum: acontece quando uma ferramenta diz que falta uma chave.

**Sequência:** a ferramenta responde que falta a chave → `secret.request` → o canal captura a próxima
mensagem e a apaga da tela quando pode → `secret.set` no cofre → o assistant repete o pedido original.

O valor nunca passa pelo modelo. `secret.connections` mostra as contas ligadas; `secret.forget` desliga
uma. O Telegram se liga com `system.telegram.setup`.

## 16. Problemas e saúde

**Pedido:** "Está tudo bem?" / "Por que a rotina falhou?"

| Objetivo | Sequência |
|---|---|
| Como está o sistema | `system.health` |
| O que houve no incidente | `system.triage.incidents` → [`system.logs.tail`] |
| Algo falhou | `agent.troubleshoot` → lê o erro e o log → tenta outro caminho → responde resolvido, proposta ou "depende do dono" |
| Plugin fora do ar | `system.logs.tail` → `system.triage.restart` (uma vez) → `system.health` |
| Fechar ou ensinar | `system.triage.resolve` · `system.triage.learn` |
| Menos avisos | `system.triage.level` |

## Todas as capacidades, por grupo

🔒 é protegida: numa conversa, só quem a política de acesso permite pode chamá-la. A receita `kiwi` não
traz essa política (a `family` traz), então nela a marca não barra ninguém. ⚙ é de uso interno: não
aparece para todo agente.

| Grupo | Capacidades |
|---|---|
| Agentes | `chat.respond` ⚙, `agent.research`, `agent.write`, `agent.plan`, `agent.operate`, `agent.create`, `agent.code.generate` ⚙, `agent.code.review` ⚙, `agent.steward`, `agent.troubleshoot` |
| Memória e objetivos | `context.status`, `context.load`, `context.save`, `context.search`, `context.goal.status`, `context.goal.archive` |
| Orçamento e aprovações | `budget.authorize` ⚙, `budget.status`, `budget.approval.request`, `budget.approval.list`, `budget.approval.decide` 🔒, `budget.approval.revoke` 🔒, `owner.inform` |
| Workflows e rotinas | `system.workflow.submit`, `system.workflow.status`, `system.workflow.patterns`, `system.workflow.cancel`, `system.workflow.routine.save`, `system.workflow.routine.list`, `system.workflow.routine.run`, `system.workflow.routine.delete` |
| Web | `tool.search.query` ⚙, `tool.rss.fetch`, `tool.browser.fetch` ⚙, `tool.browser.session` ⚙, `tool.browser.commit` 🔒⚙, `tool.browser.sites` 🔒, `tool.browser.login` 🔒, `tool.browser.routine` ⚙, `tool.browser.replay` 🔒⚙, `tool.browser.watch` |
| Consultas | `tool.weather.get`, `tool.datetime.now`, `tool.crypto.quote` |
| Dados e documentos | `tool.compute`, `tool.render`, `tool.filesystem.op`, `tool.workspace.promote` |
| Listas | `lists.add`, `lists.done`, `lists.remove`, `lists.show`, `lists.find` |
| Voz e imagem | `tool.audio.transcribe`, `tool.audio.speak`, `tool.vision.describe`, `tool.vision.extract` |
| E-mail | `tool.gmail.search`, `tool.gmail.read`, `tool.gmail.send`, `tool.gmail.reply`, `tool.gmail.forward`, `tool.gmail.organize`, `tool.gmail.labels`, `tool.gmail.attachments`, `tool.gmail.digest`, `tool.gmail.unsubscribe`, `tool.email.send`, `system.gmail.watch.status`, `system.gmail.watch.mute`, `system.gmail.watch.config` |
| Telegram | `system.telegram.send`, `system.telegram.setup` |
| Segredos | `secret.set` ⚙, `secret.get` ⚙, `secret.take` ⚙, `secret.has` ⚙, `secret.request`, `secret.connections`, `secret.forget` |
| Plugins e registro | `tool.plugin.install` 🔒⚙, `tool.plugin.propose` ⚙, `tool.plugin.apply` 🔒⚙, `tool.plugin.rollback` 🔒⚙, `tool.plugin.proposals`, `tool.plugin.remove` 🔒⚙, `tool.plugin.check` ⚙, `tool.registry.search`, `tool.registry.inspect`, `tool.registry.fetch`, `tool.registry.publish`, `system.mcp.status`, `system.evolver.status` |
| Saúde | `system.health`, `system.logs.tail`, `system.triage.incidents`, `system.triage.level`, `system.triage.learn`, `system.triage.resolve`, `system.triage.restart` |

Para ver as da sua aplicação: `jbang mk8 inspect kiwi`. O kernel acrescenta `system.capability.list`,
`system.plugin.list` e `system.plugin.restart`.

**Fora da receita `kiwi`**, instaláveis pelo registro: Google Calendar, Discord, GitHub, Notion, PDF e
bancos de dados, entre outros. A família tem a receita dela, `family`.
