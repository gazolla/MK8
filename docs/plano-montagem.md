# Plano: montar um Kiwi a partir do mk8.tools

Branch: `feat/montagem`, a partir da `main` (`32bf06d`, rotas desacopladas).

## 0. Objetivo e decisões

Hoje um Kiwi só nasce clonando o repositório: `projects/Kiwi` faz parte do MK8, e o instalador do
site (`install.ps1` / `install.sh`) copia tudo. O objetivo é separar a **plataforma** do **app**:

```
jbang mk8 new kiwi meu-kiwi      →  MK8/projects/meu-kiwi/   (pronto para jbang ... Start)
```

As decisões do dono (2026-12-12):

| # | Decisão |
|---|---|
| D1 | O Kiwi atual de `projects/Kiwi` é de teste: nada dele precisa ser mantido. |
| D2 | Os plugins moram no **mk8.tools**, a fonte única, aberta para a comunidade publicar outros. |
| D3 | O mk8.tools ganha um **cadastro de receitas**: cada receita gera um Kiwi customizado. |
| D4 | `jbang mk8 new <receita> <nome>` cria uma **instância**. Alterar um plugin numa instância nunca atualiza o original no mk8.tools; guardar a alteração gera um **plugin novo, de um criador novo**. |
| D5 | Toda instância tem `mind/`, `data/`, `workspace/` e `logs/`. |
| D6 | Os testes de integração referenciam receitas. |
| D7 | Em toda instância os plugins ficam em `agents/`, `system/` e `tools/`. |
| D8 | Uma receita gera tudo em `MK8/projects/<nome>`, com o nome que o usuário escolher. |
| D9 | `Boot`, `Start`, `Onboard`, `Stop` (e as ferramentas de `dev/`) vão para a plataforma. |

A analogia é o Spring Boot: o MK8 é o framework, o mk8.tools é o repositório de pacotes e o
cadastro de receitas faz o papel do start.spring.io. Onde a analogia quebra: o Spring monta tudo
antes de rodar; o MK8 instala código-fonte com o app rodando, e o app evolui sozinho (o creator).

## 1. Inventário (2026-12-12)

**Plataforma (fica no MK8):** `kernel/`, `agent/`, `helpers/BootHelper.java`. Nenhum deles depende
do Kiwi: só dois comentários citam `projects/Kiwi`.

**Hoje dentro de `projects/Kiwi`, mas são da plataforma:**

| Arquivo | O que faz | Acoplamento ao Kiwi |
|---|---|---|
| `Boot.java` | descobre o que iniciar lendo os blocos `launch`; cria `logs/`, `data/`, `workspace/` | supõe a pasta `projects/Kiwi` |
| `Start.java` | inicia com o Console | chama o Boot |
| `Onboard.java` | lê `llm`, `envFrom` e `secrets` de todos os `plugin.json`; grava o `.env` | grava em `projects/Kiwi/.env` |
| `dev/Stop.java`, `Dev.java`, `Health.java`, `DevClient.java`, `TeamReport.java`, `InspectSchemas.java` | parar, subir sem console, saúde, cliente de teste, indicadores | `projects/Kiwi` fixo |
| `helpers/` (10 arquivos) | código comum dos plugins | os pacotes do mk8.tools já levam uma cópia (o empacotamento reescreve os `//SOURCES`) |

**Plugins: 36** (8 em `agents/`, 14 em `system/`, 14 em `tools/`).

| Grupo | Plugins | No mk8.tools |
|---|---|---|
| Core (`core: true`) | system: vault, workflow, plugin-installer, context, budget, heartbeat, triage, console · tools: filesystem, datetime, mk8-registry · agents: assistant | só mk8-registry |
| Agentes | researcher, writer, planner, coder, creator, steward, troubleshooter | todos |
| Canais | telegram, discord, gmail, gmail-watch | todos |
| Tools | browser, search, render, compute, audio, weather, crypto-quote, rss-news | todos |
| Não publicados, não core | dashboard, mcp, google-calendar, email-sender-tool | não |
| Do Kiwi de teste | conversor-km-milhas | não entra |

