# Manual de Comandos do MK8

[English](../en/COMMANDS.md) · Português

Todos os comandos do ecossistema MK8: o que cada um faz, as opções e um exemplo para copiar. O uso
do Kiwi no dia a dia está no [Manual de Uso](USER_MANUAL.md); o que pedir a ele, nos
[Exemplos de Pedidos](PROMPTS.md); como as capacidades se combinam, no
[Mapa de Capacidades](CAPABILITY_MAP.md).

Conferido no MK8 1.3.2. Nos exemplos, `kiwi` é o nome da sua aplicação em `projects/`.

| Eu quero… | Seção |
|---|---|
| Instalar ou atualizar o MK8 | [1](#1-instalar-e-atualizar) |
| Criar, configurar, iniciar e parar uma aplicação | [2](#2-o-comando-mk8) |
| Testar uma capacidade sem conversar com o agente | [3](#3-mk8-dev-testar-sem-a-tela) |
| Saber os comandos de dentro da conversa | [4](#4-comandos-dentro-da-conversa) |
| Rodar uma demonstração pequena | [5](#5-demonstrações) |
| Testar e publicar plugins | [6](#6-mk8-plugins-testar-e-publicar) |
| Rodar os testes da plataforma | [7](#7-testes-do-mk8) |
| Rodar o registro mk8.tools | [8](#8-mk8-tools-o-registro) |
| Usar as ferramentas do Enterprise | [9](#9-mk8-enterprise) |

## 1. Instalar e atualizar

O instalador confere Java 26+, git e JBang, põe a plataforma em `~/.mk8/platform` e cria os comandos
`mk8` e `kiwi`. Rodar de novo atualiza para a última versão.

No Windows (PowerShell):

```powershell
irm https://mk8.tools/install.ps1 | iex
```

No Linux e no macOS:

```bash
curl -fsSL https://mk8.tools/install.sh | bash
```

Depois disso, `kiwi` equivale a `mk8 start kiwi`, e `mk8 <comando>` equivale a `jbang mk8 <comando>`
na plataforma instalada.

| Variável (antes de instalar) | Para quê | Padrão |
|---|---|---|
| `MK8_HOME` | pasta da instalação | `~/.mk8` |
| `MK8_BIN` | pasta dos comandos `mk8` e `kiwi` | Windows `~/.kiwi/bin`; outros `~/.local/bin` |
| `MK8_NO_PATH=1` | não mexer no PATH | — |
| `MK8_REPO` | outro repositório de origem | o oficial |

## 2. O comando `mk8`

`jbang mk8 <comando> [<app>] [opções]` funciona em qualquer pasta dentro do MK8. Dentro da pasta de
uma aplicação, o nome pode ser omitido.

| Comando | O que faz |
|---|---|
| [`help`](#ajuda-versão-e-listas) | mostra a ajuda |
| [`version`](#ajuda-versão-e-listas) | mostra a versão da plataforma |
| [`apps`](#ajuda-versão-e-listas) | lista as aplicações de `projects/` |
| [`recipes`](#ajuda-versão-e-listas) | lista as receitas do mk8.tools |
| [`new`](#new-criar-uma-aplicação) | cria uma aplicação a partir de uma receita |
| [`onboard`](#onboard-chaves-e-configuração) | configura chaves e variáveis |
| [`builder`](#builder-configurar-numa-janela) | abre a janela de configuração |
| [`start`](#start-iniciar-e-conversar) | inicia com a tela de conversa |
| [`dev`](#3-mk8-dev-testar-sem-a-tela) | inicia sem tela e testa capacidades |
| [`stop`](#stop-parar) | para o sistema |
| [`health`](#health-está-tudo-de-pé) | mostra se está tudo de pé |
| [`report`](#report-como-o-time-trabalhou) | indicadores do time de agentes |
| [`inspect`](#inspect-o-que-cada-plugin-declara) | capacidades e eventos de cada plugin |

### Ajuda, versão e listas

```bash
jbang mk8 help
jbang mk8 version
jbang mk8 apps              # também: jbang mk8 list
jbang mk8 recipes           # todas as receitas
jbang mk8 recipes finance   # só as que contêm a palavra
```

`apps` mostra também a receita e a versão de onde cada aplicação veio.

### `new`: criar uma aplicação

```bash
jbang mk8 new kiwi kiwi              # a receita kiwi, na aplicação "kiwi"
jbang mk8 new kiwi@1.1.27 kiwi       # uma versão exata da receita
jbang mk8 new kiwi-base teste --offline --no-onboard
```

O nome usa letras minúsculas, números e traços, com 2 a 49 caracteres. A aplicação é montada numa pasta
provisória, compilada, iniciada isolada e testada; só depois aparece em `projects/<nome>`. Se algo
falha, nada fica pela metade.

| Opção | Efeito |
|---|---|
| `--recipe-file <arquivo>` | usa uma receita local |
| `--offline` | usa só o que já está em `~/.mk8/cache` (pode ser uma versão anterior da receita) |
| `--no-verify` | pula a compilação e os testes: segundos em vez de minutos, sem a garantia |
| `--no-onboard` | não oferece a configuração no final |

### `onboard`: chaves e configuração

```bash
jbang mk8 onboard kiwi            # pergunta só o que falta
jbang mk8 onboard kiwi --all      # pergunta tudo de novo
jbang mk8 onboard kiwi --check    # só confere; sai com 1 se faltar algo obrigatório
```

Grava o `.env` da aplicação e roda o passo de configuração de cada plugin que tem um: Telegram, cofre
e o navegador usado para ler páginas e gerar PDF.

### `builder`: configurar numa janela

```bash
jbang mk8 builder kiwi
```

Abre o MK8Builder: o mapa dos plugins, os modelos e textos dos agentes, as opções dos plugins de
sistema, as ferramentas, as chaves (nunca o valor) e a instalação de plugins. O que você muda vale no
próximo início; instalar, atualizar e remover exige a aplicação parada. Precisa de tela gráfica.

### `start`: iniciar e conversar

```bash
jbang mk8 start kiwi
jbang mk8 start kiwi --clean     # apaga os logs antes
```

| Opção | Efeito |
|---|---|
| `--clean` | limpa os logs |
| `--reset-memory` | **apaga o histórico das conversas** de todos os agentes; o que eles guardaram em arquivos de memória fica |
| `--no-onboard` | não oferece a configuração |
| `--strict-interceptors` | não inicia se um interceptor falhar ao carregar |
| `--inherit-env` | os plugins recebem todo o ambiente, e não só o que declaram; use só para diagnóstico |

### `stop`: parar

```bash
jbang mk8 stop
```

Para o sistema do `MK8_SOCKET` atual, com todos os processos dele. **Atenção:** o socket é um só por
máquina, se você não mudar `MK8_SOCKET`. O comando para o que estiver rodando nele, mesmo que você
escreva o nome de outra aplicação.

Funciona também quando o programa que iniciou o sistema caiu e o resto continuou rodando. Só encerra o que
é comprovadamente deste socket: se houver dúvida sobre qual processo é o kernel, não encerra nada, diz os
candidatos e sai com 1.

### `health`: está tudo de pé?

```bash
jbang mk8 health kiwi
```

Mostra as chaves definidas (sem o valor), se o kernel responde, as capacidades ativas e os arquivos do
workspace. Sai com 1 quando o kernel não responde.

### `report`: como o time trabalhou

```bash
jbang mk8 report kiwi
jbang mk8 report kiwi --since 2026-12-20
```

Lê os logs e mostra, por capacidade, chamadas, falhas e tempos; por agente, quem delegou. `--logs
<pasta>` lê os logs de outro lugar. Sem delegações registradas, avisa que ainda não há linhas `[TEAM]`.

### `inspect`: o que cada plugin declara

```bash
jbang mk8 inspect kiwi
```

Lê cada `plugin.json`, sem iniciar nada, e mostra a tabela de capacidades e quem publica e escuta cada
evento.

## 3. `mk8 dev`: testar sem a tela

```bash
jbang mk8 dev kiwi                                                    # inicia sem tela, até Ctrl+C
jbang mk8 dev kiwi --wait-ready --timeout 30                          # espera um sistema já iniciado
jbang mk8 dev kiwi --assert-capability chat.respond                   # a capacidade existe?
jbang mk8 dev kiwi --invoke tool.datetime.now '{"timezone":"America/Sao_Paulo"}'
jbang mk8 dev kiwi --invoke tool.compute '{"code":"System.out.println(7*6);"}'
jbang mk8 dev kiwi --prompt "qual a capital do Peru?"                 # a conversa inteira; usa o modelo
```

Se nada estiver rodando, `--prompt`, `--invoke` e `--assert-capability` iniciam a aplicação e a param
no fim. `--wait-ready` só espera.

| Opção | Efeito |
|---|---|
| `--timeout <s>` | espera máxima: 600 s em `--prompt` e `--invoke`, 60 s nas outras |
| `--clean` | limpa os logs antes |

Sai com 1 quando o tempo acaba sem resposta, quando não há assistente para o `--prompt` ou quando a capacidade
responde com erro, por exemplo `no provider for: nao.existe`. Uma opção sem o valor dela mostra o uso e sai com 2.
No PowerShell, mantenha o JSON entre aspas simples.

## 4. Comandos dentro da conversa

### No Console

| Comando | O que faz | Exemplo |
|---|---|---|
| `/help` | lista os comandos | `/help` |
| `/status` | resumo do sistema agora | `/status` |
| `/agents` · `/tools` · `/workflows` | agentes, ferramentas e tarefas em segundo plano | `/agents` |
| `/invoke <capacidade> [json]` | chama uma capacidade sem passar pelo agente (espera 15 s) | `/invoke tool.weather.get {"city":"Recife"}` |
| `/budget` | gastos e limites do dia | `/budget` |
| `/dashboard [open]` | endereço do painel; `open` abre no navegador | `/dashboard open` |
| `/multiline` (ou `"""`) | mensagem de várias linhas; termine com `"""` ou `/send` | `/multiline` |
| `/mode <vi\|emacs>` | teclas de edição; sem valor, alterna | `/mode vi` |
| `/theme <auto\|dark\|light>` | cores | `/theme dark` |
| `/history [termo]` | as últimas 25 mensagens, ou as que têm o termo | `/history relatório` |
| `/clear` | limpa a tela | `/clear` |
| `/reset` | começa uma conversa nova; a memória fica | `/reset` |
| `/cancel` | cancela a captura de um segredo ou o texto em edição | `/cancel` |
| `/quit` (ou `/exit`) | encerra | `/quit` |

`Tab` completa comandos, capacidades, `@agente` e arquivos do workspace. `Ctrl+R` procura no
histórico. `Ctrl+C` duas vezes encerra.

### No Telegram e nos outros canais

| Comando | O que faz |
|---|---|
| `/start` · `/help` | ajuda |
| `/pair <código>` | vincula a sua conta com o código que o Kiwi deu |
| `/reset` | conversa nova |
| `/cancel` | cancela a captura de um segredo |
| `/visto <código>` (ou `/seen`) | confirma que você viu um recado |

Com os plugins da família (receita `family`), há mais dois: `/entrar <código>` (ou `/join`), no
privado, para entrar na casa; e `/espaco <espaço>` (ou `/space`), num grupo, para ligá-lo a um espaço.

## 5. Demonstrações

Aplicações pequenas, cada uma com uma ideia. Rode uma por vez, com o Kiwi parado.

| Comando | O que mostra |
|---|---|
| `jbang projects/SimpleProject/Start.java` | o mínimo: kernel e plugins trocando eventos |
| `jbang projects/PluginProject/Start.java` | plugins iniciados pelo kernel |
| `jbang projects/InterceptorsProject/Start.java` | a pilha completa de interceptors |
| `jbang projects/BlackboardProject/Start.java` | estado compartilhado |
| `jbang projects/SupervisorProject/Start.java` | supervisão e reinício |
| `jbang projects/ChatAI/Start.java` | conversa com um modelo |
| `jbang projects/Agents/Start.java` | agentes que se chamam |
| `jbang projects/LogStorm/Start.java` | volume alto de eventos |

A primeira também roda sem baixar o projeto (com `--update` no fim, renova a cópia guardada em
`~/.jbang/mk8`):

```bash
jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/SimpleProject/Start.java
```

## 6. mk8-plugins: testar e publicar

Rode na raiz do repositório `mk8-plugins`, com o MK8 ao lado.

### Testar

```bash
jbang scripts/Test.java --mk8 ../MK8
jbang scripts/Test.java --mk8 ../MK8 --plugin tool-weather,tool-datetime --skip-smoke
```

`--plugin a,b` testa só esses; `--offline` não usa a rede; `--skip-smoke` pula o início completo;
`--verify-recipes` confere também as receitas. Há testes próprios em `tests/`, como
`jbang tests/NativeToolsTests.java`.

### Experimentar numa aplicação

```bash
jbang scripts/Lab.java --app teste --plugin tool-weather --mk8 ../MK8
```

Empacota como na publicação e troca a pasta do plugin na aplicação; os dados ficam. Use uma aplicação
de teste, parada.

### Publicar

```bash
jbang scripts/Publish.java --plugin tool-weather --dry-run   # simula: sempre primeiro
jbang scripts/Publish.java --plugin tool-weather
jbang scripts/Publish.java --changed --base origin/main
jbang scripts/Publish.java --recipe kiwi --dry-run
```

**Uma versão publicada não muda mais.** Sem `--dry-run`, o pacote vai para o mk8.tools. Outras opções:
`--token-file`, `--changelog`, `--dist`, `--registry`, `--repo-url`, `--skip-test`, `--offline`.
`Stage`, `StagedPublish` e `StagedVerify` são internos do `Publish`: não os chame direto.

## 7. Testes do MK8

Rode na raiz do MK8. `Setup` vem primeiro: monta a aplicação de teste `t-kiwi`.

```bash
jbang tests/Setup.java              # --offline: só o cache; --force: monta de novo
jbang tests/KernelTests.java        # qualquer outro tests/<Nome>Tests.java
jbang tests/Smoke.java --offline    # o sistema inteiro
```

| Para conferir | Testes |
|---|---|
| Kernel e segurança | `KernelTests`, `SecurityTests`, `AccessTests`, `PqTlsTests`, `PluginEnvTests`, `EnterpriseHooksTests` |
| Ferramenta `mk8` | `RecipeTests`, `OnboardTests`, `DevTests`, `BuilderTests`, `InstallerTests`, `RegistryTests`, `GeneratorTests` |
| Agentes e time | `AgentTests`, `AgentPluginsTests`, `ContextTests`, `DecideTests`, `EvolverTests` |
| Sistema | `WorkflowTests`, `BudgetTests`, `HeartbeatTests`, `TriageTests`, `CareTests`, `VaultTests`, `VaultSetupTests`, `McpTests`, `WorkspaceTests` |
| Canais e família | `ChannelTests`, `TelegramTests`, `TelegramSetupTests`, `GmailWatchTests`, `FamilyTests`, `ListsTests` |
| Ferramentas do Kiwi | `ToolsTests`, `KiwiToolsTests`, `RenderTests`, `VisionTests`, `BrowserActTests`, `BrowserRoutineTests`, `BrowserSeeTests`, `ChromiumSetupTests` |
| Documentação | `DocExamplesTests` |

`Smoke` exige o Kiwi parado. `RoutingEval` e `LoadEval` chamam o modelo de verdade e **custam
dinheiro**; limite com `jbang tests/RoutingEval.java --only 3`.

## 8. mk8-tools: o registro

O servidor do mk8.tools. Rode na raiz de `mk8-tools`, com Java 26 e Maven.

```bash
mvn -B test
mvn -B package
java -jar target/mk8-tools.jar
```

Os testes de visibilidade no PostgreSQL só rodam com `MK8_TEST_DATABASE_URL`. Consultas úteis:

```bash
curl https://mk8.tools/api/health
curl https://mk8.tools/api/plugins
curl https://mk8.tools/api/plugins/tool-weather
curl https://mk8.tools/api/recipes/kiwi
```

## 9. mk8-enterprise

Na raiz do `mk8-enterprise`. Os argumentos entre `<>` são seus.

| Comando | O que faz |
|---|---|
| `jbang tests/EnterpriseTests.java` | testes dos interceptors do Enterprise |
| `jbang tests/HardeningTests.java` | testes de proteção |
| `jbang tests/bench/BenchRunner.java` | a bancada com os quatro projetos lado a lado; exige Maven e o Kiwi parado |
| `jbang scripts/SyncCore.java --mk8 ../MK8` | compara com o núcleo do MK8; `--apply` copia |
| `jbang scripts/LicenseGen.java keygen --out-dir <pasta>` | gera as chaves de licença; guarde a privada fora do repositório |
| `jbang scripts/LicenseGen.java issue --org=<org> --tier=pilot --features=<lista> --days=90 --private-key=<arquivo>` | emite uma licença (`pilot`, `enterprise` ou `partner`) |
| `jbang scripts/VerifyAudit.java <arquivo ou pasta de logs>` | confere se a auditoria não foi alterada |

## Variáveis que mudam o comportamento

| Variável | Para quê |
|---|---|
| `MK8_SOCKET` | outro endereço do kernel: permite uma segunda instância |
| `MK8_DASHBOARD_PORT` | porta do painel |
| `MK8_STRICT_INTERCEPTORS` | o mesmo que `--strict-interceptors` |

Uma segunda instância precisa também das variáveis que separam os dados dela, todas juntas; o MK8 se
recusa a iniciar com só uma parte. O exemplo pronto está no
[README do launcher](../../launcher/README.md) e a tabela completa no
[Manual de Uso](USER_MANUAL.md).

## O que foi executado para este manual

Em 2026-12-27, no Windows: `help`, `version`, `apps`, `recipes`, `new` (com `--offline --no-verify
--no-onboard`), `onboard --check`, `dev` (sem tela, `--wait-ready`, `--assert-capability` e
`--invoke`), `health`, `report`, `inspect` e `stop`. Os demais foram conferidos no código, sem execução:
`start`, `builder`, os instaladores, `--prompt`, as demonstrações, os testes da seção 7, a publicação e
o Enterprise.
