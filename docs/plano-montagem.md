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
| D4 | `jbang mk8 new <receita> <nome>` cria uma **instância**. Dela se pode publicar um plugin novo (pedindo à instância, à mão ou com outra LLM a partir do manual em `docs/`) e versões novas dos plugins **do próprio autor**. Nunca se altera um plugin de outra autoria: guardar essa alteração gera um **plugin novo, de um criador novo**. |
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
  "frontDoor": "assistant"
}
```

- **A pasta vem do tipo.** Um plugin `agent` vai para `agents/`, `system` para `system/` e `tool`
  para `tools/`. A receita não escolhe pasta.
- **Dependências.** As `requires` de cada plugin são resolvidas pelo mesmo código do mk8-registry
  1.2.0. A receita lista o que o usuário escolheu; o resto vem junto.
- **Versões fixas.** `id@versão` sempre. Uma receita nova sai com versão nova.
- **Proibido numa receita:** valores de segredo, caminhos fora de `projects/<nome>`, URLs de
  download (os pacotes vêm só do mk8.tools).
- **Sem lista de segredos:** as chaves e segredos a pedir vêm de cada `plugin.json` (o Onboard já lê
  `llm`, `envFrom` e `secrets`); repetir isso na receita seria duplicar.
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
8. **Configurar:** oferecer o Onboard (chaves dos modelos e segredos, lidos dos `plugin.json`).
9. **Dizer como iniciar:** `jbang mk8 start <nome>`.

Outros comandos: `mk8 start|stop|dev|health <nome>`, `mk8 list` (as instâncias), `mk8 recipes`
(busca no cadastro). Os atuais `Start`, `Stop`, `Dev` e `Health` viram esses comandos.

## 5. Autoria: quem publica o quê

O mk8.tools já recusa publicar um id de outro criador (`PluginService`: "is owned by another
creator"). As regras, de qualquer instância:

| Caso | Pode publicar? | Como |
|---|---|---|
| Plugin novo, criado na instância (pelo creator, à mão ou com outra LLM a partir do manual em `docs/`) | sim | com o id dele; o publicador vira o autor |
| Versão nova de um plugin **do próprio autor** | sim | mesmo id, versão maior |
| Plugin de **outra autoria**, alterado | não como atualização | só com **id novo**, o publicador como criador e `derivedFrom: "researcher@1.2.0"` registrado no pacote e mostrado na página |
| Plugin de outra autoria, sem alteração | não | não há o que publicar |

- **Como o local sabe:** o `app.json` guarda autor e hash de cada plugin baixado. A capacidade
  `publish` do mk8-registry compara o autor com a conta de quem publica e o hash com o pacote
  original: alterado e de outro autor → recusa e sugere um id novo.
- **No mk8.tools:** o campo `derivedFrom` e a página do derivado apontando o original. A recusa de
  um id de outro criador já existe.
- **Sem instância:** o upload pelo site (ou `POST /api/plugins` com token) continua valendo para
  quem escreve um plugin à mão a partir do manual.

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
| M1 ✅ | **Formato e versões.** Esquema da receita e do `app.json`; versão da plataforma (`VERSION` + tags `v1.0.0` no GitHub); `requires.platform` no `plugin.json`, verificado pelo instalador | um plugin que pede uma plataforma mais nova é recusado com mensagem clara |
| M2 ✅ | **Plataforma.** `Boot`, `Start`, `Onboard`, `Stop` e `dev/` para o MK8, recebendo a pasta do app (`mk8.java start <nome>`); `projects/Kiwi` passa a usá-los | o Kiwi atual sobe, para e passa no Smoke pelos comandos novos |
| M3 ✅ | **Core publicado.** Os 12 plugins core no mk8.tools (com `core`, `requires` e `requires.platform`); os testes de plugin dentro dos pacotes. Também dashboard (não core, na receita `kiwi` por padrão — Q5), mcp e google-calendar (Q2) | `mk8-registry fetch` monta o core inteiro num app vazio |
| M4 ✅ | **Gerador.** `jbang mk8 new <receita> <nome>`: esqueleto, origem no `app.json`, cache, verificação, ativação tudo-ou-nada, Onboard | `mk8 new kiwi teste` a partir de uma receita local gera um Kiwi que sobe e responde |
| M5 ✅ | **Testes sobre receitas.** Smoke, RoutingEval e testes de agentes com `--recipe` | RoutingEval com `--recipe kiwi` ≥ 27/28, como hoje |
| M6 (P1–P5) | **Cadastro de receitas e derivados no mk8.tools.** Tipo receita (envio, validação, API, página, busca); `derivedFrom`; `publish` do mk8-registry recusando alterado sem id novo | `mk8 new kiwi` busca a receita no site; publicar um plugin baixado e alterado sem id novo é recusado |
| M7 | **Instalador do site.** `install.ps1` / `install.sh` clonam a última versão marcada do MK8 e rodam `mk8 new kiwi`; o comando `kiwi` inicia a instância | uma máquina limpa chega a um Kiwi rodando com um comando |
| M8 (Q1–Q5) | **Corte.** Apagar `projects/Kiwi` do git; `projects/*` (menos as demos) no `.gitignore`; docs e testes apontando para receitas | o repositório não tem Kiwi; `mk8 new kiwi kiwi` recria um igual |
| M9 | **Variações.** Primeiras receitas além do `kiwi` (ex.: só pesquisa e escrita; atendimento por Telegram) e `overrides` | duas receitas no cadastro, cada uma com seu RoutingEval |

**Regra do branch:** uma fase por commit, testes completos antes de cada um; cada push no mk8-tools
(que publica no Railway) e cada publicação no mk8.tools só com o sim do dono.

### M1 — feito (2026-12-12)

- `VERSION` na raiz do MK8 (`1.0.0`). A tag `v1.0.0` no GitHub fica para quando a `main` receber
  esta fase (push só com o sim do dono).
- `Plugins.platformVersion` / `platformGap` (helper dos plugins): `requires.platform` é um mínimo
  (`"1.2.0"` ou `">=1.2.0"`); um valor ilegível é recusado, nunca ignorado.
- O instalador recusa um plugin que pede uma plataforma mais nova; o `fetch` do mk8-registry diz
  isso antes de baixar, para o plugin e para cada dependência.
- Os 8 agentes declaram `requires.platform: ">=1.0.0"` (publicados de novo na M3).
- `helpers/Recipe.java` (plataforma): o formato da receita — campos fechados, `id@versão`,
  `frontDoor` entre os plugins, nome de aplicação. `recipes/kiwi.json` é a cópia de teste (Q4):
  os 35 plugins do Kiwi, sem o de teste da instância.
- mk8.tools (branch local `feat/requires-platform` no mk8-tools, sem push): valida
  `requires.platform` e mostra na página do plugin.
- Testes: `RecipeTests` 5/5 (novo), Registry 13/13 (+ plataforma), Installer 22/22 (+ plataforma
  nova recusada), AgentPlugins 35/35, Security 21/21; mk8-tools 18/18.

### M2a — feito (2026-12-12)

- `launcher/` na raiz do MK8: `Boot`, `Dev`, `Stop`, `Health`, `TeamReport`, `InspectSchemas`,
  `DevClient` (movidos de `projects/Kiwi/` com o histórico) e `App.java` — qual aplicação o comando
  usa: `--app <nome>`, ou a pasta onde se está; um nome que não existe é recusado com a lista.
- `jbang mk8 <comando> <app>` (`launcher/mk8.java`, nomeado pelo `jbang-catalog.json` da raiz):
  `apps`, `start`, `dev`, `stop`, `health`, `report`, `inspect`, `version`.
- O `Boot` não sabe mais o nome "Kiwi": a linha de partida no `system.log` é `<app> starting` (a
  triagem aceita qualquer nome) e o Onboard só é oferecido se a aplicação tiver um `Onboard.java`.
- `projects/Kiwi/Start.java` continua: chama o `Boot` com `--app=Kiwi` (o Smoke e quem já usa).
- Verificado: o Kiwi sobe isolado por `jbang mk8 dev Kiwi --assert-capability chat.respond`
  (socket e estado numa pasta temporária) e o assistente registra; `mk8 stop`, `inspect`, `report`.

### M2b — o Onboard na plataforma (plano)

**O problema.** O `projects/Kiwi/Onboard.java` (833 linhas) faz duas coisas misturadas:

| Parte | O que faz | De quem é |
|---|---|---|
| Descobrir | lê os `plugin.json` da aplicação: blocos `llm` (via `agent/LlmEndpoints`), `envFrom`/`envMeta`, `secrets` | plataforma |
| Chaves de LLM | pede, testa a chave no provedor e grava no `.env` | plataforma |
| Variáveis `envFrom` | pede cada uma (com o texto do `envMeta`), grava no `.env` na ordem do `.env.example` | plataforma |
| `--check` | diz o que falta, sem perguntar nada | plataforma |
| Segredos do cofre | grava no cofre cifrado com `VaultPlugin.loadFrom/saveTo/key` | **do plugin do cofre** (o formato é dele) |
| Navegador | `helpers/Chromium.probe` e instala o Chromium do Playwright | **dos plugins que usam o Chromium** (browser, render) |
| Telegram | testa o token no `getMe` e captura o chat id da primeira mensagem | **do plugin do Telegram** |
| Visual | Æsh + `ConsoleTheme` do console | do plugin do console |

Copiar as partes dos plugins para a plataforma duplicaria código e prenderia a plataforma ao Kiwi.
E o Onboard roda **antes** do kernel, então ele não pode pedir isso aos plugins pelo barramento.

**A proposta: passos de preparação dos próprios plugins (`setup`).** Um plugin pode declarar no
`plugin.json` um comando de preparação, rodado pelo Onboard da plataforma no terminal, antes do
kernel:

```json
"setup": { "command": ["jbang", "VaultSetup.java"], "title": "Segredos do cofre" }
```

Contrato (um só, documentado no manual):
- roda na pasta do plugin, com o terminal do dono; recebe `MK8_APP_DIR` (a pasta da aplicação) e as
  variáveis do `.env` já gravadas;
- `--check`: só diz se falta algo — sai `0` (pronto) ou `1` (falta), com uma linha de motivo;
- sem flag: pergunta o que falta; `Enter` pula; nunca imprime um segredo;
- comandos iguais rodam uma vez só (o browser e o render apontam para o mesmo passo do Chromium);
- mesma confiança que o `launch`: só plugins instalados da aplicação; nenhum passo de rede é
  obrigatório.

**Fases:**

| Fase | O que entra | Pronto quando |
|---|---|---|
| B1 ✅ | `launcher/Onboard.java`: descobrir, chaves de LLM (com o teste), `envFrom`/`envMeta`, `.env`, `--check`, e os passos `setup` dos plugins. `jbang mk8 onboard <app>`; o `Boot` oferece este Onboard (não mais o da aplicação). Interface simples (`java.io.Console`, senha mascarada, cores ANSI só em terminal); sem Æsh | o Onboard do Kiwi e o da plataforma dão o mesmo `.env` para o mesmo `plugin.json` |
| B2 ✅ | Cofre: `system/vault/VaultSetup.java` (usa as funções do próprio `VaultPlugin`) lê os `secrets` dos plugins da aplicação e grava no cofre; `--all` pede todos os grupos | os segredos gravados pelo passo são lidos pelo cofre no ar |
| B3 ✅ | Navegador: o passo do Chromium (probe e instalação do Playwright) no `tools/browser`, e o `tools/render` aponta para o mesmo comando | `--check` diz qual navegador será usado |
| B4 ✅ | Telegram: teste do token e captura do chat id no `system/telegram/TelegramSetup.java` | o mesmo fluxo de hoje, iniciado pelo Onboard da plataforma |
| B5 ✅ | Sai o `projects/Kiwi/Onboard.java`; `OnboardTests` passa a testar o da plataforma e os passos; manual (contrato do `setup`, EN/PT), User Manual e README do Kiwi | Smoke, suítes, e um onboard de verdade de ponta a ponta numa pasta isolada |

Cada fase é um commit; até a B5 o Onboard do Kiwi continua funcionando.

**B1 — feito (2026-12-12).** `launcher/Onboard.java` e `jbang mk8 onboard <app> [--check]`; o contrato
do `setup` no manual (EN/PT, §21). Diferenças do plano: o `Boot` só oferece o Onboard da plataforma a
uma aplicação **sem** `Onboard.java` próprio — o Kiwi continua oferecendo o dele até a B5, para a
primeira partida não perder cofre, navegador e Telegram antes de os passos existirem. Sem terminal
(entrada por pipe), o Onboard nunca inicia a aplicação no fim, e lê a entrada sem buffer para o que
sobra chegar aos passos. O `--check` da plataforma dá, para o Kiwi, as mesmas chaves e variáveis que
o do Kiwi. Testes: `PlatformOnboardTests` 5/5, e uma rodada interativa de ponta a ponta numa
aplicação temporária.

**B2 — feito (2026-12-12).** `system/vault/VaultSetup.java` é o passo `setup` do cofre (vault 1.1.0,
receita atualizada): lê os `secrets` dos plugins instalados e grava no cofre com o formato e a
chave do próprio `VaultPlugin` (`MK8_VAULT_DIR`, `KIWI_VAULT_KEY`). `--check` nomeia os plugins sem
segredo (saída 1); sem flag pergunta plugin a plugin; `--all` pede todos. Um segredo compartilhado
(o SMTP de três plugins) é pedido uma vez. O Onboard tira o carimbo de hora que o `KernelEvent` põe
na saída de um passo. Testes: `VaultSetupTests` 5/5 (o passo roda como o Onboard o roda, e o cofre
lê o que ele gravou).

**B3 — feito (2026-12-12).** O passo do navegador fica no helper `helpers/ChromiumSetup.java` (ao lado
do `Chromium`), chamado pelo script de cada plugin — `tools/browser/BrowserSetup.java` e
`tools/render/RenderSetup.java` (tool-browser 1.3.0, tool-render 1.2.0, receita atualizada).
Empacotado, cada plugin leva a sua cópia dos helpers; por isso o `setup` ganhou um `"id"` opcional
(aqui `"chromium"`): passos com o mesmo id rodam uma vez (manual §21). `--check` diz qual navegador
será usado (ou sai 1 dizendo como ter um); sem flag, oferece baixar o Chromium do Playwright.
Testes: `ChromiumSetupTests` 3/3 (sem navegador nenhum, nada baixado), `PlatformOnboardTests` 5/5.

*Para a M3:* o cofre (e outros plugins `core`) não empacota hoje — falta `README.md` e
`regression.json`; publicar os plugins de base pede isso.

**B4 — feito (2026-12-12).** `system/telegram/TelegramSetup.java` é o passo do Telegram (telegram
1.2.0, receita atualizada): testa o token no `getMe`, captura o id da primeira mensagem mandada ao
bot (ou recebe digitado), `-` limpa os dois. `--check` diz o bot e quantas contas podem falar com
ele (saída 1 sem token ou sem ninguém liberado). O `setup` ganhou `"asks"`: as variáveis que o passo
pergunta ele mesmo — o Onboard não as pergunta antes; o passo grava com `BootHelper.updateDotEnv`
(novo na plataforma: troca no lugar, mantém o resto, só do dono; o Onboard passou a usar o
`dotEnvValue`/`restrictToOwner` dele). O endereço do Telegram não vem de fora (o token não vai para
outro servidor). O Onboard lê a saída de um passo na codificação nativa (um Java num pipe escreve
assim no Windows). Testes: `TelegramSetupTests` 6/6 (Telegram falso local), `PlatformOnboardTests` 5/5.

**B5 — feito (2026-12-12). A M2 está completa.** Saiu o `projects/Kiwi/Onboard.java` (833 linhas, com
Æsh, cofre, Chromium e Telegram dentro); o `Boot` oferece só o Onboard da plataforma, e
`jbang mk8 onboard Kiwi` é o caminho no User Manual (EN/PT) e no README do Kiwi. O `OnboardTests`
agora testa o da plataforma (7/7; o antigo saiu — o que ele cobria do cofre está no
`VaultSetupTests`). Onboard de ponta a ponta numa cópia do Kiwi com cofre temporário: chave,
variáveis, Telegram pulado, um segredo no cofre, navegador encontrado; `.env` e cofre conferidos.
Ele achou um defeito que o Onboard antigo também tinha: o teste da chave usava `/models`, que a
OpenRouter responde a qualquer um — uma chave falsa era "aceita". Agora é `/key` na OpenRouter
(401 com chave errada; conferido com uma falsa e com a real).

**M3 — pacotes prontos (2026-12-13), falta publicar.** Decisão do dono: plugin `system` pode não ter
capability e o `regression.json` dele é opcional (os casos são chamadas de capability; um canal, um
observador ou um agendador não responde). Os quatro papéis (serviço, canal, observador, agendador)
ficam descritos no Plugin Manual §10, sem campo novo. Regra mudada nos dois lados: o empacotador
(mk8-registry 1.3.0, que também passou a exigir `inputSchema`/`outputSchema`, como o servidor) e o
validador do mk8.tools (branch local `feat/system-plugins`). README para os 12 que faltavam;
`requires.platform` nos manifestos; o cofre ganhou `outputSchema` (1.2.0). Os 13 pacotes (12 core
menos o tool-datetime, já publicado, mais dashboard e mcp) empacotam e passam no validador novo.
Publicados em 2026-12-13, com o sim do dono, depois do deploy
do validador (mk8-tools `022d5a3`). O catálogo tem os 12 core (assistant 1.1.0, budget, console 2.0.0,
context, heartbeat 1.1.0, plugin-installer 1.1.0, triage, vault 1.2.0, workflow, tool-filesystem 1.2.0,
tool-datetime 1.1.0, mk8-registry 1.3.0), mais dashboard e mcp.

**M3 — feita.** Teste: um app vazio (só `Start.java` e os quatro helpers garantidos) recebeu os 14 pelo
`RegistryTool.download` (sha256 conferido), cada um compilou no lugar, e um boot isolado (`mk8 dev
--assert-capability chat.respond`, todas as variáveis de instância num diretório temporário) subiu
o assistente e os plugins persistentes sem erro. O google-calendar fica para quando houver a decisão
do cliente OAuth oficial (Q2).

**O que muda para quem usa:** `jbang mk8 onboard Kiwi` em vez de `jbang projects/Kiwi/Onboard.java`;
as perguntas são as mesmas, na mesma ordem (LLM → variáveis → passos dos plugins). Perde-se o
histórico de linha do Æsh no Onboard (é uma tela de poucas perguntas).

**Por que isso serve à montagem:** uma instância gerada por receita (M4) traz só os plugins da
receita; o Onboard pergunta exatamente o que eles declaram — inclusive os passos de plugins da
comunidade que a plataforma não conhece.

### M4 — o gerador (plano)

**O que existe e o que falta (2026-12-13).**

- A receita `kiwi` pede 35 plugins; 30 estão no catálogo na versão pedida. Faltam: telegram 1.2.0,
  tool-browser 1.3.0 e tool-render 1.2.0 (os passos de preparação da M2b, ainda não publicados),
  email-sender-tool (sem `README.md`) e google-calendar (espera o cliente OAuth oficial, Q2).
- Um app vazio precisa de `Start.java` e dos quatro helpers garantidos (`KernelClient`,
  `SecretClient`, `Net`, `Workspace`). Hoje eles só existem em `projects/Kiwi/helpers/`, que a M8 apaga.
- O código que baixa do mk8.tools (catálogo, download com sha256, desempacotar com segurança,
  resolver `requires`) mora dentro do plugin mk8-registry. O gerador precisa do mesmo código fora
  de um kernel.
- O instalador testa um plugin por vez, cada um num kernel isolado. Para 35 plugins, isso é lento.

**Decisões de desenho.**

- **O código de registro vira da plataforma:** `helpers/RegistryClient.java` (na raiz, como
  `Recipe` e `BootHelper`). O gerador e o mk8-registry usam o mesmo arquivo; o plugin o referencia
  por `../../../../helpers/`, como já faz com o kernel, então o pacote continua compilando em
  qualquer instância. Sem cópia do código (DRY).
- **O esqueleto de um app é da plataforma:** `launcher/template/` com `Start.java` e os quatro
  helpers garantidos. Até a M8, um teste confere que as cópias do Kiwi são iguais às do modelo.
- **Verificar numa subida só:** compilar cada plugin, subir a instância temporária isolada (todas as
  variáveis de instância numa pasta temporária, como no teste da M3), conferir que cada capacidade
  declarada registrou, rodar os casos de `regression.json` de cada plugin pelo `DevClient` e
  confirmar a `frontDoor`. Um kernel para todos, não um por plugin. Sem segredos no cofre
  temporário, um caso que precisa de segredo espera o erro, como já espera no kernel isolado.

**Fases.**

| Fase | O quê | Pronto quando |
|---|---|---|
| N1 | `helpers/RegistryClient.java`; o mk8-registry passa a usá-lo (1.4.0) | RegistryTests e ToolsTests como antes; o pacote do mk8-registry compila numa instância |
| N2 | `launcher/template/` (Start + helpers garantidos); cache `~/.mk8/cache/<id>-<versão>.zip` com sha256; `--offline` | um teste baixa, guarda e reusa do cache sem rede |
| N3 | `jbang mk8 new <receita> <nome> [--recipe-file f] [--offline]`: validar, resolver, baixar, montar em `projects/.<nome>-tmp`, `app.json`, verificar (compilar, subir, casos, `frontDoor`), ativar (renomear: tudo ou nada), oferecer o Onboard, dizer como iniciar; `mk8 list` | uma receita de teste pequena monta; uma que falha não deixa nada em `projects/` |
| N4 | A receita `kiwi` em dia: publicar mk8-registry 1.4.0, plugin-installer 1.2.0, telegram 1.2.0, tool-browser 1.3.0, tool-render 1.2.0 e email-sender-tool (com `README.md`); o google-calendar sai da receita até a Q2 | toda versão da receita existe no catálogo |
| N5 | Aceitação e docs: `mk8 new --recipe-file recipes/kiwi.json teste` gera um Kiwi que sobe e responde de verdade; User Manual (EN/PT), README, este plano | o critério da M4 |

Cada fase: testes, Smoke, commit no `feat/montagem`. Publicar no mk8.tools só com o sim do dono.

**N1 — feita (2026-12-13).** `helpers/RegistryClient.java` (plataforma): catálogo, página de um
plugin, `bundle` (download com sha256 do catálogo e do cabeçalho, sem seguir redirecionamentos),
`unpack` seguro e `resolve`. O `Plugins.java` também passou para `helpers/` (versões, `requires.platform`,
plugins instalados). O mk8-registry (1.4.0) e o plugin-installer (1.2.0) usam os dois por
`../../../../helpers/`, como usam o kernel: os pacotes não levam mais cópia do `Plugins.java` e
compilam numa instância vazia (conferido). Receita: mk8-registry@1.4.0 e plugin-installer@1.2.0, a
publicar na N4. Registry 13/13, Installer 22/22, Recipe 5/5, Security 21/21, DocExamples 7/7, Smoke
OK; Tools 42/43 (a falha conhecida do contrato do mk8-registry).

**N2 — feita (2026-12-13).** `launcher/template/`: `Start.java` (o jbang não diz ao script onde ele
está, então o modelo traz `__APP__`, que o gerador troca pelo nome) e os quatro helpers garantidos;
o `Start.java` do Kiwi é agora exatamente o modelo com o nome dele. Cache no `RegistryClient`:
`cachedBundle(id, versão, offline)` guarda `~/.mk8/cache/<id>-<versão>.zip` (ou `MK8_CACHE_DIR`) ao
lado do `.sha256`; um zip alterado é apagado (offline: erro; online: baixa de novo); offline nada vai
ao mk8.tools. O `--offline` em si entra no comando da N3. `GeneratorTests` 4/4 (modelo igual ao do
Kiwi; cache com servidor falso local: baixa uma vez, serve sem rede, alterado, não está, checksum
errado não guarda nada); Registry 13/13, Installer 22/22, DocExamples 7/7, Smoke OK.

**N3 — feita (2026-12-13).** `launcher/New.java` e `jbang mk8 new <receita> <nome>
[--recipe-file f] [--offline] [--no-onboard]`: valida o nome, a receita e a plataforma; baixa cada
plugin pelo cache (e o que os `requires` acrescentam, na última versão); monta em
`projects/_new-<nome>/` (o modelo, cada plugin na pasta do seu tipo com o id como nome, `data/ logs/
mind/ workspace/` vazios, `app.json` com versão, tipo, autor, sha256 e origem); verifica — compila
cada plugin, sobe a instância isolada (socket e estado próprios numa pasta temporária, seguro ao lado
de um Kiwi rodando), confere que toda capacidade declarada registrou e que a da porta de entrada está
viva, roda os casos de `regression.json` como o instalador; ativa renomeando (tudo ou nada); oferece o
Onboard com console. A receita vem de `--recipe-file` ou de `recipes/<receita>.json` (o cadastro no
mk8.tools é a M6). `mk8 apps` (e `mk8 list`) mostra a receita de cada app; pastas `_new-*` não
aparecem. Saída sem carimbo de hora. Receita de teste `tests/recipes/mini.json` (7 plugins): monta,
verifica 29 capacidades e 5 casos em ~35 s, e de novo `--offline` a partir do cache.
`GeneratorTests` 8/8 (recusas sem sobras; montagem com `--no-verify`; um plugin que não compila não
deixa nada; ao vivo, a receita `mini`).

**N4 — feita (2026-12-13).** Publicados com o sim do dono: mk8-registry 1.4.0, plugin-installer 1.2.0,
telegram 1.2.0, tool-browser 1.3.0, tool-render 1.2.0 e email-sender-tool 1.1.0 (com `README.md`
novo). O google-calendar saiu da receita `kiwi` (e da descrição dela) até a Q2. A receita tem 34
plugins, e cada versão pedida baixa do mk8.tools (conferido um por um).

**N5 — feita (2026-12-13). A M4 está completa.** `jbang mk8 new kiwi zz-kiwi-n5` com a receita
inteira: 34 plugins do mk8.tools, 82 capacidades registradas (34 vivas: as dos plugins persistentes
e a da porta de entrada), 38 casos de regressão, ~2 min 15 s; depois, subindo isolado com a chave
do dono, o Kiwi gerado respondeu "Que dia é hoje?" corretamente. A aceitação achou três defeitos da
N3, corrigidos: (1) esperar só o catálogo não basta — as capacidades vêm dos `plugin.json` na hora,
e o Discord conectou 45 s depois; agora as dos plugins persistentes (e a da porta de entrada) têm de
estar vivas antes dos casos; (2) um caso que vai à internet pode encontrar um site lento (o hnrss
não respondeu em 10 s, e logo depois em 1 s): um caso que falha roda de novo uma vez, depois de 5 s;
(3) no Windows, um processo da verificação ainda saindo segura arquivos da pasta: a renomeação tenta
de novo por até 30 s. Docs: User Manual (EN/PT) §2 "O seu Kiwi a partir de uma receita", README
(comando e árvore).

**M5 — feita (2026-12-13).** `tests/RecipeApp.java`: com `--recipe <nome>` (ou `--recipe-file`), o
Smoke, o RoutingEval e o AgentPluginsTests rodam sobre uma aplicação que o gerador monta para a
execução (`projects/t-<receita>-<n>/`, apagada no fim); sem o flag, sobre `projects/Kiwi`. O gerador
é chamado como comando (`jbang mk8 new`), para os testes não compilarem as dependências dele. O
teste de integração é o teste de montagem: se a receita não monta e verifica, nada roda.
Resultados com `--recipe kiwi`: AgentPluginsTests 35/35, Smoke OK (a receita montada, verificada,
apagada), **RoutingEval 28/28 (100%)** com LLM real (antes, sobre `projects/Kiwi`: 27/28). Achado:
no pacote, as regras do time ficam em `shared/team.md` de cada agente, não em `agents/team.md`; o
teste aceita os dois.

### M6 — receitas e derivados no mk8.tools (plano)

**Decisões de desenho**

- **A receita não é um pacote de plugin.** Ela é JSON declarativo (§2), pequena e sem código:
  fica em tabelas próprias (`recipes`, `recipe_versions`), com o JSON guardado inteiro, sem zip e
  sem armazenamento de arquivos. O catálogo de plugins não muda e os clientes atuais não a veem.
- **Mesmas regras de autoria dos plugins:** o primeiro a publicar um nome é o dono; só ele publica
  versões novas; uma versão publicada não muda.
- **O site valida o que o MK8 valida** (`helpers/Recipe.java`: campos, nome, versões, descrição) e
  mais: cada `plugin@versão` existe no mk8.tools, e a `frontDoor` é um agente da lista.
- **`derivedFrom` fica no `plugin.json`** (`"derivedFrom": "researcher@1.2.0"`). O site já guarda o
  manifesto inteiro: sem migração. Ele confere que o original existe, que não é o próprio id, e
  mostra "derivado de" com link na página.
- **Quem publica:** `GET /api/me` devolve a conta do token. O `publish` do mk8-registry compara com
  o `author` gravado no `app.json`: plugin baixado de outro autor e alterado → recusa e explica o
  derivado (id novo, capacidades próprias, `derivedFrom`). Em `projects/Kiwi` (sem `app.json`)
  nada muda.
- **`mk8 new kiwi` busca a receita no site** (a última versão, ou `kiwi@1.0.0`), guardada no cache
  como os pacotes; `--offline` usa o cache; `--recipe-file` continua para uma receita local (os
  testes de integração usam a cópia de teste, Q4). Novo: `mk8 recipes [busca]`.

**Fases**

| Fase | Onde | O quê | Aceite |
|---|---|---|---|
| P1 | mk8-tools | Receitas: migração V5, repositório (memória e Postgres), validação, `POST/GET /api/recipes`, `GET /api/recipes/{nome}[/versions/{v}]`, busca; páginas `/recipes` e `/recipes/{nome}`; `GET /api/me` | testes do site: publicar, recusar inválida, plugin inexistente, outro dono, versão repetida |
| P2 | mk8-tools | `derivedFrom`: validação e "derivado de" na página | testes: formato, original inexistente, o próprio id |
| — | Railway | Deploy de P1+P2 (**com o sim do dono**), **depois do merge do `feat/montagem` no `main` do MK8** (decisão do dono, 2026-12-13) | `/api/recipes` responde em produção |
| P3 | MK8 | `RegistryClient.recipe` + cache; `mk8 new <receita>` busca no site; `mk8 recipes` | GeneratorTests com o servidor falso; `mk8 new` offline pelo cache |
| P4 | MK8 | mk8-registry 1.5.0: `/api/me`, recusa de alterado de outro autor, o packer valida `derivedFrom` | RegistryTests: recusa, derivado aceito, próprio autor aceito |
| P5 | ambos | Publicar mk8-registry 1.5.0 e a receita `kiwi@1.0.0` (**com o sim do dono**); aceite: `jbang mk8 new kiwi <nome>` sem `--recipe-file`; docs | o Kiwi vem da receita do site; publicar um alterado de outro autor é recusado |

**P1 — feita (2026-12-13), no branch `feat/recipes` do mk8-tools (sem deploy).** Migração V5
(`recipes`, `recipe_versions`), repositórios em memória e Postgres, `RecipeService` (as regras do
gerador mais: cada `plugin@versão` publicado, `frontDoor` agente), API (`POST/GET /api/recipes`,
`/api/recipes/{nome}[?version=]`, `/api/recipes/{nome}/versions/{v}` conta download), `GET /api/me`,
páginas `/recipes` e `/recipes/{nome}`, "Receitas" no menu. A autenticação de escrita (token, ou
sessão com CSRF) virou um método só, usado pelos dois envios. `RecipeApiTest` 3/3, suíte do site
toda verde. O código do Postgres não roda nos testes (eles usam a memória); foi testado à parte contra
um PostgreSQL 16 num container local (teste temporário, não versionado): V1–V4 com dados, depois a
V5 por cima, como em produção; repositório (publicar, versões, JSONB ida e volta, downloads, busca
com `%` e `_` literais, versão repetida recusada pelo `UNIQUE` com rollback) e o site inteiro sobre
o Postgres (publicar com token, outro dono → 403, `/api/me`, páginas). Tudo passou.

**P2 — feita (2026-12-13), no mesmo branch (sem deploy).** `derivedFrom` no `plugin.json`
(`"researcher@1.2.0"`): o validador exige `id@versão` válido e que não seja o próprio plugin; o
`PluginService` exige o original publicado; a página mostra "Derivado de" com link para aquela
versão, e `GET /api/plugins/{id}` devolve `derivedFrom`. O id de um plugin continua do criador (403
para os outros, com ou sem `derivedFrom`). Limite: o site só vê o que o pacote declara; uma cópia
alterada enviada à mão com id novo e sem `derivedFrom` passa como plugin novo. A trava de quem
publica por uma instância é a P4 (o `app.json` sabe de onde veio cada plugin). `DerivedFromTest`;
suíte do site 23/23.

**P3 — feita (2026-12-13).** `RegistryClient.recipes/recipe/cachedRecipe`: a receita do registry
(a última, ou `nome@versão`), conferida (o nome e a versão respondidos são os pedidos), guardada em
`~/.mk8/cache/recipes/<nome>-<v>.json`; offline, a mais nova do cache. `jbang mk8 new kiwi <nome>`
busca no mk8.tools; uma receita que o registry não tem usa a cópia do repositório
(`recipes/<nome>.json`) — é o caso de hoje, até o deploy e a publicação da `kiwi` (P5);
`--recipe-file` continua. O `app.json` grava `recipeFrom` (mk8.tools, ou o arquivo). Novo:
`jbang mk8 recipes [busca]` (contra o site atual, sem o deploy: "has no recipe registry yet").
GeneratorTests 11/11 (3 novos, com o servidor falso servindo receitas), Registry 13/13, Recipe 5/5,
DocExamples 7/7, Installer 22/22, Onboard 7/7, Smoke OK. Docs: User Manual EN/PT, README,
`launcher/README.md`.

**P4 — feita (2026-12-13).** mk8-registry 1.5.0 (não publicado: a receita segue com a 1.4.0 até a
P5). `RegistryClient.whoami` (`GET /api/me`: de quem é o token; null num site sem a rota).
`tool.registry.publish`: um plugin que o `app.json` diz ter vindo do mk8.tools, de outro autor, é
recusado: sem alteração, "não há o que publicar"; alterado, a recusa lista o que mudou (alterado,
novo, removido; fim de linha não conta) e explica o derivado (id novo, ex. `x-tool-bob`, nomes de
capacidade próprios, `"derivedFrom": "x-tool@1.2.0"`) ou propor ao autor. Confere na prévia quando
o token já existe, e sempre no `confirm`. O autor publica normalmente; um plugin feito aqui (fora do
`app.json`) também. O empacotador valida `derivedFrom` (formato, não o próprio id) e o `publish`
exige o original publicado. Falso positivo conferido: os 34 pacotes reais da receita `kiwi`,
instalados e empacotados de novo, não têm diferença (teste temporário). RegistryTests 15/15 (2
novos), Generator 11/11, DocExamples 7/7, Installer 22/22, Tools 42/43 (a falha conhecida do
contrato do mk8-registry), Smoke OK. Docs: Plugin Manual §20 e referência (`derivedFrom`), EN/PT;
README do mk8-registry.

### M8 — o corte (plano)

**Levantamento (2026-12-13).**

- **28 arquivos do repositório citam `projects/Kiwi`.** 24 são testes; 21 deles compilam código de
  plugin com `//SOURCES ../projects/Kiwi/…` (plugin-installer, budget, telegram, as tools…).
  Também citam: o `MissionRunner` (só um comentário), o README do `template/` e os docs.
- **`projects/Kiwi` não é igual ao publicado.** Os plugins do Kiwi foram empacotados e comparados
  com as versões que a receita fixa:
  - 25 iguais;
  - os 7 agentes têm `requires.platform` (da M1) sem versão nova publicada;
  - `tool-datetime`: o `plugin.json` mudou;
  - `discord`: tem `Pairing.java` e mudanças no código;
  - `mk8-registry`: 1.5.0 local, 1.4.0 publicada;
  - fora da receita ficam `google-calendar` (espera a Q2) e `conversor-km-milhas` (sem
    versionamento, do dono).

  Depois do corte, o que não estiver publicado só existe no histórico do git e na pasta local.

**Decisão: onde rodam os testes de plugin.**

- **Opção A (recomendada):** os testes de plugin compilam o código de uma aplicação montada da
  receita, num caminho fixo: `projects/t-kiwi`, fora do git. Um passo de preparo
  (`jbang tests/Setup.java`, também a primeira etapa do Smoke) a monta e mantém em dia, com
  `--offline` pelo cache. Os testes passam a testar o código publicado, que é o que um usuário
  recebe, como pede a D6.
- **Opção B (o §6 original):** cada pacote leva os seus testes (`tests/` do pacote), e o
  gerador/instalador os roda. É o destino, mas exige republicar uns 20 plugins e desenhar o
  executor. Fica para quando cada plugin ganhar versão nova.

**Fases**

| Fase | O quê | Aceite |
|---|---|---|
| Q1 | Publicar o que só existe aqui (**com o sim do dono**): os 7 agentes com `requires.platform` (patch), `tool-datetime`, `discord` (beta.2) e o mk8-registry 1.5.0 (o `/api/me` ausente só desliga a checagem de autoria). A receita `kiwi` passa para essas versões | o empacotamento do `projects/Kiwi` = o publicado, para os 34 |
| Q2 | Opção A: `tests/Setup.java` monta `projects/t-kiwi` da receita; os 21 testes e os helpers que eles usam (`Channel`, `Chromium` vêm dentro dos pacotes) apontam para lá | todas as suítes verdes sobre `t-kiwi` |
| Q3 | O corte: `git rm -r --cached projects/Kiwi` (a pasta local continua); `.gitignore` com `projects/*` menos as 8 demos; o README do `template/` e o comentário do `MissionRunner` | `git ls-files projects/Kiwi` vazio; a pasta local intacta |
| Q4 | Docs: README, User Manual, Plugin Manual, PROMPTS, CONTRIBUTING, `docs/README`, exemplos (EN/PT). "Iniciar o Kiwi" vira `jbang mk8 new kiwi kiwi` + `jbang mk8 start kiwi`. Os planos antigos ficam como histórico | nenhum doc vivo manda usar `projects/Kiwi` do repositório |
| Q5 | Aceite: um clone limpo (pasta temporária) não tem Kiwi; `jbang mk8 new kiwi kiwi` monta um igual ao publicado; suítes e Smoke verdes | — |

**Cuidado:** outra máquina que der `git pull` depois do corte perde a pasta `projects/Kiwi`,
porque os arquivos rastreados são apagados. Antes, copiar `.env`, `mind/`, `data/` e o que for
local. Nesta máquina, o `--cached` não apaga nada.

**Q1 — feita (2026-12-13), opção A escolhida pelo dono.** Publicados no mk8.tools (sim do dono),
todos aprovados antes pelo validador do site, e os de código compilados num app vazio:
- coder, creator, planner, researcher, steward e writer 1.2.1, troubleshooter 1.1.1:
  `requires.platform`;
- tool-datetime 1.1.1: `core`;
- discord 1.0.0-beta.2: o pareamento no helper `Pairing`;
- mk8-registry 1.5.0.

O assistant já estava em dia (1.1.0). A receita `kiwi` passou para essas versões. O empacotamento
dos 34 plugins do `projects/Kiwi` é idêntico ao publicado, versão e conteúdo (baixados e
conferidos). O Smoke `--recipe kiwi` passou: 82 capacidades, 34 vivas, 38 casos. Recipe 5/5.

**Q2 — feita (2026-12-13).** `tests/Setup.java` monta `projects/t-kiwi` a partir de
`recipes/kiwi.json` (pelo cache; `--offline`, `--force`) e o mantém quando já bate com a receita.
`projects/t-kiwi/` está no `.gitignore`. O Smoke tem o preparo como etapa 0. Os 25 testes apontam
para o `t-kiwi`:
- as pastas são pelo id (`tools/tool-render`, `tools/tool-filesystem`…);
- os helpers vêm de dentro dos pacotes (`system/console/Channel.java`,
  `tools/tool-render/Chromium.java`);
- o GeneratorTests compara o template com o `Start.java` do app gerado;
- o DocExamples não lê mais o README do Kiwi (sai no corte);
- o teste ao vivo do registro altera o README do gmail instalado e o restaura, porque o `t-kiwi`
  já tem o gmail publicado idêntico;
- o ChromiumSetup aceita o helper empacotado ao lado.

O GoogleCalendarTests continua no `projects/Kiwi` até a Q2 do calendário publicá-lo.

Suítes sobre o `t-kiwi`: Kernel 31, Agent 30, AgentPlugins 35, Budget 22, Channel 16,
ChromiumSetup 3, Context 26, Discord 14, DocExamples 7 (+1 pulado), Generator 11, GmailWatch 12,
Heartbeat 9, Installer 22, Mcp 7, Onboard 7, Recipe 5, Registry 15, Render 12, Security 21,
TelegramSetup 6, Telegram 14, Triage 26, VaultSetup 5, Workflow 23, Workspace 17, todas verdes;
Tools 40/41 (a falha conhecida do contrato do mk8-registry). Smoke OK (101 pontos de entrada; o
demo LogStorm falhou uma vez em quatro execuções, intermitente).

**Q3 — feita (2026-12-13).** `git rm -r --cached projects/Kiwi`: 222 arquivos saem do git, os
586 locais continuam no disco. O `.gitignore` passa a ignorar `projects/*`, menos as 8 demos
(Agents, BlackboardProject, ChatAI, InterceptorsProject, LogStorm, PluginProject, SimpleProject,
SupervisorProject); o `t-kiwi` cai na mesma regra. Antes do corte, o README do Kiwi e os seus
documentos de design (colaboração, componentes, concorrência, evolver, family, steward,
troubleshooter) foram **copiados** para `docs/kiwi/`, com os links para plugins apontando para o
mk8.tools; o README, o `docs/README` e o INTERCEPTOR_IDEAS (EN/PT) apontam para lá. Nenhum link
de Markdown aponta mais para `projects/Kiwi`. O README do template e o comentário do
`MissionRunner` (`launcher/TeamReport`) foram atualizados. Ficam fora: o `.env.example` do Kiwi
(o onboarding não precisa dele) e os helpers do Kiwi (vão dentro dos pacotes). O
GoogleCalendarTests ainda compila de `projects/Kiwi`: num clone limpo ele falha até o plugin do
calendário ser publicado. DocExamples 7, Generator 11, Recipe 5, Onboard 7, Smoke OK.

**Q4 — feita (2026-12-13).** "Iniciar o Kiwi" virou `jbang mk8 new kiwi kiwi` + `jbang mk8 start
kiwi` (o nome é minúsculo, como pede o `mk8 new`):
- README: o início rápido, a seção do Kiwi (ele é uma receita no mk8.tools, montada numa pasta sua
  fora do git), a árvore (`<suas apps>/` com `app.json`, e `docs/kiwi/`), as variáveis com
  `projects/<app>/`;
- User Manual EN/PT: §1 sem a pasta do repositório; §2 ganha "Montar o seu Kiwi" antes do
  onboarding, e a antiga "O seu Kiwi a partir de uma receita" foi absorvida; os comandos e os
  caminhos passam a `kiwi` / `projects/kiwi/`;
- Plugin Manual EN/PT: os helpers da aplicação (os quatro garantidos; `Chromium` e `Channel` vêm
  dentro dos plugins que os usam, e o empacotador os leva ao publicar), o contrato de canal, os
  passos e os comandos;
- PROMPTS, USE_CASES, CONTRIBUTING, `docs/README`, `docs/examples/README`, `launcher/README` e o
  README do Kiwi (com uma nota de como obtê-lo).

Os planos antigos e os documentos de design ficam como histórico. Nenhum doc vivo manda usar o
`projects/Kiwi` do repositório. DocExamples 7/7 (links e âncoras). Nesta máquina, `jbang mk8 new
kiwi kiwi` recusa ("already exists"), porque o Windows não distingue `projects/Kiwi` de
`projects/kiwi`.

**Q5 — feita (2026-12-13): aceite num clone limpo** do `feat/montagem` (pasta temporária).
- O clone tem só as 8 demos; `git ls-files projects/Kiwi` está vazio.
- `jbang mk8 new kiwi kiwi --no-onboard` montou `projects/kiwi` em 3m39s: cada plugin compila,
  82 capacidades (34 vivas), 38 casos. O `app.json` tem os 34 plugins exatamente nas versões da
  receita, todos com `origin: mk8.tools` e SHA-256. A receita veio da cópia do repositório
  (`recipeFrom: file kiwi.json`), porque o site ainda não tem registro de receitas (sai no deploy).
- `tests/Setup.java` montou o `t-kiwi`. Suítes: Kernel 31, Agent 30, AgentPlugins 35, Budget 22,
  Channel 16, ChromiumSetup 3, Context 26, Discord 14, DocExamples 7, Generator 11, GmailWatch 12,
  Heartbeat 9, Installer 22, Mcp 7, Onboard 7, Recipe 5, Registry 15, Render 12, Security 21,
  TelegramSetup 6, Telegram 14, Triage 26, VaultSetup 5, Workflow 23, Workspace 17; Tools 40/41
  (a falha conhecida). Smoke OK (99 pontos de entrada).
- GoogleCalendarTests não compila no clone (o fonte estava em `projects/Kiwi`). Fica para depois,
  por decisão do dono, junto com a publicação do plugin do calendário.

**M8 concluída.**

**Merge e deploy (2026-12-13, com o sim do dono).** O `feat/montagem` entrou no `main` do MK8 por
avanço direto, sem checkout do `main` antigo (que apagaria os plugins do `projects/Kiwi` local), e
foi para o GitHub com a tag `v1.0.0`. O `feat/recipes` do mk8-tools entrou no `main` (suíte
23/23) e o push publicou o site: `/api/recipes` e `/recipes` no ar, `/api/me` com 401 sem login.

**P5 — feita (2026-12-13).** O mk8-registry 1.5.0 já tinha saído na Q1. A receita `kiwi@1.0.0`
foi publicada no mk8.tools (sim do dono). `jbang mk8 new kiwi zz-p5` veio do site
(`recipeFrom: https://mk8.tools`, 34 plugins, 82 capacidades, 34 vivas, 38 casos; o contador de
downloads da receita foi a 1); o app temporário foi removido. O `/api/me` real responde como o
`RegistryClient.whoami` espera: o usuário com credencial válida, 401 sem login ou com token
inválido. A checagem de autoria com o token de publicação do cofre do dono não foi exercida ao
vivo (o cofre não é aberto por mim); o caminho está coberto pelo RegistryTests com servidor falso.

## 8. Riscos

| Risco | Efeito | Mitigação |
|---|---|---|
| mk8.tools fora do ar | ninguém monta um Kiwi | cache local; `--offline` monta a partir do cache |
| Plugin publicado quebra uma receita | receitas param de montar | versões fixas na receita; a verificação do passo 6 do gerador; nunca apagar uma versão publicada |
| Receita maliciosa | pede um plugin malicioso | receita é JSON; plugins passam pela validação do mk8.tools e pelos testes do instalador; o gerador mostra a lista e o autor de cada plugin antes de baixar |
| Plataforma e plugins fora de sintonia | o agente 1.2.0 num runtime antigo perde a tabela de rotas | `requires.platform` (M1) |
| Testes de plugin saem do MK8 | regressões passam despercebidas | o gerador e o instalador rodam os testes do pacote; a integração roda sobre a receita |
| Publicar de uma instância em uso | uma alteração experimental vira versão oficial | só versões do próprio autor; o `publish` mostra o diff contra a versão publicada e pede o sim do dono |
| As demos dependem do layout atual | quebram na M2 ou M8 | as demos (incluindo `projects/Agents`) ficam no repositório: são da plataforma |

## 9. Questões respondidas (2026-12-12)

- **Q1 — Autoria.** Uma instância publica plugins novos e versões dos plugins do próprio autor;
  nunca altera um de outra autoria (vira derivado com id novo). Também se cria um plugin à mão ou
  com outra LLM a partir do manual (§5).
- **Q2 — Publicar dashboard, mcp e google-calendar.** Sim, os três (o google-calendar ainda depende
  da decisão do cliente OAuth oficial). O dashboard não é core (Q5).
- **Q3 — `projects/Agents`.** É uma demo de funcionalidade do MK8: fica no repositório.
- **Q4 — Receita `kiwi` oficial.** Nos dois lugares: no mk8.tools e uma cópia de teste no MK8.
- **Q5 — Dashboard core?** Não (decisão do dono, 2026-12-13). Ele é um painel de observação
  (HTTP + SSE na porta 8080, sem capacidades): publicado na M3 e incluído na receita `kiwi` por
  padrão, mas removível — um Kiwi só de Telegram não precisa dele, e um core não se remove.

## M7 — o instalador do site (plano, 2026-12-13)

Branch: `feat/instalador`, no MK8 e no mk8-tools. O aceite é o da tabela: uma máquina limpa chega a
um Kiwi rodando com um comando. São os comandos que a página `/install` já anuncia:
`irm https://mk8.tools/install.ps1 | iex` e `curl -fsSL https://mk8.tools/install.sh | bash`.

### O que já existe e é reaproveitado

- **`jbang mk8 new kiwi kiwi`** (M4, P3): pega a receita no mk8.tools e os pacotes pelo cache
  `~/.mk8/cache` (ou `MK8_CACHE_DIR`). Verifica tudo, e se algo falha não deixa nada. No fim,
  oferece o onboarding, mas só quando há um terminal (`System.console()`); `--no-onboard` pula.
  Leva uns 3–4 minutos na primeira vez.
- **`jbang mk8 start <app>`** e o `Start.java` da aplicação: a raiz do MK8 é achada pelo diretório
  atual (`App.mk8Root`, `BootHelper.findOrDownloadRoot`). Sem `.env`, o Boot oferece o onboarding
  na primeira partida. É a rede de segurança quando o instalador não pode perguntar.
- **`jbang mk8`** só existe dentro da árvore do MK8: é um alias do `jbang-catalog.json`.
- **`VERSION` e as tags `vX.Y.Z`** (M1; a `v1.0.0` está publicada). O `requires.platform` dos
  plugins é conferido pelo instalador de plugins e pelo gerador.
- **O `.gitignore`** ignora `projects/*` menos as demos (Q3): trocar a plataforma de tag não toca
  nas instâncias.
- **O cofre** fica em `~/.kiwi/` (do dono, um para todas as instâncias) e não muda.
- **No mk8.tools:** as rotas `/install`, `/install.ps1`, `/install.sh` e `/download/mk8-kiwi.zip`.
  Cada download é contado (`recordInstallerDownload`; `/api/stats/installers`: 4 até hoje, 3 zip e
  1 ps1). O `ApiIntegrationTest` confere essas rotas.

### O que está quebrado (no ar desde o push da `v1.0.0`)

1. **O comando `kiwi` criado pelo instalador** roda `jbang ~/.mk8/projects/Kiwi/Start.java` a
   partir de qualquer pasta. Fora da árvore, o `findOrDownloadRoot` não acha a raiz pelo
   diretório atual e usa a **cópia baixada** em `~/.jbang/mk8` (o zip do `main`). Os dados do dono
   ficaram lá, e não no clone de `~/.mk8`. Hoje o zip do `main` não tem Kiwi: numa instalação
   nova, o `kiwi` responde "no application 'Kiwi'".
2. **O `--update`** (citado no `Start.java`) apaga `~/.jbang/mk8` inteiro antes de baixar. Num
   Kiwi antigo, isso apaga os dados do dono. Já era assim antes; agora, além disso, deixa sem Kiwi.
3. **Rodar o instalador de novo** faz `git pull` em `~/.mk8`: os plugins do `projects/Kiwi` somem.
   Os dados, que são ignorados pelo git, ficam.
4. **O cache de pacotes fica dentro do clone:** o MK8 clonado em `~/.mk8` contém `~/.mk8/cache`.
   E um `~/.mk8` que só tem o cache (de quem já usou `mk8 new` a partir de outro clone) faz o
   script achar que o MK8 já está instalado.
5. **A página `/install` e o zip** mandam rodar `projects/Kiwi/Start.java`.

### Decisões propostas

- **Onde fica.** A plataforma em `~/.mk8/platform`, um clone da última tag, ao lado de
  `~/.mk8/cache`, que já é o padrão do `RegistryClient`. A instância em
  `~/.mk8/platform/projects/kiwi`. Isso separa o código do cache e evita, no Windows, a colisão de
  `kiwi` com o `Kiwi` de uma instalação antiga.
- **Qual versão.** A última tag `vX.Y.Z` (`git ls-remote --tags`), em detached HEAD; nunca o `main`.
- **O git passa a ser obrigatório.** A plataforma muda por `fetch` + `checkout`. No Windows, o
  script instala o git por `winget` (`Git.Git`), como já faz com o Java; no Linux e no macOS, pede
  que o usuário instale. O caminho do zip sai dos scripts.
- **Dois comandos**, em `~/.kiwi/bin` no Windows (no PATH do usuário, como hoje) ou em
  `~/.local/bin`:
  - `mk8`: entra na pasta da plataforma e roda `jbang launcher/mk8.java`. Assim `new`, `apps`,
    `recipes`, `onboard`, `health`… funcionam de qualquer pasta;
  - `kiwi`: o mesmo que `mk8 start kiwi`, e as flags passam.

  Como os dois entram na pasta da plataforma, a raiz é sempre a local, e a cópia de
  `~/.jbang/mk8` e o `--update` deixam de ser usados.
- **Atualizar é rodar o instalador de novo.** Se a plataforma já existe: `fetch --tags` e checkout
  da tag mais nova, desde que o clone esteja limpo; se não estiver, para e explica. A instância
  não é refeita. Os plugins se atualizam pelo próprio Kiwi (mk8-registry), não pelo instalador.
- **Testável sem tocar no usuário.** `MK8_HOME` (padrão `~/.mk8`) e `MK8_BIN` mudam onde as coisas
  ficam; `MK8_NO_PATH=1` não mexe no PATH. Servem para testes e para uso avançado.

### Fases

| Fase | O quê | Aceite |
|---|---|---|
| R1 | **Segurança do Boot (MK8).** O `BootHelper.download` recusa apagar `~/.jbang/mk8` quando há ali uma aplicação com dados do dono (`.env`, `mind/` ou `data/`) e diz como reinstalar. O `--update` sai da documentação do template. Teste novo | um `--update` sobre uma cópia com dados não apaga nada |
| R2 | **Scripts (mk8-tools).** `install.ps1` e `install.sh` seguindo as decisões: pré-requisitos (Java 21, JBang, git); a plataforma em `MK8_HOME/platform`, na última tag; `mk8 new kiwi kiwi`; os comandos `mk8` e `kiwi`; o PATH. Rodar de novo atualiza. No `curl \| bash`, o `mk8 new` lê `</dev/tty`; sem terminal, o onboarding fica para a primeira partida | com `MK8_HOME` e `MK8_BIN` temporários e `MK8_NO_PATH=1`, o Windows real e um Linux em Docker (`eclipse-temurin:21`) chegam a um Kiwi montado e verificado; a segunda execução só atualiza |
| R3 | ~~Migração~~ — **cortada pelo dono (2026-12-13):** o MK8 está em desenvolvimento; quem usa reinstala. Os scripts recusam uma instalação antiga (`~/.mk8` com `.git`) e dizem como reinstalar: tirar a pasta do caminho, guardando o que quiser do `projects/Kiwi`, e rodar de novo. O Boot diz o mesmo sobre uma cópia com dados em `~/.jbang/mk8` | — |
| R4 | **Página e zip (mk8-tools).** A `/install` (EN/PT): o comando único e o que ele faz (onde instala, `kiwi` e `mk8`, como atualizar, como reinstalar). A aba do zip vira "manual": `git clone --branch <tag>` + `jbang mk8 new kiwi kiwi`. O `/download/mk8-kiwi.zip` redireciona para `/install` e continua contando. O `ApiIntegrationTest` é atualizado | suíte do site verde |
| R5 | **Docs do MK8.** README e User Manual EN/PT, §2: a instalação em um comando vem antes do `git clone`, que fica como o caminho de quem desenvolve; o Kiwi em `~/.mk8/platform/projects/kiwi`; os comandos `kiwi` e `mk8` | DocExamples verde; nenhum doc contradiz o instalador |
| R6 | **Aceite e deploy.** Os scripts pegam a última tag, então a R1 precisa estar numa tag nova (`v1.0.1`) **antes** do deploy dos scripts: merge e push do MK8 com a tag (**sim do dono**); depois merge e deploy do mk8-tools (**sim do dono**); por fim, uma rodada contra o site real numa pasta temporária no Windows e no Docker | uma máquina limpa chega a um Kiwi rodando com um comando |

Ordem: R1 → R2 → R4 → R5 → R6 (sem R3). Até a R6, o instalador no ar continua quebrado (são 4
downloads até hoje).

**R1 — feita (2026-12-13).**
- `BootHelper.ownerData` lista as aplicações da cópia baixada (`~/.jbang/mk8`) que guardam dados do
  dono: um `.env`, uma `mind/` ou uma `data/` com conteúdo (só logs, ou uma `data/` vazia, não
  contam).
- `refuseToReplace` roda antes de baixar: com dados, o Boot para, diz o que achou e onde, e aponta
  a página de instalação para reinstalar. Nada é baixado nem apagado. O Boot mostra a mensagem sem
  stack trace.
- O `--update` saiu do `Start.java` do template e ficou documentado só para as demos remotas.
- O `tests/Setup.java` também refaz o `t-kiwi` quando o `Start.java` do template muda.

Testes: Security 22 (teste novo), Generator 11, Onboard 7, TelegramSetup 6, Recipe 5,
DocExamples 7, Smoke OK.

**R2 — feita (2026-12-13).**
- **Os scripts** (mk8-tools `61069c2`): `install.ps1` e `install.sh` viraram arquivos em
  `src/main/resources/install/`, servidos como estão. Eles:
  - conferem Java 21+, git e JBang (no Windows, Java e git por winget; um JBang já instalado é
    achado em `~/.jbang/bin`);
  - põem a plataforma em `~/.mk8/platform`, na última tag (`git ls-remote`), clonando e depois
    fazendo checkout da tag (o clone direto numa tag anotada avisa "is not a commit");
  - rodam `mk8 new kiwi kiwi`: com terminal, o onboarding (`</dev/tty` no `curl | bash`); sem
    terminal, `--no-onboard`, e o Kiwi pede as chaves na primeira partida;
  - criam `mk8` e `kiwi`, que rodam dentro da plataforma;
  - rodando de novo, atualizam para a tag mais nova e mantêm o Kiwi;
  - recusam, com aviso, uma instalação antiga: quem usa reinstala (a R3 foi cortada).
- **Duas correções no MK8**, que a `v1.0.1` precisa levar:
  - `f11bef2`: o `RegistryClient` tenta de novo um GET em 502/503/504 ou numa falha de conexão (3
    vezes, esperando 2 s e depois 4 s). No Docker, um 502 passageiro do site desfez o `mk8 new`;
  - `1b56d94`: na verificação do `mk8 new`, um caso que falha num plugin com passo de preparação
    (`setup`: navegador, token, cofre) vira aviso, com "rode o onboarding", em vez de desfazer o
    app. Num Linux sem navegador, o Kiwi nunca era montado.

  GeneratorTests 13, com dois testes novos.
- **Aceite:**
  - Windows: PowerShell 5.1 como `iex`, pastas temporárias, PATH intocado. Instalação em 2m43s,
    segunda execução, atualização da `v1.0.0` para uma tag de teste, `mk8` a partir de outra
    pasta, o Kiwi sobe;
  - Linux: `eclipse-temurin:21` no Docker, via `cat | bash`. Instalação com 4 avisos de navegador
    (`tool-browser`, `tool-render`), segunda execução, os comandos, o Kiwi sobe;
  - suíte do site verde.
- **Para a R6:** o `VERSION` ainda diz `1.0.0`, e precisa ir a `1.0.1` com a tag.
- **No mesmo branch do mk8-tools** há commits do dono (página inicial e passos de instalação,
  `/tokens`, `/admin`, e as asserções antigas do instalador mantidas no `ApiIntegrationTest`). A
  R4 parte deles.

**R4 — feita (2026-12-13), sobre a página que o dono evoluiu** (mk8-tools `b8f354e`). Mudou só o
que o instalador novo deixou desatualizado, em EN e PT:
- o git entra nos pré-requisitos;
- a aba do zip vira "Manual (git)": a última tag e `jbang mk8 new kiwi kiwi`, com os mesmos ids de
  aba;
- "o que o instalador faz": `~/.mk8/platform` na última versão, o Kiwi montado e verificado pela
  receita, os comandos `kiwi` e `mk8`, rodar de novo atualiza;
- o primeiro boot com `kiwi` e `mk8`;
- as demos rodam a partir de `~/.mk8/platform`;
- troubleshooting: PATH no macOS/Linux, navegador, instalação antiga.

O `/download/mk8-kiwi.zip` continua contando e leva à `/install`. O `ApiIntegrationTest` confere a
página e o link. Suíte do site 25/25; a página foi vista renderizada num site local (EN, PT e a aba
manual).

**R5 — feita (2026-12-13).**
- **README igual à página inicial do mk8.tools** (pedido do dono), com referências ao site: o
  mascote, a chamada e o texto de abertura, os links (instalar, plugins, receitas, arquitetura), a
  instalação em um comando, os três passos de "Step-by-Step Installation", os plugins e as
  receitas no site, e a tabela de documentação.
- **CONTRIBUTING:** o conteúdo técnico que estava no README foi para lá, inteiro, na seção
  "Developing MK8": a figura e as três camadas (com `projects/<app>` gerado por receita), as demos,
  as variáveis, as garantias, a estrutura e os testes. Os cabeçalhos desceram um nível.
- **User Manual EN/PT, §2:** "Em um comando" (o instalador, `~/.mk8/platform`, os comandos `kiwi`
  e `mk8`, rodar de novo atualiza, uma instalação antiga se reinstala) antes de "À mão (um clone
  do MK8)".

DocExamples 7/7 (links e âncoras, inclusive do CONTRIBUTING).

**R6 — feita (2026-12-13). M7 concluída.**
- MK8 `VERSION` 1.0.1, `feat/instalador` → `main` (fast-forward), tag `v1.0.1`, push (`34afc4e`).
- mk8-tools: o dono fez o merge e o deploy das R2/R4 com as evoluções dele.
- O aceite contra o site real achou um defeito: num shell novo, o JBang recém-instalado em
  `~/.jbang/bin` não está no PATH, e o `mk8` morria com `jbang: not found`. A plataforma inicia o
  kernel e cada plugin por `jbang`, então os wrappers passaram a pôr a pasta do JBang na frente
  do PATH; no `mk8.cmd` o PATH muda dentro do `setlocal`, e `call jbang` garante o `popd` e o
  código de saída. O kernel ficou intocado. Publicado no mk8-tools `360f0f9`.
- Aceite final contra https://mk8.tools, do zero, com os comandos rodando num shell sem JBang no
  PATH:
  - Windows (PowerShell 5.1, pastas temporárias): Kiwi com 38 casos; `mk8 version` 1.0.1;
    `mk8 apps`; o boot registra `system.workflow.submit`; rodar de novo responde "up to date" e
    mantém o Kiwi.
  - Linux (Docker `eclipse-temurin:21`): Kiwi com 34 casos mais os 4 avisos do navegador; o resto
    igual ao Windows.

## Modo família publicado (2026-12-15)
MK8 1.0.3 (tag `v1.0.3`): política de acesso, recusa por tag, helpers da plataforma atualizados a
cada início. No mk8.tools: 26 plugins (os 6 novos — `family`, `family-care`, `family-decide`,
`tool-lists`, `tool-vision`, `google-calendar` — e 20 versões novas, incluindo `mk8-registry`
1.5.1) e as receitas `kiwi` 1.1.0 e `family` 1.0.0. Aceite num clone limpo: `mk8 new kiwi` (37
plugins, 46 casos) e `mk8 new family` (33 plugins, 40 casos) montam do site. `tests/Setup.java`
monta a `t-kiwi` da união das receitas `kiwi` e `family`. Registro completo em
[kiwi/family-publicacao-plano.md](kiwi/family-publicacao-plano.md) §9.

## Manuais das receitas (2026-12-15)
Cada receita oficial tem o seu manual de uso, em inglês, ao lado do JSON: `recipes/kiwi.md` e
`recipes/family.md` (o que vem, instalação, chaves, uso do dia a dia, solução de problemas e os
comandos de verificação usados no aceite). Vai **dentro do pacote da receita** no mk8.tools: o
`POST /api/recipes` em multipart leva `recipe` e `readme`; o site o guarda com a versão e o mostra
na página da receita (seção Manual e uma janela de leitura). O JSON que o gerador baixa não muda —
um campo novo nele quebraria todo MK8 1.0.x, que recusa campos desconhecidos. Como uma versão
publicada não muda, os manuais vêm em versões só de documentação, com os mesmos plugins: `kiwi` 1.1.1 e
`family` 1.0.1 (prompts ainda em português), depois `kiwi` 1.1.2 e `family` 1.0.2, com o documento todo em
inglês — os pedidos de exemplo também.
`RecipeTests` exige o manual de cada receita oficial, dentro dos limites do site e citando cada
plugin.

## Receita `kiwi-base` (2026-12-15)
Um Kiwi limpo, ponto de partida das receitas especializadas: `recipes/kiwi-base.json` 1.0.0, 17
plugins com as mesmas versões da `kiwi` 1.1.2 — plataforma (`budget`, `context`, `heartbeat`,
`workflow`, `triage`, `mk8-registry`), `vault`, `plugin-installer`, `console`, `dashboard`,
`telegram`, `tool-datetime`, `tool-filesystem`, `tool-search`, `tool-browser`, e só dois agentes:
`assistant` (porta de entrada) e `researcher` (o destino mais comum das delegações; pede
`tool-search` e `tool-browser`). Nenhuma mudança no núcleo nem em plugin: o `team.md` já lê o time
do catálogo e manda relatar a lacuna, nunca chamar um colega ausente. Manual em
`recipes/kiwi-base.md`. `RecipeTests` confere a curadoria (o resto do time fica de fora), que todo
plugin é da `kiwi` e com a mesma versão (o auxiliar `pinnedAlike`, também usado pela `family`), e o
manual. A `t-kiwi` não muda: a `kiwi-base` é um subconjunto da `kiwi`.

Aceite (`Smoke --recipe kiwi-base`: 17 plugins, 52 capacidades, 14 casos) e numa conversa real com
uma cópia isolada: uma pesquisa vai ao researcher e volta com fontes; um objetivo de longo prazo e
um relatório (steward e writer ausentes) recebem "não há esse especialista; posso procurar no
catálogo", sem inventar; "instale o writer" mostra o plugin e pede confirmação, e depois do "sim"
o writer entra no time sem reiniciar e o relatório pedido sai do researcher para o writer, salvo
no workspace.

**Publicada (15/12/2026):** `kiwi-base` 1.0.0 no mk8.tools, enviada pelo dono com o próprio token
(`POST /api/recipes` em multipart, `recipe` e `readme`), depois de conferido que cada
`plugin@versão` dela está no site. O publicado é idêntico ao `recipes/kiwi-base.json` e a página
mostra o manual. Aceite num clone limpo da `main` (fc9deff), sem a cópia do repositório:
`mk8 new kiwi-base` montou do site (`recipeFrom: https://mk8.tools`, 17 plugins, 52 capacidades,
14 casos).

## Caminhos da aplicação (`app/`) e a agenda da noite (2026-12-15)
**O defeito.** O prefixo `mk8/` do `tool-filesystem` é a raiz do MK8, e quatro agentes liam os seus
arquivos por `mk8/projects/Kiwi/…`: os modelos do `writer`, os padrões de DAG do `planner`, o plugin
instalado no `modify` do `creator` e a busca de plugins do `troubleshooter` (a convenção do `coder`
também citava a pasta). Só funcionava numa aplicação chamada exatamente `Kiwi` — não em
`mk8 new kiwi meu-kiwi`, nem na `family`, nem no instalador em Linux (`projects/kiwi`). Nesta
máquina ficava escondido: a pasta antiga `projects/Kiwi` existe, e os agentes liam os modelos dela.

**A correção, sem tocar no núcleo nem em `agent/`.** `tool-filesystem` 1.4.0: o prefixo `app/` é a
pasta da própria aplicação, qualquer que seja o nome, somente leitura e com as mesmas exclusões do
`mk8/` (`mind/`, `data/`, `logs/`…; `workspace/app/…` continua sendo o workspace). `writer`,
`planner`, `creator`, `coder` 1.2.2 e `troubleshooter` 1.1.2 usam `app/`. Como `requires.plugins`
não tem versão, um desses agentes numa aplicação com o `tool-filesystem` antigo só não acha o
arquivo e segue sem ele; nas receitas os dois sobem juntos. Testes: `ToolsTests` (resolução de
`app/`, exclusões, somente leitura, e nenhum plugin da `t-kiwi` cita `projects/Kiwi` fora dos
READMEs) e um caso novo no `regression.json` (`app/Start.java`). Aceite ao vivo numa cópia sem a
família chamada `t-accept`: o writer leu `app/agents/writer/templates/tmpl-howto.md` e salvou o guia
no formato do modelo.

**A agenda.** `google-calendar` 1.1.1: a janela de envio (do horário até três horas depois) passava
da meia-noite para horários a partir das 21:00 e nunca valia; agora vai até a meia-noite
(`briefingDue`). `GoogleCalendarTests` ganhou o caso com horários fixos, e o teste do `tick` não
depende mais da hora em que roda.

**Publicação.** Os 7 plugins, empacotados da `t-kiwi` pelo empacotador do `mk8-registry` (cada
pacote difere do publicado só nos arquivos alterados e no `plugin.json`), enviados pelo dono com o
próprio token, cada SHA-256 igual ao do pacote; depois as receitas `kiwi` 1.1.3, `family` 1.0.3 e
`kiwi-base` 1.0.1. A `t-kiwi` remontada do site é idêntica, arquivo por arquivo, à editada. Aceite
num clone limpo da `main`, sem as cópias das receitas: `mk8 new kiwi` (37 plugins, 99 capacidades,
47 casos), `mk8 new family` (33 plugins, 113 capacidades, 41 casos) e `mk8 new kiwi-base` (17
plugins, 52 capacidades, 15 casos), todos de `https://mk8.tools` e com o `tool-filesystem` 1.4.0.