**A regra de profundidade.** 172 linhas `//SOURCES ../../../../kernel/…` supõem o plugin em
`MK8/projects/<app>/<grupo>/<id>/`. As decisões D7 e D8 mantêm essa profundidade, então os pacotes
funcionam sem reescrita.

**Testes: 25 arquivos.** 23 apontam para `projects/Kiwi` (só `KernelTests` e `Smoke` não).

## 2. A receita

Uma receita é **declarativa (JSON), nunca um script**. (As versões do exemplo abaixo são ilustrativas: o core ainda não está publicado.) Quem executa é sempre o mesmo gerador da
plataforma. Uma receita da comunidade não roda código no computador de ninguém: o pior que ela pode
fazer é pedir plugins, e cada plugin já passa pelas verificações do mk8.tools e do instalador.

```json
{
  "recipe": "kiwi",
  "version": "1.0.0",
  "description": "Assistente pessoal com time de agentes, Telegram e objetivos de longo prazo.",
  "platform": ">=1.0.0",
  "plugins": [
    "vault@1.0.0", "plugin-installer@1.1.0", "mk8-registry@1.2.0",
    "workflow@1.0.0", "context@1.0.0", "budget@1.0.0", "heartbeat@1.0.0", "triage@1.1.0", "console@1.0.0",
    "filesystem@1.0.0", "datetime@1.0.0",
    "assistant@1.2.0", "researcher@1.2.0", "writer@1.2.0", "planner@1.2.0", "coder@1.2.0",
    "creator@1.2.0", "steward@1.2.0", "troubleshooter@1.1.0",
    "telegram@1.0.0", "tool-search@1.0.0", "tool-browser@1.0.0", "tool-render@1.0.0"
  ],
  "frontDoor": "assistant",
  "onboard": ["OPENROUTER_API_KEY"]
}
```

- **A pasta vem do tipo.** Um plugin `agent` vai para `agents/`, `system` para `system/` e `tool`
  para `tools/`. A receita não escolhe pasta.
- **Dependências.** As `requires` de cada plugin são resolvidas pelo mesmo código do mk8-registry
  1.2.0. A receita lista o que o usuário escolheu; o resto vem junto.
- **Versões fixas.** `id@versão` sempre. Uma receita nova sai com versão nova.
- **Proibido numa receita:** valores de segredo, caminhos fora de `projects/<nome>`, URLs de
  download (os pacotes vêm só do mk8.tools).
- **`frontDoor`:** qual agente fala com o dono (`teamInPrompt: "full"`). Uma receita sem porta de
  entrada é válida (um app só de rotinas, por exemplo).
- **Mais tarde (M9):** ajustes por plugin (`overrides`), por exemplo outra persona para o mesmo agente.

## 3. A instância

```
MK8/projects/<nome>/
  app.json        ← escrito pelo gerador: receita, plataforma, a origem de cada plugin
  agents/  system/  tools/
  mind/  data/  workspace/  logs/
  .env            ← escrito pelo Onboard (nunca no git)
```

**Quem cria cada pasta:**

| Pasta | Hoje | Depois |
|---|---|---|
| `agents/`, `system/`, `tools/` | o repositório | o gerador |
| `logs/` | `Boot` + `LogInterceptor` do kernel | o gerador; o Boot cria se faltar |
| `data/`, `workspace/` | `Boot` | o gerador; o Boot cria se faltar |
| `mind/` | o `context`, na primeira gravação | o gerador cria a pasta vazia; o conteúdo (Soul, User) vem da configuração inicial pelo chat, como hoje |

**`app.json` (a origem de cada plugin):**

```json
{
  "name": "meu-kiwi",
  "recipe": "kiwi@1.0.0",
  "platform": "1.0.0",
  "created": "2026-12-12T20:00:00",
  "plugins": {
    "researcher": { "version": "1.2.0", "author": "gazolla", "sha256": "3709ca…", "origin": "mk8.tools" },
    "conversor-km-milhas": { "version": "1.0.0", "origin": "local" }
  }
}
```

`origin: local` é um plugin criado na instância (pelo creator, por exemplo). O hash permite saber se
um plugin baixado foi alterado.

## 4. O gerador: `jbang mk8 new <receita> <nome>`

