# Manual de Uso

Como instalar, rodar e usar no dia a dia o MK8 e o Kiwi, seu assistente multiagente.
Não é preciso programar. Para construir seus próprios plugins, veja o
[Manual de Plugins](PLUGIN_MANUAL.md).

**Sumário**

1. [O que são o MK8 e o Kiwi](#1-o-que-são-o-mk8-e-o-kiwi)
2. [Instalação](#2-instalação)
3. [Os projetos de demonstração](#3-os-projetos-de-demonstração)
4. [Iniciar e parar o Kiwi](#4-iniciar-e-parar-o-kiwi)
5. [Conversar com o Kiwi](#5-conversar-com-o-kiwi)
6. [Primeira conversa: configuração guiada](#6-primeira-conversa-configuração-guiada)
7. [O que você pode pedir](#7-o-que-você-pode-pedir)
8. [Arquivos e o workspace](#8-arquivos-e-o-workspace)
9. [Segredos (chaves de API, senhas)](#9-segredos-chaves-de-api-senhas)
10. [Objetivos de longo prazo e o steward](#10-objetivos-de-longo-prazo-e-o-steward)
11. [Aprovações: você no controle](#11-aprovações-você-no-controle)
12. [Orçamento](#12-orçamento)
13. [Capacidades novas e melhoradas](#13-capacidades-novas-e-melhoradas)
14. [Ferramentas externas (servidores MCP)](#14-ferramentas-externas-servidores-mcp)
15. [Escolher o provedor de LLM](#15-escolher-o-provedor-de-llm)
16. [Monitoramento: dashboard, health, logs](#16-monitoramento-dashboard-health-logs)
17. [Onde o Kiwi guarda seus dados](#17-onde-o-kiwi-guarda-seus-dados)
18. [Variáveis de ambiente](#18-variáveis-de-ambiente)
19. [Solução de problemas](#19-solução-de-problemas)

---

## 1. O que são o MK8 e o Kiwi

O **MK8** é um microkernel: um processo pequeno (o *kernel*) por onde conversam muitos
processos independentes (os *plugins*), trocando eventos por um socket local. Há três tipos de
plugin:

| Tipo | O que é | Exemplos |
|---|---|---|
| **tool** | Faz uma coisa e responde; não raciocina | clima, busca na web, arquivos, data/hora |
| **agent** | Raciocina com uma LLM, chama tools, delega a outros agentes | assistant, researcher, writer |
| **system** | Infraestrutura | console, Telegram, workflows, orçamento, vault |

O **Kiwi** é o assistente completo construído sobre o MK8, montado de plugins publicados (seção 2): você conversa com o
**assistant**, que pesquisa, escreve, planeja, cria tools novas quando falta uma e, pelo
**steward**, acompanha seus objetivos de longo prazo. Tudo que é irreversível espera a sua
aprovação.

## 2. Instalação

### Em um comando

O instalador do [mk8.tools](https://mk8.tools/install) faz tudo o que vem abaixo: JDK 26+, git e
JBang quando faltam, a plataforma MK8 na última versão em `~/.mk8/platform`, o Kiwi montado a
partir da receita (`~/.mk8/platform/projects/kiwi`) e o onboarding, e dois comandos:

```powershell
irm https://mk8.tools/install.ps1 | iex             # Windows (PowerShell)
```
```bash
curl -fsSL https://mk8.tools/install.sh | bash      # macOS / Linux
```

- `kiwi` inicia o Kiwi (o mesmo que `jbang mk8 start kiwi` dentro de `~/.mk8/platform`);
- `mk8 <comando>` é o `jbang mk8 <comando>` de qualquer pasta: `mk8 onboard kiwi`, `mk8 apps`,
  `mk8 recipes`, `mk8 health kiwi`…

Rodar o instalador de novo atualiza o MK8 para a versão mais nova e mantém o Kiwi. Com ele, os
comandos deste manual são `kiwi` e `mk8 …` no lugar de `jbang mk8 …`. Uma instalação antiga em
`~/.mk8` (MK8 e Kiwi numa pasta só) não é migrada: tire-a do caminho, guardando o que quiser do
`projects/Kiwi`, e rode o instalador de novo.

### À mão (um clone do MK8)

Você precisa de:

- **JDK 26 ou mais novo** (`java -version`).
- **[JBang](https://www.jbang.dev/download/)** no `PATH` (`jbang version`).
- Para respostas reais do Kiwi: uma **chave de API de LLM**. Os agentes do Kiwi usam a
  OpenRouter por padrão (`OPENROUTER_API_KEY`); qualquer provedor compatível com OpenAI
  funciona (veja a [seção 15](#15-escolher-o-provedor-de-llm)).
- Opcional: `BRAVE_API_KEY` (busca na web) e um token de bot do Telegram (veja a [seção 5](#telegram)).

```bash
git clone https://github.com/gazolla/MK8.git
cd MK8
```

### Montar o seu Kiwi

O Kiwi não está no repositório: ele é uma **receita** no [mk8.tools](https://mk8.tools/recipes) —
quais plugins, cada um numa versão fixa. O `jbang mk8 new` o monta numa pasta sua em `projects/`
(fora do git); cada plugin vem do mk8.tools, com o SHA-256 conferido:

```bash
jbang mk8 new kiwi kiwi            # monta projects/kiwi com a última versão da kiwi, verifica e oferece o onboarding
jbang mk8 start kiwi
```

Antes de existir, a aplicação nova é verificada: cada plugin compila, ela sobe sozinha (ao lado de
um Kiwi que já esteja rodando), toda capacidade registra e os casos de regressão de cada plugin
passam. Se algo falha, nada fica em `projects/`. A primeira montagem baixa as dependências e compila
(alguns minutos); as partidas seguintes são rápidas.

```bash
jbang mk8 recipes                  # as receitas do mk8.tools (jbang mk8 recipes <busca>)
jbang mk8 new kiwi@1.0.0 meu-kiwi  # uma versão exata da receita, com outro nome
jbang mk8 apps                     # as aplicações, e a receita de onde cada uma veio
```

As receitas e os pacotes ficam em `~/.mk8/cache`, então da próxima vez o `--offline` monta sem rede.
`--recipe-file <arquivo>` usa uma receita sua; uma receita que ainda não está no mk8.tools usa a
cópia do repositório (`recipes/<receita>.json`).

As receitas oficiais: `kiwi` (o time todo, e-mail e as ferramentas), `family` (o Kiwi para uma
casa) e `kiwi-base` (um Kiwi limpo: o assistant e o researcher, busca na web, Telegram, o cofre
e o instalador de plugins — o resto se instala pela conversa, quando precisar). Cada uma tem o seu
manual ao lado, `recipes/<receita>.md`. O Google Calendar não vem em nenhuma delas: peça na conversa
"Instale o plugin google-calendar" e depois "Conecte minha agenda".

### O onboarding

Rode o onboarding (o da plataforma; ele lê os plugins do Kiwi): a chave da LLM, testada no
provedor; as variáveis dos plugins; depois o passo de preparação de cada plugin — o Telegram (token
conferido, seu id detectado por uma mensagem que você manda ao bot), os segredos do cofre (opcional:
o Kiwi também pode pedi-los no chat) e um navegador (Edge/Chrome, ou o Chromium do Playwright
baixado). Ele grava o `projects/kiwi/.env` (só do dono) e o cofre em `~/.kiwi/`. O `jbang mk8 new` o oferece
no fim; para rodar de novo:

```bash
jbang mk8 onboard kiwi             # interativo (--all: os segredos do cofre de todos os plugins, sem perguntar um a um)
jbang mk8 onboard kiwi --check     # só o que está configurado e o que falta
```

Você também pode definir a chave manualmente no seu shell (nunca a escreva em um arquivo do repositório):

```bash
export OPENROUTER_API_KEY=sk-or-...          # Linux / macOS
```
```powershell
$env:OPENROUTER_API_KEY = "sk-or-..."        # Windows PowerShell
```

Ao iniciar com `jbang mk8 start kiwi` sem `.env` e sem chave no ambiente, o Kiwi também oferece rodar o onboarding automaticamente antes de subir (`--no-onboard` pula essa pergunta).

## 3. Os projetos de demonstração

Cada pasta em `projects/` é um sistema completo. Elas mostram o MK8 funcionando antes de você
usar o Kiwi:

| Comando | O que você vê |
|---|---|
| `jbang projects/SimpleProject/Start.java` | Dois plugins crus trocando eventos |
| `jbang projects/PluginProject/Start.java` | Plugins construídos sobre o SDK |
| `jbang projects/InterceptorsProject/Start.java` | Uma tool, um agente e o cache/colapso de pedidos repetidos |
| `jbang projects/BlackboardProject/Start.java` | Plugins compartilhando dados pelo blackboard |
| `jbang projects/SupervisorProject/Start.java` | Um plugin que cai sendo reiniciado |
| `jbang projects/ChatAI/Start.java` | Um chat de terminal com uma LLM (precisa de chave) |
| `jbang projects/Agents/Start.java` | Um agente assistant no runtime compartilhado, com console (precisa de chave) |
| `jbang projects/LogStorm/Start.java` | Um dashboard JavaFX de teste de carga |

Eles também rodam direto do GitHub, sem clonar:
`jbang https://raw.githubusercontent.com/gazolla/MK8/main/projects/SimpleProject/Start.java`.

## 4. Iniciar e parar o Kiwi

```bash
jbang mk8 start kiwi                  # tudo + o console no terminal
jbang mk8 dev kiwi                    # sem console; fica no ar até Ctrl+C
jbang mk8 start kiwi --clean          # limpa os logs antes
jbang mk8 start kiwi --reset-memory   # esquece todas as conversas antes
jbang mk8 stop                        # para o sistema em execução
```

`jbang mk8` é o comando da plataforma (`launcher/`): funciona de qualquer pasta dentro do MK8 e recebe
o nome da aplicação (`jbang mk8 apps` lista as que existem); `jbang projects/kiwi/Start.java` faz o
mesmo que `jbang mk8 start kiwi`.

As opções se combinam (`--dev --clean`). O que acontece no boot:

- O kernel sobe e depois os plugins em camadas (system → tools → agents → console). Cada camada
  é compilada antes; o progresso fica em `projects/kiwi/logs/prebuild.log`.
- **Tools e a maioria dos agentes não sobem no boot**: eles iniciam no primeiro uso e param depois
  de alguns minutos ociosos. Por isso a primeira pergunta a um especialista demora um pouco mais.
- Roda um Kiwi por socket. Para rodar um segundo ao lado (por exemplo, para testes), dê a ele um
  socket próprio: `MK8_SOCKET=/tmp/kiwi2.sock`.
- O `Stop.java` para exatamente o sistema do `MK8_SOCKET` atual, com todos os seus processos.

## 5. Conversar com o Kiwi

O Kiwi tem dois **canais**. Os dois seguem as mesmas regras: cada conversa tem a sua sessão (o
seu histórico), e um canal só mostra as suas conversas.

### Console

`jbang mk8 start kiwi` abre o console. Digite e tecle Enter.

| Comando | Efeito |
|---|---|
| `/help` | Lista os comandos |
| `/reset` | Começa uma conversa nova (o assistant esquece o histórico desta) |
| `/cancel` | Cancela uma captura de segredo pendente |
| `/quit` | Sai (e para o Kiwi) |

São os mais usados. Os outros, como `/status`, `/budget`, `/history` e `/dashboard`, estão no
[Manual de Comandos](COMMANDS.md#no-console).

Um texto que comece com `/` e não seja um comando vai para o assistant como mensagem normal.

### Telegram

1. Crie um bot com o **@BotFather** (`/newbot`) e copie o token.
2. Inicie o Kiwi com o token e o **seu** id de usuário do Telegram:
   ```bash
   export TELEGRAM_BOT_TOKEN=123456:ABC...
   export TELEGRAM_ALLOWED_USERS=123456789        # ids separados por vírgula
   ```
   Não sabe o seu id? Inicie sem `TELEGRAM_ALLOWED_USERS` e diga ao Kiwi, no console, *"conectar o
   Telegram"*: ele dá um link que vincula a sua conta, sem reiniciar. Ou mande qualquer mensagem ao
   bot: ele responde 🔒 com o seu id, para você acrescentar à lista e reiniciar.
3. Converse com o bot. Os mesmos `/help`, `/reset` e `/cancel` funcionam lá.

O acesso é **negado por padrão**: só os ids listados chegam ao Kiwi. `TELEGRAM_ALLOWED_USERS=*`
abre o bot para qualquer pessoa — não faça isso: os agentes podem instalar plugins e ler o seu
vault.

Os arquivos que o Kiwi produz durante o seu pedido chegam no Telegram junto com a resposta
(imagens como foto). O que o Telegram não mostra como está chega convertido pelo `tool.render`: um
gráfico ou diagrama (`.svg`, `.mmd`, `.vl.json`) como imagem, um documento (`.md`, `.html`) como PDF
junto com o original. As cópias convertidas ficam em `workspace/.chat/`; se a conversão falhar, vai o
original.

> Mantenha o token em segredo. Se vazar, use `/revoke` no @BotFather e passe a usar o novo.

## 6. Primeira conversa: configuração guiada

Na sua primeira mensagem o assistant oferece uma **configuração guiada** curta (você pode
recusar; peça depois com "/config" ou "quero mudar minhas preferências"):

1. **Sobre você** (`User.md`): nome, contexto, como prefere as respostas (idioma, tamanho,
   estilo), o que evitar. Daí em diante toda resposta segue essas preferências.
2. **A identidade do Kiwi** (`Soul.md`): missão, valores e regras rígidas. O assistant mostra um
   rascunho; ele só é salvo quando **você** aprova explicitamente ("aprovo", "ratifico").
   Quando uma versão nova do Kiwi traz regras novas para o Soul, o seu continua valendo; o
   assistant oferece mostrar só o que mudou, e as regras novas valem depois do seu "aprovo".
3. **Um objetivo de longo prazo** (opcional), entregue ao steward ([seção 10](#10-objetivos-de-longo-prazo-e-o-steward)).

Depois, conte fatos duradouros ("prefiro respostas curtas", "moro em Curitiba") e ele os
registra; pedidos pontuais não são registrados.

## 7. O que você pode pedir

Peça com as suas palavras. O assistant decide quem envolver. Os [Exemplos de Pedidos](PROMPTS.md)
trazem pedidos prontos para cada parte do Kiwi, com o que cada um deve fazer.

| Você pede | Quem trabalha |
|---|---|
| Um fato rápido, a hora, o clima, a cotação de uma cripto | o assistant com uma tool |
| "Me avise daqui a 20 minutos para …", "me lembre amanhã às 8h de …" | o assistant agenda um **lembrete único**: na hora, chega uma nota "⏰ Lembrete: …" em todas as conversas, e o lembrete se apaga |
| "Pesquise X e me dê as fontes" | o **researcher** (busca, navegador) |
| "Escreva um artigo/relatório sobre X" | o **writer** (salva um arquivo Markdown no workspace) |
| Uma tarefa com várias etapas | o **planner** a transforma num workflow (um DAG de etapas, algumas em paralelo) |
| "Crie uma tool que …" | o **creator** gera, revisa, testa e instala um plugin novo ([seção 13](#13-capacidades-novas-e-melhoradas)) |
| "Leia minhas notas em …" | um servidor MCP externo, quando configurado ([seção 14](#14-ferramentas-externas-servidores-mcp)) |
| Um trabalho de semanas ou meses: "acompanhe X até …", "me avise quando …" | o **steward**, como objetivo ([seção 10](#10-objetivos-de-longo-prazo-e-o-steward)); se não estiver claro que você quer acompanhamento contínuo, o assistant pergunta antes |

Tarefas longas continuam em segundo plano: você recebe uma mensagem de "ainda trabalhando", e a
resposta chega na mesma conversa quando ficar pronta, então dá para fazer perguntas sobre ela
depois.

Enquanto um pedido roda, a linha de status mostra quem está trabalhando nele — "🔄 assistant →
agent.research", "🔄 creator → agent.code.generate" — uma linha por passagem entre agentes, editada
no lugar (sem mensagens a mais). Quando algo falha, a resposta diz o que falhou e por quê, nas
palavras do agente que recusou, e o que ele recomenda.

**Quando o caminho direto não dá.** Se nada no Kiwi atende o pedido como ele é, ou se um
especialista ou uma tool falha, o assistant não responde "não consigo" sozinho. Ele diz "Não deu
do jeito direto; estou procurando outro caminho" e passa o problema ao **troubleshooter**, que
trabalha em segundo plano: corrige a entrada, tenta outra tool ou combina capacidades (no máximo
duas tentativas, só passos reversíveis). A resposta chega na mesma conversa e é sempre uma de três:

| Resultado | O que significa |
|---|---|
| resolvido | ele achou outro caminho e fez (ex.: tentou de novo a previsão com o nome certo da cidade) |
| proposta | falta uma capacidade: ele diz o que criar e a frase para pedir ("crie uma tool que …") |
| precisa de você | só você resolve (uma chave, uma conta, um pagamento), ou é impossível: ele diz o passo exato ou o motivo, e a melhor alternativa |

Ele nunca manda nada a outras pessoas, não apaga seus arquivos, não gasta dinheiro, não cria nem
altera capacidades e não mexe em configuração ou segredos: isso ele só propõe.

**Mudar um plugin instalado.** "Altere o plugin do telegram para …" vai direto ao criador de
plugins, sem pedir aprovação antes, **em segundo plano**: o assistente responde "Estou cuidando
disso", a conversa fica livre, a linha de status mostra cada passo e o resultado chega na mesma
conversa. O criador lê o código atual, gera a versão nova (pesquisando o que faltar, até três
abordagens), roda a suíte de regressão e devolve uma **proposta com diff** e as suposições que
fez. Nada é instalado até você dizer "aplique a proposta p-…". Se a tentativa falhar, o
troubleshooter corrige o pedido e pede ao criador uma nova proposta (uma vez); você só é chamado
para o que depende de você.

**Problemas em segundo plano: incidentes numerados.** Quando algo falha sem ninguém esperando (uma
rotina, um plugin, um erro do sistema), a **triagem** abre um incidente com número e avisa:

| Nota | Quando |
|---|---|
| `🔧 #12 A rotina X falhou: … Estou cuidando.` | uma rotina falhou; o troubleshooter vai tentar consertar (no máximo 2 vezes por dia) |
| `✅ #12 Resolvido: …` · `💡 #12 Proposta: …` · `⚠️ #12 Precisa de você: …` | como o incidente terminou |
| `⚠️ #13 Precisa de você: falta a variável X …` | um problema conhecido que só você resolve (chave ou programa faltando, outro Kiwi no mesmo bot, porta em uso): o passo exato, sem gastar LLM |
| `🔧 #14 dashboard: is down … Estou cuidando.` | um plugin caiu de vez, ou um erro desconhecido: o troubleshooter lê o log, reinicia o plugin uma vez se for passageiro e confere |
| `⏸️ #12 A rotina X foi suspensa` | três falhas seguidas |
| `🔔 #15 Uma aprovação vence às 14:00: …` | uma aprovação pendente vence em menos de 12 h (lembra uma vez) |
| `🛡️ #16 O kernel bloqueou X pedido por Y 3 vezes hoje …` | o mesmo bloqueio de segurança repetido; nunca é contornado |
| `📊 #17 O orçamento de hoje de steward acabou …` | um limite diário atingido (só no nível detalhado) |

Falhas passageiras (limite do provedor, rede, arquivo em uso) só viram aviso se repetirem 3 vezes
no dia. O mesmo problema repetido não abre outro incidente: soma no mesmo #N. Com a triagem rodando, ela
substitui o aviso cru `⚠️ fonte: mensagem` de antes; se ela parar, o aviso cru volta. Pergunte
**"quais problemas estão abertos?"** ou **"como está o #12?"** a qualquer momento. Quanto você
ouve é com você: **"quero saber de tudo dos problemas"** (detalhado, inclui cada etapa),
**"avisos normais"** (padrão: abertura, fechamento e o que precisa de você) ou **"só me avise
quando precisar de mim"** (mínimo).

**Saúde.** Na partida a triagem confere o que o Boot achou (uma chave de LLM faltando vira `⚠️ #N
Precisa de você` na hora, e fecha com ✅ quando some na partida seguinte) e, a cada 15 min, varre
plugins parados, workflows rodando há mais de 1 h (vão ao troubleshooter), aprovações vencendo,
orçamentos esgotados e bloqueios de segurança. Pergunte **"como está o sistema?"** para o resumo.
Quando um problema do sistema terminou em "precisa de você", diga **"aprenda o #N"**: na próxima
vez a resposta vem na hora, sem gastar LLM (**"ignore isso daqui pra frente"** silencia;
**"esqueça o que aprendeu do #N"** desfaz).

## 8. Arquivos e o workspace

- Tudo que os agentes escrevem vai para **`projects/kiwi/workspace/`**; eles não podem escrever
  em outro lugar. Podem *ler* o repositório, para entender o sistema, mas não o estado privado do
  Kiwi: `mind/`, `data/` (exceto o diff de uma proposta), `logs/`, os rascunhos em `scratch/` e
  arquivos `.env`.
- Um e-mail só anexa arquivos do workspace e vai para exatamente um destinatário.
- As tools que abrem uma URL (navegador, RSS) só alcançam a internet pública; nunca `localhost`
  nem a sua rede local.
- No Telegram, os arquivos produzidos durante o seu pedido são enviados a você; no console, o
  caminho é mostrado.
- O **steward** nunca escreve direto no seu workspace: os arquivos dele vão para a pasta de
  rascunho dele, `projects/kiwi/scratch/steward/`, e só chegam ao seu workspace quando você aprova
  ("traga o rascunho do steward" também funciona).

## 9. Segredos (chaves de API, senhas)

Quando uma tool precisa de um segredo (uma senha SMTP, uma chave de API), o Kiwi pede com 🔐.
**A sua próxima mensagem é o segredo**: ela vai direto para o vault criptografado
(`~/.kiwi/secrets.enc`, AES-256-GCM), é apagada do chat quando possível e **nunca é mostrada à
LLM**. Mande `/cancel` para desistir. Em seguida o assistant tenta de novo o que precisava dele.

A tool de e-mail pede dois segredos na primeira vez: `EMAIL_SMTP_USERNAME` (o endereço remetente)
e `EMAIL_SMTP_PASSWORD` (a senha de app dele). A busca na web lê `BRAVE_API_KEY` do ambiente ou,
se não estiver lá, do vault.

**A chave do cofre** fica em `~/.kiwi/vault.key`. Em texto simples, quem copiar a pasta abre o cofre.
A partir do `vault` 1.6.0, o sistema pode guardar essa chave para a sua conta: DPAPI no Windows,
Keychain no macOS, Secret Service no Linux com área de trabalho (precisa do comando `secret-tool`).
No Windows, uma chave nova já nasce protegida. Para proteger uma que já existe, rode
`jbang mk8 onboard <app>` e responda `y` à pergunta "Protect it now?" (Enter = não). Antes, saiba que:

- todo projeto que usa essa pasta precisa do `vault` 1.6.0 ou mais novo: um antigo deixa de abrir o cofre;
- a chave só abre nessa conta do computador: em outro, ou ao reinstalar o sistema, cadastre os segredos de novo;
- ela não protege contra um programa rodando na sua própria conta, nem as cópias antigas da pasta.

**Em servidor ou Docker**, guarde a chave fora da pasta, na variável `KIWI_VAULT_KEY` (32 bytes em
base64, por exemplo de `openssl rand -base64 32`). Defina-a antes de guardar o primeiro segredo: com
outra chave, um cofre que já existe não abre. Para um que já existe, use o conteúdo da `vault.key`
em texto simples e depois tire o arquivo da pasta.

## 10. Objetivos de longo prazo e o steward

O **steward** guarda seus objetivos de longo prazo e um diário do que foi tentado, decidido e
aprendido. Você pode ter **vários objetivos ao mesmo tempo**; cada um é nomeado pela sua
**Pasta** (que nunca muda) e fica em `mind/goals/<pasta>.md`.

| Diga | Efeito |
|---|---|
| "Novo objetivo: …" / "Quero alcançar …" / "Acompanhe X até …" | Registra o objetivo como um contrato de trabalho: o quê, até quando (**Prazo**), com que frequência (**Ritmo**), o que você recebe no fim (**Entregáveis**), o que vigiar (**Vigiar**) e marcos com data. O que você não disse ele propõe, marcado "(proposto)" |
| "Como vai o objetivo?" | Progresso pelos marcos datados, as últimas observações e o próximo passo proposto |
| "Traga o entregável" | Traz o entregável atual do rascunho do steward para o seu workspace |
| "O que já tentamos sobre X?" | Busca no diário |
| "Qual o próximo passo?" / "Monte um plano" | Um plano concreto, passo a passo |
| "Pause meu objetivo" / "Retome o objetivo" | Para / retoma o trabalho em segundo plano |
| "Mais um objetivo: …" / "Além disso, quero …" | Cria outro objetivo, com Pasta própria, sem mexer nos atuais |
| "Como vão meus objetivos?" | Uma linha por objetivo (Pasta, estado, próximo marco) |
| "Pause a viagem" / "Como vai o blog?" | O pedido vale só para aquele objetivo; se não ficar claro qual, o assistant pergunta |
| "Quais rotinas estão rodando?" | As rotinas (coletas fixas que rodam sozinhas, sem LLM): nome, horário, última execução |
| "Pare a rotina X" | Apaga a rotina |
| "Pode encerrar" / "Encerre o objetivo" | Conclui: versão final do entregável, reflexão final, objetivo arquivado |

Enquanto o objetivo está ativo, o steward trabalha no **Ritmo** do objetivo ("diário às 08:00",
"semanal", "a cada 6 horas"): no fim de cada ciclo ele anota no arquivo do objetivo a linha `Próximo ciclo:
AAAA-MM-DDTHH:MM`, e o **heartbeat** não o acorda antes disso — esperar não gasta orçamento nem
LLM. Você pode editar a linha à mão para adiantar ou adiar. Sem a linha, ele roda no máximo uma
vez por hora. Com vários objetivos, cada ciclo trabalha num só: o que está esperando há mais
tempo; os outros esperam a vez. Em cada ciclo ele pode dar **um passo pequeno e reversível** (pesquisa, consultas,
rascunhos na pasta dele) dentro do orçamento do dia. Ele trabalha primeiro no marco mais
urgente, guarda o que observa em `<pasta>/observacoes.csv` e o entregável como está em
`<pasta>/entregavel.md`, os dois no rascunho dele (`projects/kiwi/scratch/steward/`). Ele não
conversa com você: o assistant repassa o que importa. A exceção são **avisos curtos** — no
máximo 3 por dia —, só quando algo pede sua atenção: uma regra de Vigiar disparou, um marco foi
atingido ou vence em até 7 dias, ou há um bloqueio que só você resolve. Eles aparecem em todas
as conversas:

> 📌 steward: o preço do modelo X caiu para R$ 6.390 (loja Y). Peça o entregável se quiser decidir.

**Rotinas.** Quando o que vigiar é uma **consulta fixa** (a mesma ferramenta e os mesmos dados todo
período: uma cotação, um preço, o clima), o steward a transforma numa **rotina**: o motor de
workflows a roda sozinho no horário (diário às HH:MM ou a cada N horas), **sem LLM**, e anota a
linha em `<pasta>/observacoes.csv`. O ciclo passa a só **avaliar** o que a rotina coletou. Cada
execução passa pelo mesmo orçamento e pela mesma lista de capacidades do steward (nunca por uma
aprovação). Toda execução que falha chega a você como aviso ⚠️ (`workflow: routine X failed: …`,
com o motivo). Três falhas seguidas suspendem a rotina (outro aviso), e o steward a corrige ou
desiste e avisa; salvar a rotina de novo a retoma. Uma rotina que manda mensagem guarda o id do
chat (ex. `123456789`) como destino, que continua valendo depois de reiniciar o Kiwi ou de
`/reset`. Ao encerrar o objetivo, as rotinas dele são apagadas.

**Encerrar.** Quando todos os marcos estão feitos e o critério foi atingido, ou o Prazo passou,
o steward pergunta "posso encerrar?" num aviso; ele nunca encerra sozinho. Diga **"pode
encerrar"**: o objetivo fica `concluido` (sem mais ciclos), o steward escreve a versão final do
entregável e a reflexão final, as rotinas do objetivo são apagadas, e o arquivo do objetivo e o seu resumo vão
para `mind/arquivo/<data>-<pasta>/` (`Goal.md`, `Summary.md`); os outros objetivos seguem. Combinados e pedidos pendentes do objetivo são cancelados. O
**diário não é arquivado**: o próximo objetivo começa buscando nele os aprendizados dos
anteriores ("comparar preços em 3 lojas") e os usa nos marcos.

Responda ali mesmo ("e aí, compro?"): o assistant consulta o steward e responde.

## 11. Aprovações: você no controle

Tudo que é **irreversível** — enviar uma mensagem ou e-mail, colocar um arquivo no seu
workspace, instalar, gastar, criar uma capacidade nova, alterar uma existente — o steward só
**pede**. Você recebe uma notificação 🔔 em todas as conversas (console e Telegram):

> 🔔 steward pede sua aprovação (8204a4a8): …

Responda em qualquer canal: **"aprovo"** / "pode enviar" para aprovar, **"nego"** / "não faça
isso" para negar. Se houver vários pendentes, diga qual. Pergunte "o que está pendente?" para
listá-los. Uma aprovação vale para aquele plano exato, uma vez; pedidos pendentes expiram em 48 h.

**Combinado do objetivo.** Para não aprovar cada entrega, o steward propõe uma vez um
**combinado**: o que ele pode fazer sozinho, onde e até quando — por padrão, só colocar versões
do entregável em `workspace/<pasta do objetivo>/`, até o Prazo:

> 🔔 steward propõe um combinado (3f2a91c0), válido até 2026-12-24: …

Aprovado, cada entrega vira um arquivo novo com a data (`entregavel-AAAA-MM-DD.md`) sem nova
pergunta; qualquer coisa fora dele (outra pasta, outro destinatário) volta a pedir aprovação.
Criar ou alterar capacidades nunca entra num combinado. Pergunte "quais combinados estão
valendo?"; diga **"cancele o combinado"** para encerrá-lo na hora. Ele vale depois que você
aprovar a regra 2 nova do Soul (o assistant oferece a revisão).

## 12. Orçamento

O steward tem limites diários (ciclos, workflows, tarefas) e uma lista das capacidades que pode
usar sozinho. Os dois são aplicados fora do agente, pelo motor de workflows e pelo heartbeat;
então o steward não consegue ultrapassá-los, decida a LLM o que decidir. Os avisos 📌 também
contam (3 por dia). Pergunte "qual o
orçamento de hoje?" para ver o que foi usado e o que resta. Os limites ficam em
`projects/kiwi/system/budget/plugin.json`.

## 13. Capacidades novas e melhoradas

**Criar.** Peça "crie uma tool que …": o creator gera o código, manda revisar, compila e testa
num kernel isolado (**smoke test**) antes de instalar; uma tool quebrada nunca é instalada. A
capacidade nova já pode ser usada em seguida. Quando o steward percebe que falta uma tool, ou que
a mesma sequência de passos já foi feita 3 vezes ou mais, ele pede a sua aprovação para criar uma.
Se a criação falhar, ele pede **uma** segunda tentativa dizendo o motivo; se falhar de novo, avisa
você (📌) e não pede mais. Até a tool existir de fato, ela não é usada: `budget_status` a mostra
em `notCreated`, e um workflow que a cite é recusado.

**Melhorar (alterar uma existente).** São duas aprovações:

1. O creator só **propõe** a mudança. Ela precisa passar na **suíte de regressão** da tool (todos
   os casos que a versão antiga passou) e manter todas as capacidades que ela tinha. Você recebe
   um diff para revisar em `projects/kiwi/data/proposals/<id>/diff.txt` ("mostra o diff" pede ao
   assistant que o leia e resuma).
2. Aplicar a proposta é uma segunda aprovação. Ela é recusada se a versão instalada mudou nesse
   meio tempo; os testes rodam de novo; a versão substituída fica guardada em `previous/`, dentro
   da proposta. Se algo falhar, a versão instalada continua como estava.

## 14. Ferramentas externas (servidores MCP)

O Kiwi pode usar tools de qualquer servidor [MCP](https://modelcontextprotocol.io). Crie
`projects/kiwi/data/mcp.json` no formato usual dos clientes MCP:

```json
{
  "mcpServers": {
    "notas": {
      "command": "npx",
      "args": ["-y", "@modelcontextprotocol/server-filesystem", "C:/Users/me/Notes"],
      "tools": ["read_file", "list_directory", "search_files"]
    }
  }
}
```

| Campo | Significado |
|---|---|
| `command`, `args`, `cwd` | Como iniciar o servidor (stdio) |
| `env` | Variáveis entregues ao servidor |
| `envFrom` | Nomes de variáveis do Kiwi copiadas para o servidor (por exemplo, uma chave de API). A partir do MK8 1.0.6, libere também cada uma para o plugin `mcp`: `MK8_ENV_GRANT=mcp:NOME` no `.env` |
| `tools` | Só estas tools são conectadas (recomendado: as de leitura) |
| `tags` | Tags extras para as tools |
| `disabled` | `true` para manter a entrada sem iniciar o servidor |

Cada tool aparece como `mcp.<servidor>.<tool>` (por exemplo, `mcp.notas.read_file`). O servidor
recebe só um ambiente mínimo, sem acesso ao socket do Kiwi nem ao vault. Um servidor que cai é
reiniciado até 3 vezes. As tools MCP não estão na lista permitida do steward: usá-las em segundo
plano exige a sua aprovação.

## 15. Escolher o provedor de LLM

O `plugin.json` de cada agente tem um bloco `llm`. Para trocar de provedor, mude `provider` e
`model` e defina a variável da chave daquele provedor:

| `provider` | Variável da chave |
|---|---|
| `openrouter` (padrão no Kiwi) | `OPENROUTER_API_KEY` |
| `openai` | `OPENAI_API_KEY` |
| `anthropic` | `ANTHROPIC_API_KEY` |
| `gemini` | `GEMINI_API_KEY` |
| `nvidia` | `NVIDIA_API_KEY` |
| `groq` | `GROQ_API_KEY` |
| `mistral` | `MISTRAL_API_KEY` |
| `deepseek` | `DEEPSEEK_API_KEY` |
| `ollama` (local) | nenhuma |

Acrescente **fallbacks** para o agente continuar funcionando quando o provedor dele cair:

```json
"llm": { "provider": "openrouter", "model": "google/gemini-3.5-flash",
         "fallbacks": [ { "model": "meta-llama/llama-3.3-70b-instruct" },
                        { "provider": "groq", "model": "llama-3.3-70b-versatile" } ] }
```

As entradas são tentadas na ordem; uma que falha é pulada por 60 s; um fallback cuja chave não
está definida é ignorado.

## 16. Monitoramento: dashboard, health, logs

- **Dashboard**: <http://127.0.0.1:8080>, com plugins, capacidades, eventos, blackboard, logs e
  rastros de pedidos ao vivo. **Workflows** é o quadro da equipe: cada trabalho em segundo plano
  (criar ou alterar um plugin, um problema com o troubleshooter, uma tarefa de várias etapas) com
  suas tarefas e **quem está com ele agora e há quanto tempo** ("🔄 creator → agent.code.review · há 3 min"). Em loopback (`127.0.0.1`) valida `Host`/`Origin`; ao expor fora de
  `127.0.0.1` (ou definir `MK8_DASHBOARD_AUTH=required`) exige token efêmero por boot (`/?token=…`
  ou `Authorization: Bearer …`).
- **Health check**: `jbang mk8 health kiwi` verifica variáveis de ambiente,
  kernel, capacidades registradas e workspace.
- **MK8Builder**: `jbang mk8 builder kiwi` abre a aplicação em uma janela, com o Kiwi ligado ou não.
  O **Mapa** mostra os plugins em caixas; clique em um para ver os que ele usa. As outras abas trazem
  os agentes (modelo e prompt), os system (opções), as tools e as chaves (onde está cada uma, nunca o
  valor). Em **Chaves** você testa a chave da LLM, salva ou remove uma chave ou variável do `.env`;
  em **Agentes** você troca o modelo, os modelos reserva e o limite de tokens de cada agente, e
  edita os arquivos do prompt (`persona.md` e os outros), comparando com a versão do autor; você pode
  restaurar o original. Em **System** você altera as opções de cada plugin, com o README dele ao lado;
  um valor de outro tipo (texto no lugar de número, por exemplo) não é salvo. A janela confere o tipo,
  não se o valor faz sentido: isso está no README. Se uma atualização trocar a sua escolha, o Kiwi avisa
  ao iniciar e a janela mostra o botão **Reaplicar**. Tudo vale quando o Kiwi iniciar de novo.
  Em **Instalar**, com o Kiwi parado, você busca plugins no mk8.tools e instala, atualiza ou remove. O pacote
  é conferido (SHA-256), compilado e testado em uma cópia da aplicação, e só então a pasta é trocada; se algo
  falhar, nada muda. Os dados do plugin e as suas escolhas ficam guardados, mesmo ao remover. Plugins do núcleo,
  ou de que outro precisa, não são removidos. Abre em português ou inglês, conforme o sistema; troque em **Sobre**. Precisa de tela: em um servidor, use `onboard` e `health`.
- **Linha de comando** (com o Kiwi no ar):
  ```bash
  jbang mk8 dev kiwi --prompt "qual a capital do Peru?"     # pergunta ao assistant
  jbang mk8 dev kiwi --invoke tool.weather.get '{"city":"Lisboa"}'
  jbang mk8 dev kiwi --assert-capability chat.respond   # está registrada? Uma ferramenta se registra no primeiro uso
  ```
- **Logs**: `projects/kiwi/logs/` tem um arquivo por componente (`Assistant.log`,
  `Kernel.log`, …) com tudo o que ele imprimiu, inclusive erros e stack traces; o `system.log` põe
  numa linha do tempo só os componentes que usam a API `Log` (agentes e plugins de sistema).
- **Como a equipe está indo**: `jbang mk8 report kiwi [--since AAAA-MM-DD]` lê
  dos logs uma linha por delegação e mostra, por agente, quantos pedidos recebeu, quantos deram
  certo, foram negados na revisão, viraram relatório de falha, erro ou estouro de tempo, e quanto
  demoram; para a equipe, quanto tempo a conversa ficou presa esperando e a parcela de falhas. Um
  agente com metade das chamadas falhando é sinalizado — trocar o modelo ou reescrever o prompt é
  decisão sua.
- **Lições aprendidas**: `equipe/licoes.md` no seu workspace. Quando um caso precisou de mais de
  uma tentativa, o criador de plugins ou o troubleshooter acrescentam uma linha ("telegram: …
  → …"), e os dois a leem antes de agir — o mesmo erro não se repete. Você pode ler e editar; é o
  caderno da equipe, então nunca chega a você como arquivo na conversa.
- **Os problemas chegam até você**: o que o Kiwi não conseguiu resolver (uma chave ou um token
  recusado, um servidor MCP que não sobe, um plugin que cai seguidamente) aparece como
  **⚠️ origem: mensagem** em todas as conversas (console e Telegram), no terminal na partida, e vai
  para o steward, que o registra no diário (`bloqueio`) e propõe uma correção quando houver uma.

## 17. Onde o Kiwi guarda seus dados

| Caminho | Conteúdo | No git? |
|---|---|---|
| `projects/kiwi/mind/` | `Soul.md`, `User.md`, `Journal.md`, `Lessons.md` (lições da equipe), `goals/<pasta>.md`, `summaries/<pasta>.md`, índice do diário (um `Goal.md` antigo migra sozinho para `goals/`) | não |
| `projects/kiwi/data/` | conversas (`sessions-*.db`), workflows, orçamento, aprovações, incidentes (`triage.json`), `mcp.json`, propostas | não |
| `projects/kiwi/workspace/` | arquivos que os agentes produziram para você | não |
| `projects/kiwi/scratch/` | rascunhos dos agentes (steward) | não |
| `projects/kiwi/logs/` | logs | não |
| `~/.kiwi/` | vault criptografado e a sua chave | — |

Faça backup de `mind/`, `data/` e `~/.kiwi/` para preservar a memória do Kiwi.

## 18. Variáveis de ambiente

| Variável | Para quê |
|---|---|
| `OPENROUTER_API_KEY` (ou a de outro provedor) | Acesso à LLM |
| `BRAVE_API_KEY` | Busca na web (ou guarde-a no vault, [seção 9](#9-segredos-chaves-de-api-senhas)) |
| `TELEGRAM_BOT_TOKEN` / `TELEGRAM_ALLOWED_USERS` | Canal do Telegram / quem pode usá-lo |
| `MK8_SOCKET` | Socket do kernel (padrão `/tmp/mk8/kernel.sock`; `C:\tmp\mk8\kernel.sock` no Windows) |
| `MK8_DASHBOARD_HOST` / `MK8_DASHBOARD_PORT` | Endereço do dashboard (padrão `127.0.0.1:8080`) |
| `MK8_DASHBOARD_AUTH` / `MK8_DASHBOARD_CORS` | Modo de autenticação do dashboard (`required`\|`none`, automático se exposto além de loopback) e origem CORS permitida |
| `MK8_ENV_GRANT` | Libera para um plugin uma variável que o `plugin.json` dele não declara: `plugin:NOME`, separados por vírgula; `*:NOME` para todos. Sem isso, um plugin só recebe o que declara (`--inherit-env` na partida desliga a regra) |
| `MK8_BOOTSTRAP_SHA256` | SHA-256 opcional para o zip de bootstrap |
| `MK8_EXTRA_SOURCES` / `MK8_EXTRA_INTERCEPTORS` / `MK8_STRICT_INTERCEPTORS` | Interceptors extras do kernel, e `true` para não subir quando um deles não carrega ([como](CREATE_INTERCEPTOR.md#carregar-sem-editar-a-plataforma)) |
| `MK8_AUDIT_FILE` | Onde o `AuditInterceptor` opcional grava (padrão `<logs>/audit.jsonl`) |
| `MK8_REGISTRY_URL` / `MK8_REGISTRY_TOKEN` | Outro registro no lugar de `https://mk8.tools`, e o token que um registro privado pede |
| `MK8_PQ_TLS` | HTTPS pós-quântico (troca de chaves híbrida X25519MLKEM768) nas conexões que os agentes e os plugins abrem para a internet: ligado por padrão. Um servidor que não o conhece recebe o HTTPS comum, e os certificados são conferidos do mesmo jeito. `off` volta ao HTTPS do próprio Java. As páginas abertas no navegador usam o HTTPS do navegador |
| `MK8_MAX_MEMORY_SESSIONS` / `MK8_SESSION_PRUNE_INTERVAL` | Conversas que cada agente mantém na memória (padrão 1000, mínimo 16; as outras ficam em disco) e a cada quantas gravações ele limpa as antigas do disco (padrão 250; 0 desliga) |
| `MK8_HEARTBEAT_SECONDS` | De quanto em quanto tempo o heartbeat confere se é hora de um ciclo do steward (padrão 900, mínimo 10) |
| `MK8_BROWSER` | O navegador com que o `tool.render` desenha e o `tool.browser.fetch` (op:read) lê páginas e o `tool.browser.session` age: um canal (`msedge`, `chrome`) ou o caminho de um executável Chromium (padrão: Edge, depois Chrome) |
| `MK8_NET_ALLOW_PRIVATE` | `true` deixa as tools de navegador e RSS acessarem `localhost` e redes privadas (só para testar contra um servidor local) |
| `MK8_MIND_DIR`, `MK8_WORKFLOW_DB`, `MK8_BUDGET_FILE`, `MK8_TRIAGE_FILE`, `MK8_MCP_CONFIG`, `MK8_WORKSPACE_DIR`, `MK8_SCRATCH_DIR`, `MK8_SESSIONS_DIR`, `MK8_VAULT_DIR`, `MK8_LOGS_DIR` | Mudam de lugar os arquivos do Kiwi (útil para uma instância de teste) |

## 19. Solução de problemas

| Sintoma | Causa / solução |
|---|---|
| "a kernel is already running on …" | Outro Kiwi usa este socket: `jbang mk8 stop`, ou defina outro `MK8_SOCKET` |
| A partida mostra `[BOOT] WARNING: OPENROUTER_API_KEY is not set` e o Kiwi responde "I cannot reach my language model" | A chave da LLM não está definida *neste* terminal: defina-a (seção 2) e inicie de novo |
| As respostas dizem que o serviço de IA está indisponível | Id de modelo errado ou provedor fora do ar; acrescente `fallbacks` ([seção 15](#15-escolher-o-provedor-de-llm)); a causa fica em `logs/<Agente>.log` |
| O Kiwi responde "my language model provider refused the key" | A chave está errada, revogada ou sem crédito: corrija e inicie de novo |
| A partida mostra `[BOOT] Telegram: … ERROR: Telegram refused TELEGRAM_BOT_TOKEN` | O token do bot está errado ou foi revogado: pegue o atual no @BotFather |
| A partida mostra `… another program is reading this bot (409 …)` | Outro Kiwi (`jbang mk8 stop`) ou um webhook usa o mesmo bot |
| O Kiwi inicia e fica em silêncio | Ele nunca fala primeiro: mande uma mensagem. Os problemas que um plugin registra como `ERROR:` aparecem na partida; no Telegram, confira o `TELEGRAM_ALLOWED_USERS` |
| Uma nota `⚠️ #N Precisa de você: …` | A triagem reconheceu o problema (`system/triage/runbook.json`) e diz o passo; "como está o #N?" mostra o que aconteceu |
| A primeira resposta de um especialista é lenta | Ele é compilado e iniciado no primeiro uso; as chamadas seguintes são rápidas |
| Um plugin falha ao iniciar no Windows logo após o boot | Colisão no cache do JBang; o Boot tenta de novo duas vezes. Se persistir, rode de novo com `--clean` |
| Telegram: o bot responde 🔒 que só conversa com quem foi liberado | Se a conta é sua: diga *"conectar o Telegram"* no console e use o link, ou acrescente o id mostrado a `TELEGRAM_ALLOWED_USERS` e reinicie |
| O steward não faz nada | Objetivo pausado, nenhum objetivo ativo, ou o orçamento do dia acabou ("qual o orçamento de hoje?") |
| Uma tool criada "already exists" | O Kiwi nunca substitui uma tool em silêncio; peça para *melhorá-la* ([seção 13](#13-capacidades-novas-e-melhoradas)) |
| Ver o que aconteceu | `projects/kiwi/logs/system.log`, ou os rastros no dashboard |