Mora na raiz do MK8 (`mk8.java`). Passos:

1. **Validar:** `<nome>` no formato `^[a-z0-9][a-z0-9-]{1,48}$`; `projects/<nome>` não existe;
   versão da plataforma atende `platform` da receita.
2. **Buscar a receita** no mk8.tools (ou um arquivo local, `--recipe-file`, para desenvolver receitas).
3. **Resolver** as dependências (código do mk8-registry) e conferir `requires.platform` de cada plugin.
4. **Baixar** os pacotes, conferindo o sha256, para um cache (`~/.mk8/cache/<id>-<versão>.zip`).
5. **Montar** numa pasta temporária `projects/.<nome>-tmp`: o esqueleto de pastas, cada plugin na
   pasta do seu tipo, o `app.json`.
6. **Verificar:** cada plugin compila; os casos de `regression.json` de cada um passam (como o
   instalador já faz).
7. **Ativar:** renomear para `projects/<nome>` (tudo ou nada: uma falha não deixa meia instância).
8. **Configurar:** oferecer o Onboard para o que a receita pede em `onboard` e os segredos dos plugins.
9. **Dizer como iniciar:** `jbang mk8 start <nome>`.

Outros comandos: `mk8 start|stop|dev|health <nome>`, `mk8 list` (as instâncias), `mk8 recipes`
(busca no cadastro). Os atuais `Start`, `Stop`, `Dev` e `Health` viram esses comandos.

## 5. Derivados: alterar não é atualizar

O mk8.tools já recusa publicar um id de outro criador (`PluginService`: "is owned by another
creator"). O lado local completa a regra:

- **Um plugin baixado e alterado** (o hash não bate com o `app.json`) só se publica com **id novo e
  o publicador como criador**. O pacote registra `derivedFrom: "researcher@1.2.0"`, e a página do
  mk8.tools mostra isso.
- **Vale também para o autor original.** Uma instância nunca publica uma versão nova do plugin
  baixado, nem do próprio autor. A versão oficial nova sai de um **fluxo de autor** (abaixo).
- **Um plugin `origin: local`** (criado na instância) pode ser publicado com o id dele, como hoje.
- **Onde se aplica:** na capacidade `publish` do mk8-registry (recusa e sugere o id novo) e no
  mk8.tools (o campo `derivedFrom` e a recusa de um id existente de outro criador, que já existe).

**Fluxo de autor (questão aberta, Q1).** Para o dono de um plugin publicar uma versão nova:
`jbang mk8 author <id>` baixa o código-fonte numa pasta de trabalho do autor
(`~/.mk8/author/<id>/`), fora de qualquer instância; ele edita, testa contra uma instância de teste
e publica. Nada de uma instância em uso chega ao mk8.tools como atualização.

## 6. Testes

| Nível | O que testa | Onde fica | Precisa de receita |
|---|---|---|---|
| Plataforma | kernel, runtime `agent/`, gerador, launcher | `MK8/tests/` | não (o gerador usa uma receita de teste local) |
| Plugin | o código de cada plugin (triagem, workflow, installer…) | dentro do pacote (`regression.json`, e um `tests/` do pacote) | não |
| Integração | Smoke, RoutingEval, testes de agentes, segurança | `MK8/tests/` | sim: `--recipe kiwi` monta numa pasta temporária em `projects/` e testa sobre ela |

- O teste de integração **é** o teste de montagem: se a receita `kiwi` não monta, nada roda.
- Os testes de plugins que hoje estão em `MK8/tests/` (`TriageTests`, `WorkflowTests`,
  `InstallerTests`, `BudgetTests`…) vão para dentro dos pacotes; o instalador e o gerador os rodam.
- O cache de pacotes deixa os testes rodarem sem rede depois da primeira vez.

## 7. Fases

Até a M8, o `projects/Kiwi` atual continua funcionando como hoje: nada quebra no meio do caminho.

| Fase | Escopo | Pronto quando |
|---|---|---|
| M1 | **Formato e versões.** Esquema da receita e do `app.json`; versão da plataforma (`VERSION` + tags `v1.0.0` no GitHub); `requires.platform` no `plugin.json`, verificado pelo instalador | um plugin que pede uma plataforma mais nova é recusado com mensagem clara |
| M2 | **Plataforma.** `Boot`, `Start`, `Onboard`, `Stop` e `dev/` para o MK8, recebendo a pasta do app (`mk8.java start <nome>`); `projects/Kiwi` passa a usá-los | o Kiwi atual sobe, para e passa no Smoke pelos comandos novos |
| M3 | **Core publicado.** Os 12 plugins core no mk8.tools (com `core`, `requires` e `requires.platform`); os testes de plugin dentro dos pacotes. Também dashboard, mcp e google-calendar, se o dono quiser (Q2) | `mk8-registry fetch` monta o core inteiro num app vazio |
| M4 | **Gerador.** `jbang mk8 new <receita> <nome>`: esqueleto, origem no `app.json`, cache, verificação, ativação tudo-ou-nada, Onboard | `mk8 new kiwi teste` a partir de uma receita local gera um Kiwi que sobe e responde |
| M5 | **Testes sobre receitas.** Smoke, RoutingEval e testes de agentes com `--recipe` | RoutingEval com `--recipe kiwi` ≥ 27/28, como hoje |
| M6 | **Cadastro de receitas e derivados no mk8.tools.** Tipo receita (envio, validação, API, página, busca); `derivedFrom`; `publish` do mk8-registry recusando alterado sem id novo | `mk8 new kiwi` busca a receita no site; publicar um plugin baixado e alterado sem id novo é recusado |
| M7 | **Instalador do site.** `install.ps1` / `install.sh` clonam a última versão marcada do MK8 e rodam `mk8 new kiwi`; o comando `kiwi` inicia a instância | uma máquina limpa chega a um Kiwi rodando com um comando |
| M8 | **Corte.** Apagar `projects/Kiwi` do git; `projects/*` (menos as demos) no `.gitignore`; docs e testes apontando para receitas | o repositório não tem Kiwi; `mk8 new kiwi kiwi` recria um igual |
| M9 | **Variações.** Primeiras receitas além do `kiwi` (ex.: só pesquisa e escrita; atendimento por Telegram) e `overrides` | duas receitas no cadastro, cada uma com seu RoutingEval |

**Regra do branch:** uma fase por commit, testes completos antes de cada um; cada push no mk8-tools
(que publica no Railway) e cada publicação no mk8.tools só com o sim do dono.

## 8. Riscos

| Risco | Efeito | Mitigação |
|---|---|---|
| mk8.tools fora do ar | ninguém monta um Kiwi | cache local; `--offline` monta a partir do cache |
| Plugin publicado quebra uma receita | receitas param de montar | versões fixas na receita; a verificação do passo 6 do gerador; nunca apagar uma versão publicada |
| Receita maliciosa | pede um plugin malicioso | receita é JSON; plugins passam pela validação do mk8.tools e pelos testes do instalador; o gerador mostra a lista e o autor de cada plugin antes de baixar |
| Plataforma e plugins fora de sintonia | o agente 1.2.0 num runtime antigo perde a tabela de rotas | `requires.platform` (M1) |
| Testes de plugin saem do MK8 | regressões passam despercebidas | o gerador e o instalador rodam os testes do pacote; a integração roda sobre a receita |
| Desenvolver um plugin fica mais lento (editar → publicar) | atrito para o dono | fluxo de autor com pasta de trabalho e instância de teste (Q1) |
| `projects/Agents` e as demos dependem do layout atual | quebram na M2 ou M8 | as demos ficam no repositório (são da plataforma); `projects/Agents` é avaliado na M2 |

## 9. Questões abertas

- **Q1 — Fluxo de autor.** Pasta de trabalho fora das instâncias (`mk8 author <id>`) ou outro modelo?
- **Q2 — Publicar dashboard, mcp e google-calendar.** O google-calendar espera a decisão do
  cliente OAuth oficial.
- **Q3 — `projects/Agents`.** É uma demo da plataforma ou outro app que vira receita?
- **Q4 — Onde fica a receita `kiwi` oficial.** Só no mk8.tools, ou também um arquivo no MK8 para os
  testes da plataforma (recomendado: os dois, o arquivo sendo só a cópia de teste).
