# Arquitetura do Sistema

Este documento descreve a arquitetura do microkernel MK8: as suas camadas, os seus componentes,
as responsabilidades de cada um e como eles interagem.

---

## A ideia central

O MK8 segue uma **arquitetura hub-and-spoke**: o Kernel é o centro, e cada plugin é um raio.
Nada fala diretamente com nada: toda comunicação passa pelo centro.

```
Plugin A ───┐
Plugin B ────── KERNEL ──── Plugin D
Plugin C ───┘
```

O Kernel é propositalmente burro: não sabe o que é uma capability, o que um agente faz nem o que
um plugin contém. Toda a inteligência fica nos interceptors e nos plugins.

---

## As três camadas

O sistema é organizado em três camadas empilhadas, cada uma construída sobre a anterior:

```
┌──────────────────────────────────────────────────────────┐
│  LAYER 3 — PLUGINS                                       │
│  Independent OS processes with business logic.           │
│  Tools, agents, and UI plugins.                          │
├──────────────────────────────────────────────────────────┤
│  LAYER 2 — INTERCEPTORS                                  │
│  The intelligence pipeline: caching, capability          │
│  routing, bidding auctions, and process lifecycle.       │
├──────────────────────────────────────────────────────────┤
│  LAYER 1 — KERNEL                                        │
│  Pure event bus. Accepts UDS connections, reads          │
│  length-prefixed frames, routes by event type.           │
└──────────────────────────────────────────────────────────┘
```

A **Camada 1** não sabe o que é uma capability. Ela só roteia eventos por tipo.
A **Camada 2** não escreve em disco nem gerencia processos diretamente. Ela só decide o que fazer
com cada evento.
A **Camada 3** não sabe como o roteamento funciona. Ela só publica e consome eventos.

---

## Camada 1 — O Kernel

O Kernel é um **servidor UDS com uma tabela de roteamento**. A sua lógica cabe em três passos:

```
1. Accept connection → create a Connection (reader thread + writeQueue + writer thread)
2. Read frame        → run the interceptor chain
3. Nothing consumed? → broadcast to all subscribers of that event type
```

Internamente ele mantém quatro tabelas de roteamento:

```
exactRoutes    →  "data.item"   →  [consumer-1, consumer-2]
prefixRoutes   →  "logs."       →  [logger]
byPluginId     →  "word-count"  →  Connection
pendingRoutes  →  "corrId-abc"  →  "demo-runner"
```

### Classes principais da Camada 1

#### `Kernel`
O servidor UDS e gerente de conexões. Aceita as conexões dos plugins, roda a cadeia de
interceptors para cada evento recebido e faz o broadcast dos eventos não tratados aos
assinantes. Carrega os interceptors dinamicamente no boot, pelo nome da classe, a partir dos
argumentos posicionais da linha de comando, sem registro nem configuração.

**Tabelas de roteamento:**
- `exactRoutes`: mapeia tipos de evento para listas de objetos `Connection`.
- `prefixRoutes`: `CopyOnWriteArrayList<PrefixRoute>` para assinaturas por prefixo (por exemplo `logs.*`).
- `byPluginId`: mapeia ids de plugin para a sua `Connection` ativa.
- `pendingRoutes`: mapeia `correlationId` para o id do plugin de origem, para rotear respostas assíncronas.

**Métodos principais:**
- `start(interceptors)`: reivindica o caminho do socket (`KernelSocket.claim`: recusa com `IllegalStateException` se um kernel vivo já escuta ali, remove um arquivo velho deixado por uma queda), faz o bind e entra no laço de accept. O `main` transforma a recusa em código de saída 1.
- `handleClient(channel)`: uma virtual thread por plugin; lê frames, carimba `event.source()` com o `pluginId` autenticado da conexão e chama `route()`.
- `register(event, channel)`: valida `pluginId` (recusando `"kernel"`, caracteres de caminho e ids vazios; opcionalmente `--strict-ids` / `MK8_KERNEL_TOKEN`), cria uma `Connection` e registra as rotas.
- `unregister(connection)`: remove todas as rotas de uma conexão perdida e anuncia `system.plugin.disconnected` pelo caminho normal de roteamento (sem nomear ouvinte), deixando qualquer interceptor reagir à perda. Usa `byPluginId.remove(id, conn)`: se o plugin já reconectou com o mesmo id, a conexão nova continua roteável e a queda velha **não** é anunciada (senão dispararia um auto-reinício indevido).
- `route(event, json, source)`: encaminha eventos não privados (`--private-prefixes`, padrão `secret.`) aos observers, roda a cadeia de interceptors (contendo exceções em eventos de comando) e, se ninguém consumiu, faz o broadcast.
- `findProjectRoot()`: sobe a partir de `user.dir` procurando uma pasta `kernel` ou um arquivo `Start.java` para achar a raiz do projeto.

#### `Connection`
Gerencia o canal de socket de um plugin e a sua fila de escrita. Uma `Connection` é criada para
cada cliente UDS aceito.

- `pluginId`: o id declarado do plugin.
- `channel`: o `SocketChannel` até o processo do plugin.
- `writeQueue`: uma `ArrayBlockingQueue<byte[]>` limitada (`-Dmk8.maxWriteQueue`, padrão `4096`) que funciona como buffer FIFO de saída; consumidores lentos que estouram o limite são desconectados.
- **Thread de escrita**: uma thread **de plataforma** dedicada (`writer-<pluginId>`) que bloqueia em `writeQueue.take()` e escreve cada frame no socket. Iniciada no construtor; não é iniciada para a conexão sintética `KERNEL_SOURCE`. Não é virtual de propósito: com o leitor da conexão também virtual, um socket esperado por duas virtual threads ao mesmo tempo pode perder o aviso de escrita no Windows (problema do `wepoll` no JDK), e aquele cliente para de receber para sempre; o teste "big frames keep flowing" do `KernelTests` cobre isso.
- **Sentinela `POISON`**: uma constante estática `byte[0]`. O `shutdown()` a enfileira; quando a thread de escrita a retira, ela termina de forma limpa. Chamado pelo `unregister()` depois que todos os frames enfileirados foram entregues.

#### `PrefixRoute`
Um record leve que liga uma string de prefixo à sua `Connection` de destino. Durante o
broadcast, o Kernel percorre `prefixRoutes` e enfileira os eventos cujo `type` começa com o
prefixo guardado.

#### `KernelConfig`
Um record `(Path scanRoot, Path logsOverride, Set<String> scanExclude)` resolvido no boot e
passado aos construtores dos interceptors. `scanRoot` é a raiz do projeto para a descoberta de
`plugin.json`; `logsOverride` é um diretório de logs explícito opcional; `scanExclude` guarda os
nomes de diretório dados com `--scan-exclude=a,b` (um construtor de dois argumentos o deixa vazio).

#### `KernelBus` / `KernelBusImpl`
A interface que os interceptors usam para injetar eventos de volta no Kernel sem acessá-lo
diretamente:

```java
bus.route(event)                         // re-enters the full pipeline
bus.sendTo(pluginId, json)               // direct delivery, bypasses routing
bus.addPendingRoute(corrId, pluginId)    // register who is waiting for this reply
bus.removePendingRoute(corrId)           // retrieve and clean up
```

#### `KernelSocket`
A regra única para o caminho do socket e o seu estado, compartilhada pelo kernel, pelo SDK (o
`KernelEvent` a inclui), por todo launcher (via `BootHelper`) e pelo launcher da plataforma (`launcher/`).
Sem dependências.

- **`PATH`**: `-Dmk8.socket`, depois a variável de ambiente `MK8_SOCKET`, depois `/tmp/mk8/kernel.sock`. A variável é herdada pelos processos filhos, então um kernel iniciado num socket privado o passa a todo plugin que ele (ou o seu launcher) inicia.
- **`isAlive(path)`**: distingue um kernel que aceita conexões de um arquivo de socket velho.
- **`claim(path)`**: recusa um kernel vivo e remove um arquivo velho. Todo iniciador o chama antes de lançar um kernel.
- **`awaitAlive(path, timeout)`**: espera até um kernel aceitar conexões.
- **`pidFile(path)`**: `<socket>.pid`, onde um launcher grava o seu próprio pid para que uma ferramenta de parada encerre exatamente o sistema daquele socket (o `Boot` e o `jbang mk8 stop` do Kiwi); sem ele (ou com o Boot já morto), o `Stop` procura os pontos de entrada do Kiwi nas linhas de comando, que no Windows lê pelo WMI porque o JDK não consegue.

#### `ProcessTree`
Para um processo **com os seus descendentes**: `destroy()` educado na árvore inteira, um período
de tolerância e depois `destroyForcibly()` nos sobreviventes. Os comandos de inicialização passam
por um intermediário (`jbang`, ou `jbang.cmd` → `cmd.exe` no Windows) que inicia a JVM de verdade
como filha; parar só o intermediário deixaria a JVM órfã. Usado pelo `PluginInterceptor` (parada
por ociosidade, `system.plugin.stop`, reinício), pelo `Boot` do Kiwi e por todo launcher de
projeto. No Windows o `destroy()` já é forçado.

#### `KernelEvent`
O envelope universal de eventos: um record Java imutável compartilhado por todos os componentes.
Define o protocolo de frames, os métodos fábrica e a infraestrutura de log.

- **Protocolo de frames**: `readFrame()` / `writeFrame()`: cabeçalho de tamanho de 4 bytes big-endian seguido do payload JSON em UTF-8. `readFrame()` recusa tamanhos negativos ou acima de `MAX_FRAME_BYTES` (64 MB, `-Dmk8.maxFrameBytes`) com uma `IOException`, o que derruba a conexão problemática.
- **Métodos fábrica**: `of()`, `withCorrelation()`, `reply()` para montar os padrões de evento comuns.
- **`DEFAULT_SOCKET`**: `KernelSocket.PATH`; os plugins se conectam ali, a menos que digam outra coisa.
- **`TimestampPrintStream`**: classe interna que decora `System.out` e `System.err` para prefixar `[yyyy-MM-dd HH:mm:ss.SSS]` a cada linha de saída. Instalada por `initLogging()`, com uma guarda por propriedade de sistema, então é seguro chamá-la várias vezes.
- **`CURRENT_TRACE_ID` / `CURRENT_SPAN_ID`**: valores `ThreadLocal<String>` definidos pelo `PluginBase` em cada virtual thread que despacha um evento recebido, e limpos depois que o handler retorna.

#### `EventInterceptor`
A interface que todos os interceptors implementam:

```java
boolean intercept(KernelEvent event, String json) throws Exception;
default boolean handles(String eventType) { return true; }
default Set<String> publishes()  { return Set.of(); }
default Set<String> subscribes() { return Set.of(); }
```

Devolva `true` para consumir o evento (a cadeia para, sem broadcast). Devolva `false` só para
efeitos colaterais (a cadeia continua e o broadcast acontece).

#### `InterceptorLifecycle`
Interface opcional para interceptors que precisam iniciar trabalho em segundo plano depois de
construídos:

```java
interface InterceptorLifecycle {
    void onStart(); // called by Kernel immediately after instantiation
}
```

Os eventos que um interceptor publica no barramento a partir do `onStart()` ficam guardados e são
entregues, em ordem, quando todos os interceptors já iniciaram.

---

## Camada 2 — Os interceptors

Sete interceptors existem no núcleo (o launcher de cada projeto escolhe os que carrega; o Kiwi carrega os sete, com `SecurityInterceptor` primeiro). O `AccessInterceptor` não está entre as fontes do próprio `Kernel.java`: o launcher o compila junto (`jbang --sources`), como qualquer projeto acrescenta um interceptor seu. Cada um tem uma responsabilidade única:

```
Incoming event
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ SecurityInterceptor (opcional / ativo no Kiwi)                       │
│ "O chamador autenticado pode invocar esta capability?"               │
│   Negado / fora da ACL ou internal=true → capability.error STOP      │
│   Permitido                             → CONTINUE (false)           │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ AccessInterceptor (opcional / inerte sem plugin accessPolicy)        │
│ "Esta conversa pode chamar esta capability protegida?"               │
│   guarded + sessão + política nega     → capability.error STOP      │
│   sessão revogada pela política        → capability.error STOP      │
│   access.policy que não é do provedor  → descartada STOP            │
│   invoke em sessão que a política cobre→ carimbado com "principal", │
│     (uma pessoa num grupo: reduzida à área do grupo)                │
│                                          reemitido uma vez  STOP    │
│   senão                                → CONTINUE (false)           │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ IdempotencyInterceptor                                               │
│ "Have I seen this correlationId before?"                             │
│   Yes, result in cache     → serve instantly and STOP  (true)       │
│   Yes, currently in-flight → collapse and STOP         (true)       │
│   No                       → register in-flight, CONTINUE (false)   │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ CapabilityInterceptor                                                │
│ "Is anyone registered for this capability?"                          │
│   1 provider    → route directly and STOP              (true)       │
│   N providers   → run auction → route winner and STOP  (true)       │
│   0 providers   → check catalog → spawn or error STOP  (true)       │
│   not an invoke → update registry and CONTINUE         (false)      │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ PluginInterceptor                                                    │
│ "Is this a lifecycle event?"                                         │
│ system.plugin.spawn         → spawn process and STOP    (true)       │
│ system.plugin.usage         → update timestamp CONTINUE  (false)     │
│ system.plugin.list.req      → reply with list and STOP   (true)      │
│ system.catalog.refresh      → re-scan disk and CONTINUE  (false)     │
│ plugin.ready                → bind pid for supervision   (false)     │
│ system.plugin.disconnected  → auto-restart if crashed    (false)     │
│ system.plugin.restart.req   → restart + reply and STOP   (true)      │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ BlackboardInterceptor                                                │
│ "Is this a blackboard.* operation?"                                  │
│ blackboard.read   → reply read.result and STOP    (true)             │
│ blackboard.write  → store + notify updated.* STOP  (true)            │
│ blackboard.query  → reply query.result and STOP    (true)            │
│ blackboard.purge  → purge scope and STOP           (true)            │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
┌──────────────────────────────────────────────────────────────────────┐
│ LogInterceptor                                                       │
│ "Is this a log.* event?"                                             │
│ log.<level>       → append to logs/system.log, STOP   (true)         │
└──────────────────────────────────────────────────────────────────────┘
      │
      ▼
Broadcast to all subscribers
```

Os tipos de evento de cada um são disjuntos, então a ordem relativa na cadeia não importa: o
`handles()` de cada interceptor filtra os seus próprios eventos. O blackboard e o log ficam por
último só por convenção.

### `IdempotencyInterceptor`

Fica na posição 0 da cadeia. Elimina processamento redundante com três mecanismos:

- **Cache de janela deslizante**: guarda eventos `capability.result` pela chave de idempotência. Os resultados expiram depois de um TTL (5 minutos, ou o `idempotentTtlSeconds` da capability) gerenciado por um agendador daemon. Eventos `capability.error` são entregues a todo chamador em espera mas **não vão para o cache**, então um retry ganha uma tentativa nova.
- **Colapso single-flight**: se um pedido idêntico chega enquanto o primeiro ainda está em voo, o duplicado entra na lista de chamadores em voo. Quando o único resultado chega, todos os chamadores o recebem ao mesmo tempo.
- **Expiração do voo**: se nenhum resultado chega dentro do timeout de voo (padrão 600 s, `-Dmk8.idempotency.inFlightSeconds`), todo chamador em espera recebe um `capability.error` e a chave é liberada. Um provedor que caiu não consegue mais deixar um pedido colapsado para sempre.

**Chave de idempotência**, decidida no kernel, sem mudança de protocolo:

- por padrão, o `correlationId` (um retry do mesmo pedido); quem chama usa um novo para cada pedido logicamente diferente;
- para capabilities cujo `plugin.json` declara `"idempotent": true`, o próprio pedido: `"cap:" + sha256(nome + "|" + JSON canônico da entrada)` (chaves de objeto ordenadas em todos os níveis). Chamadas iguais de chamadores diferentes (com `correlationId`s diferentes) passam a compartilhar uma execução e um resultado em cache.

O interceptor descobre quais capabilities são idempotentes por `system.catalog.entry` /
`system.catalog.ready`, mantendo a sua própria `CatalogView` (o mesmo helper preparado-e-trocado
que o `CapabilityInterceptor` usa: os dois interceptors compartilham o helper, não um ao outro).
Todo chamador em espera recebe o resultado reemitido com o **seu próprio** `correlationId`
(`KernelEvent.withCorrelationId`).

Usa `inFlight.compute(key, ...)` para fechar de forma atômica a janela de corrida entre um cache
miss e o registro em voo, sem locks explícitos; assumir o voo e guardar o seu resultado em cache
também é um passo atômico só.

### `CapabilityInterceptor`

Fica na posição 1. Mantém o registro vivo de capabilities e coordena o roteamento:

- **`registrations`**: `ConcurrentHashMap<String, CopyOnWriteArrayList<Registration>>`, que mapeia nomes de capability para os registros vivos de provedores. Um `Registration` guarda `pluginId`, `triggerEvent` (null para agentes; a invocação então vai para `message.<pluginId>`), `bidWeight` e o próprio payload do registro como o seu `contract`.
- **`builtins`**: `Map<String, BuiltInHandler>`, handlers de capabilities embutidas resolvidos antes do registro vivo. Hoje contém `"system.capability.list"` → `buildCapabilityList()`: um item por provedor, com `capability`, `provider`, `bidWeight`, `live` e, do catálogo varrido, o contrato público da capability: `type` (tool/agent/system), `description`, `inputSchema`, `tags`, `internal`, `idempotent`. Uma capability que nenhum `plugin.json` varrido declara (registrada em runtime, por exemplo vinda de um servidor de tools externo) é descrita pelo seu próprio registro (`type`, `description`, `inputSchema`, `tags`, `internal`); um contrato declarado nunca é sobrescrito por um registro. É assim que agentes e observadores descobrem capabilities; ninguém mais lê arquivos `plugin.json`.
- **`pendingInvokes`**: enfileira eventos `capability.invoke` enquanto um plugin on-demand está iniciando. Esvaziada quando o plugin registra. Uma invocação enfileirada nunca espera para sempre: ela falha com `capability.error` quando o provedor informa `system.plugin.died` antes de registrar (falha ao iniciar, saída antecipada), ou depois do timeout de on-demand (padrão 120 s, `-Dmk8.onDemandTimeoutSeconds`).
- **`localCatalog`**: cópia local do catálogo do `PluginInterceptor`. Os eventos `system.catalog.entry` enchem um mapa de preparo que é trocado no `system.catalog.ready`, então uma atualização nunca expõe um catálogo pela metade, e plugins removidos desaparecem. Zero acoplamento direto com o `PluginInterceptor`.
- **`auctions`**: acompanha os leilões em andamento. Resolvidos depois de uma janela de 500 ms ou quando todos os candidatos deram o lance.
- **`catalogReady`**: um `CompletableFuture<Void>` concluído no `system.catalog.ready`. Usado para esperar um pouco antes de declarar uma capability indisponível.

Decisão de roteamento para `capability.invoke`:
1. Confere os `builtins`: trata internamente se casar.
2. Confere os `registrations`: roteia direto (1 provedor) ou abre um leilão (N provedores).
3. Confere o `localCatalog`: enfileira para iniciar sob demanda, encaminha o gatilho persistente ou publica um erro.

A invocação chega ao provedor como o seu `triggerEvent` (ou `message.<id>`) com o mesmo payload
e `correlationId`, e com **quem chamou mantido como `source`**; assim o provedor sabe quem pediu
(o motor de workflows usa isso para saber qual agente deve informar o resultado de um DAG). O
roteamento em si nunca depende do `source`.

#### `capability.query`

`handleQuery(event)` trata eventos `capability.query`. O payload é tratado como o nome cru de uma
capability. Devolve um evento `capability.query.result` com
`{"capability": "<nome>", "providers": ["id1", ...]}`: a lista dos ids de plugin provedores
registrados no momento.

### `PluginInterceptor`

Fica na posição 2. Fonte única de verdade para a descoberta de plugins e o ciclo de vida dos
processos:

- **`byCapName`** / **`byPluginId`**: índices montados em mapas novos a cada varredura de diretório e trocados no fim (sem janela de limpeza pela metade). Uma capability pode listar vários provedores; `system.plugin.spawn` inicia **todos** os provedores on-demand da capability, para que concorram num leilão. Uma falha ao iniciar publica `system.plugin.died` com um `reason`.
- **`managed`**: `Map<String, ManagedProcess>`, acompanha os processos filhos em execução com o seu PID e o handle `Process`.
- **`lastUsed`**: `Map<String, Long>`, carimbos de tempo atualizados a cada evento `system.plugin.usage`.
- **`spawning`**: `ConcurrentHashMap.newKeySet()`, protege contra iniciar o mesmo plugin duas vezes ao mesmo tempo. `spawning.add(pluginId)` é atômico; a entrada é sempre removida num bloco `finally`.
- **Agendador**: `ScheduledExecutorService` daemon que roda `checkIdlePlugins()` a cada 60 segundos.

No `onStart()`, lança a varredura inicial do catálogo numa virtual thread. A varredura percorre a
árvore do projeto (`findPluginFiles`) e nunca entra no diretório `kernel/`, em diretórios cujo
nome começa com `.` ou `_` (controle de versão, IDE, as cópias `_staging-*` / `_backup-*` de um
installer) nem nos nomes de `--scan-exclude`: só regras genéricas, nenhuma estrutura de projeto é
conhecida pelo kernel. Ela lê todo `plugin.json`, publica `system.catalog.entry` para cada
capability, registra `system.plugin.list` e `system.plugin.restart` como capabilities roteáveis e
publica `system.catalog.ready` ao terminar.

**Supervisão (recuperação de quedas embutida).** O PluginInterceptor também cuida da
*resiliência* dos plugins, já que cuida do ciclo de vida dos processos:

- **`launchables`**: registrados durante a varredura para *todo* `plugin.json` com bloco de inicialização, independente de capabilities, então até plugins sem capabilities podem ser revividos.
- **`supervised`**: estado por plugin (pid conhecido pelo `plugin.ready`, contagem de reinícios, carimbo do último reinício, uma marca de parada intencional).
- **Detecção de quedas**: o Kernel emite `system.plugin.disconnected` sempre que uma conexão cai (veja a Camada 1). O PluginInterceptor reage: uma parada intencional (coleta por ociosidade / reinício manual) é ignorada; a queda inesperada de um plugin `persistent` com bloco de inicialização dispara a recuperação.
- **Política de reinício**: espera exponencial (`1s, 2s, 4s…`), limitada a 3 reinícios a cada 60 s; ultrapassar o limite publica `system.plugin.crashed` e desiste. Plugins on-demand nunca são reiniciados automaticamente. Um plugin pode recusar com `"lifecycle": { "restart": "never" }`.
- **Controle manual**: a capability embutida `system.plugin.restart` (`{id}`, no topo ou em `input`) mata e reinicia um plugin nomeado a pedido; `system.plugin.list` informa o pid, se está vivo e a contagem de reinícios de cada plugin; o evento `system.plugin.stop {pluginId}` para qualquer plugin (iniciado sob demanda ou lançado por um script de boot, conhecido pelo pid do `plugin.ready`), suprime o seu auto-reinício e publica `system.plugin.stopped`. Os processos são parados como árvore (descendentes primeiro), então a JVM por trás de um shell `jbang.cmd` no Windows não fica órfã.

O Kernel e o PluginInterceptor continuam totalmente desacoplados: o Kernel só *anuncia*
`system.plugin.disconnected` pelo caminho normal de roteamento, sem nomear ouvinte; o
PluginInterceptor assina como qualquer outro consumidor.

### `BlackboardInterceptor`

Um armazenamento chave-valor em memória para passar contexto entre agentes: um "quadro branco"
que os plugins, que de outra forma nunca falam entre si, usam para deixar fatos uns para os
outros (contexto da conversa, caches de pesquisa, marcas de workflow). Como fica dentro do
kernel, leituras e escritas se resolvem em memória sem saltos extras de rede: a resposta volta
direto a quem pediu via `bus.sendTo`, correlacionada pelo `correlationId` original (preservado
por `KernelEvent.reply`).

- **`store`**: `ConcurrentSkipListMap<String, Entry>` com chave `"<scope>:<scopeId>:<key>"`. Uma `Entry` carrega `value`, `author`, `tags`, `version`, `ttlSeconds` e carimbos `created/updated`.
- **Escopos**: `session` (scopeId = sessionId), `workflow` (scopeId = workflowId), `global` (scopeId = null) limitam o alcance de cada entrada.
- **Lock otimista**: um campo opcional `expectedVersion`. O verificar-e-gravar com incremento de versão roda dentro de `store.compute()`, então é atômico com escritores concorrentes. Uma divergência responde `blackboard.write.conflict`; um sucesso (quando `expectedVersion >= 0`) responde `blackboard.write.ok`.
- **TTL**: entradas com `ttl > 0` expiram depois de `ttl` segundos; um limpador daemon varre a cada 60 s.
- **Avisos reativos**: toda escrita publica `blackboard.updated.{scope}.{key}` via `bus.route()` para qualquer assinante por prefixo (por exemplo, um dashboard).

Eventos tratados (todos consumidos: `intercept()` devolve `true`): `blackboard.read` →
`blackboard.read.result`, `blackboard.query` → `blackboard.query.result`, `blackboard.write`
(grava + avisa), `blackboard.purge` (apaga um escopo). Ele não precisa de `pendingRoutes`: a
resposta direta por `sendTo` torna o roteamento de volta desnecessário.

### `LogInterceptor`

Um destino de log consolidado e assíncrono. Os plugins que usam a API `Log` publicam eventos
`log.{nível}`; o interceptor os acrescenta a um único `logs/system.log`, dando uma visão
cronológica só de todos os processos. Ele nunca bloqueia o roteamento: `intercept()` só enfileira
uma linha formatada numa fila limitada (8.192 linhas) e uma thread daemon grava o arquivo; numa
tempestade de logs, as linhas novas são descartadas e contadas. Eventos de log são consumidos,
nunca vão para broadcast. Opcional: só fica ativo quando nomeado na linha de comando do kernel.

### `AuditInterceptor` (opcional)

Uma trilha de auditoria local que nenhuma pilha padrão carrega: a aplicação a acrescenta pelo seu
`app.json` ou pelo ambiente ([como](CREATE_INTERCEPTOR.md#carregar-sem-editar-a-plataforma)). Ela
observa todo evento que chega até ela, não consome nenhum e grava um objeto JSON por linha em
`<logs>/audit.jsonl` (`MK8_AUDIT_FILE` muda o lugar). O conteúdo dos eventos `secret.*` fica de fora, e
os campos com nome de senha, token ou chave são mascarados. A fila (16.384 registros) nunca é
descartada: se o disco não acompanha, o roteamento espera. Coloque-a antes do `SecurityInterceptor`
para registrar também as chamadas negadas.

### `SkillScopeInterceptor` (opcional)

Diz a qual missão de qual agente pertence cada chamada de capability, sem pedir nada ao agente, e limita a
missão que recebeu uma **habilidade** (um procedimento com as únicas ferramentas que pode usar) a essas
ferramentas. Nenhuma pilha padrão o carrega: a aplicação o declara no seu `app.json`, logo depois do `AccessInterceptor`:

```json
{
  "kernel": {
    "extraSources": ["interceptors/skill/SkillScopeInterceptor.java"],
    "interceptors": ["after:AccessInterceptor:SkillScopeInterceptor"]
  }
}
```

**Sem um provedor de habilidades instalado, ele só observa.** Ele não conhece nenhum plugin pelo nome; o
provedor (a `skill-library` do mk8-plugins) segue este contrato:

| Onde | O quê |
|---|---|
| `plugin.json` | `"skillProvider": true`, e `"deliversSkill": true` na capability que os agentes pedem. Com dois provedores, nenhum vale |
| Pedido | O kernel acrescenta `"scopeGuard": true` ao payload quando conhece a missão, e retira a marca enviada por quem chamou. Sem marca, não há habilidade |
| Resposta | `result.skill: {id, version, sha256, allow: [{capability, pins?}]}`: dali em diante a missão só chama o que `allow` lista. `pins` prende um campo da entrada a um valor, ou ao seu começo quando termina em `*` |
| Evento `skill.changed` | `{id, version, status}`: com `suspended`, as missões que a usam não chamam mais nada |

Uma chamada recusada recebe `capability.error` e não chega à ferramenta. Uma habilidade que chega tarde (mais
de `MK8_SKILL_SCOPE_DELIVERY_SECONDS`, padrão 9), ilegível ou de outro plugin não é entregue, e não limita.
Um agente pode escrever uma habilidade (o
`skill-writer` do mk8-plugins), mas ela espera como candidata, que ninguém recebe. O `skill-guard` do mk8-plugins pede o
ensaio à `tool-skill-trial`, num kernel isolado e com a regra deste próprio interceptor, e consulta o dono antes do uso.
Ele também lê `skill.mission.finished`: a habilidade que dá errado no uso é suspensa.

O agente repete o `traceId` que recebeu em toda chamada que faz. O nome dele e esse `traceId` apontam o
pedido em que ele trabalha (ou, num `chat.prompt`, o turno da conversa). Quando o agente responde, o kernel
publica `skill.mission.finished`, só com nomes e ids, nunca uma entrada, uma resposta ou uma sessão:

| Campo | Significado |
|---|---|
| `agent`, `traceId` | Quem trabalhou, e o trace que levava |
| `mission` | O `correlationId` do pedido, ou `turn:<traceId>` num turno de conversa (aí `turn` é `true`) |
| `outcome` | `ok`, `error`, ou `expired` quando nenhuma resposta foi vista em `MK8_SKILL_SCOPE_TTL_SECONDS` (padrão 3600) |
| `calls` | As chamadas feitas: `[{capability, correlationId}]` |
| `skill`, `refused` | Só quando uma habilidade foi entregue: qual (`id`, `version`, `sha256`), e as capabilities recusadas |
| `ambiguous` | Chamadas que não deu para distinguir, atribuídas a nenhuma missão |

**Limites.** Duas missões do mesmo agente ao mesmo tempo no mesmo trace não se distinguem: as chamadas delas
contam como `ambiguous`, e as duas ficam sob a habilidade da que tiver uma. Uma chamada sem `traceId` não
pode ser atribuída, e é avisada uma vez por agente no log do kernel; ela é recusada enquanto uma habilidade
limita aquele agente. O limite vale para a ferramenta e os campos presos, não para o sentido do pedido. `jbang tests/SkillScopeTests.java` confere tudo isso num sistema real.

---

## Camada 3 — Os plugins

Todo plugin é um processo JVM independente. Os agentes são a exceção só no código: eles não têm
arquivo Java próprio e rodam no runtime compartilhado `agent/` (veja o
[Manual de Plugins](PLUGIN_MANUAL.md#13-tutorial-um-agente-passo-a-passo-summarizer)). Todos os
plugins construídos com o `PluginBase` compartilham o mesmo esqueleto de três métodos:

```java
main()  →  new Plugin().start()  →  PluginBase.run("plugin.json", socket, this::handle)
```

O `PluginBase.run()` cuida de todo o ciclo de vida da conexão: abre o socket UDS, envia o
`plugin.register` (com o PID atual injetado pelo `PluginBoot`), envia o `plugin.ready`, lê os
frames recebidos e despacha cada um ao handler numa virtual thread dedicada. A sobrecarga
`run(config, socket, handler, onConnected)` também chama `onConnected(out)` uma vez, na sua
própria virtual thread, logo após o registro: o lugar para o trabalho de inicialização que fala
com o kernel (a primeira consulta ao catálogo do dashboard, a recuperação do motor de workflows).

### `PluginBoot`

Classe companheira, privada ao pacote, definida dentro de `PluginBase.java`. Cuida da sequência
de boot de baixo nível:

1. Abre um `SocketChannel` para o caminho UDS.
2. Lê o PID atual via `ProcessHandle.current().pid()` e o injeta no JSON de configuração.
3. Escreve um frame `plugin.register` com o conteúdo completo do `plugin.json` (incluindo o `pid`).
4. Escreve um frame `plugin.ready` com `{id, pid}`.
5. Delega para a lambda `PluginLogic`: o laço de eventos do `PluginBase.run()`.

### `PluginBase`

Classe utilitária estática pública que fornece o framework de conexão para todos os plugins:

- **`run(configPath, socketPath, handler)`**: o ponto de entrada único. Carrega o `PluginConfig`, chama `PluginBoot.connectAndRun()`, registra as capabilities e inicia o laço de eventos.
- **`registerCapabilities(config, out)`**: publica eventos `capability.register` para cada capability declarada no `plugin.json`.
- **`handleBidAuto(config, event, out)`**: intercepta automaticamente os eventos `capability.bid.request` e responde com o `bidWeight` configurado, sem código repetitivo na lógica do plugin.
- **`publish(event, out)`**: publicação thread-safe: `synchronized(out)` garante que virtual threads concorrentes não intercalem frames pela metade.
- **`publishSafe(event, out)`**: igual ao `publish()`, mas engole exceções; usado em caminhos de telemetria do tipo dispare-e-esqueça.

### `PluginConfig`

Acesso tipado aos campos do `plugin.json`. Carregado uma vez na inicialização do plugin via
`PluginConfig.load("plugin.json")`. Oferece `id()`, `llmModel()`, `llmBaseUrl()`,
`llmApiKeyEnv()`, `llmMaxTokens()`, `llmTemperature()`, `thinkingBackground()`, `capabilities()`
e `raw()`.

### Perfis de plugin

Há três perfis de plugin no código:

| Perfil | Mecanismo de entrega | Responde com |
|---|---|---|
| **Tool** | assinatura do `triggerEvent` | `capability.result` / `capability.error` |
| **Agent** | frame direto `message.<id>` | `capability.result` / `capability.error` |
| **System** | assinatura de broadcast (e `triggerEvent` para qualquer capability que ofereça) | eventos do domínio; `capability.result` / `capability.error` para as suas capabilities |

---

## Regras de desacoplamento

Todo componente depende só do **protocolo** (`KernelEvent` + frames com prefixo de tamanho,
distribuídos como o SDK de plugins `KernelEvent`/`PluginBase`/`PluginConfig`/`Log`) e de
**contratos** (nomes de capability e tipos de evento, sempre trocados através do kernel). Na
prática:

| Regra | Como é garantida |
|---|---|
| O kernel não conhece nenhum plugin nem projeto | Nenhum id de plugin, nome de projeto ou evento definido por plugin aparece em `kernel/`; o kernel nem compila o SDK de plugins `PluginBase`/`PluginConfig`. Ele só reage a eventos do próprio kernel (`system.*`, `capability.*`, `plugin.register/ready`). |
| Nenhum plugin inclui o código de outro | Os `//SOURCES` apontam só para o SDK, para o runtime compartilhado `agent/` ou para um helper do projeto (`projects/<App>/helpers/`). |
| Nenhum plugin lê os arquivos de outro | As capabilities são descobertas por `system.capability.list`, nunca percorrendo arquivos `plugin.json`. |
| Nenhum plugin controla o processo de outro | Parar/reiniciar passa por `system.plugin.stop` / `system.plugin.restart`; só o `PluginInterceptor` mexe em processos. |
| Efeitos colaterais são anunciados, não deduzidos | Um plugin que produz um arquivo publica `workspace.file.updated`; os consumidores nunca vigiam uma pasta para adivinhar o que outro plugin fez. |
| Mudanças no catálogo são eventos do kernel | Os installers publicam `system.catalog.refresh`; os consumidores reagem ao `system.catalog.ready`. |

`tests/KernelTests.java` e `tests/AgentTests.java` cobrem o contrato do catálogo, o
`system.plugin.stop` e a descoberta de tools do agente a partir do catálogo.

---

## Como as camadas se comunicam

A única moeda trocada entre todas as camadas é o `KernelEvent`. Nenhuma chamada de método cruza
as fronteiras das camadas. Nenhum objeto é compartilhado entre processos do sistema operacional.

```
Plugin  ──[KernelEvent over UDS]──►  Kernel  ──[KernelEvent via KernelBus]──►  Interceptors
Plugin  ◄──[KernelEvent over UDS]──  Kernel  ◄──[KernelEvent via KernelBus]──  Interceptors
```

O `KernelBus` é a interface estreita que mantém o Kernel e os seus interceptors desacoplados: os
interceptors recebem eventos e reinjetam eventos novos pelo bus, nunca chamando métodos do Kernel
diretamente.

---

## Fluxo de uma invocação de ponta a ponta

Este é o caminho completo de um `capability.invoke` do `DemoRunner` até o `WordCountTool` e de
volta:

```
① DemoRunner publishes:
   capability.invoke { name: "text.analyze", corrId: "abc", source: "demo-runner" }

② Kernel receives → runs interceptor chain:

③ IdempotencyInterceptor:
   corrId "abc" is new → register inFlight["abc"] = ["demo-runner"]
   return false → continue

④ CapabilityInterceptor:
   "text.analyze" is registered → summary-agent
   store pendingRoutes["abc"] = "demo-runner"
   re-publish as message.summary-agent
   return true → stop chain

⑤ SummaryAgent receives message.summary-agent:
   create innerCorrId "xyz"
   store pending["xyz"] = { outerCorrId: "abc", ... }
   publish capability.invoke { name: "text.wordcount", corrId: "xyz" }

⑥ IdempotencyInterceptor: corrId "xyz" is new → pass
   CapabilityInterceptor: "text.wordcount" has no live provider
   check localCatalog → on-demand plugin found
   queue in pendingInvokes["text.wordcount"]
   publish system.plugin.spawn { capabilityName: "text.wordcount" }

⑦ PluginInterceptor receives system.plugin.spawn:
   spawn WordCountTool via ProcessBuilder
   WordCountTool connects, registers, drains pendingInvokes queue

⑧ WordCountTool receives capability.tool.text.wordcount:
   counts words
   publish capability.result { corrId: "xyz", result: {...} }

⑨ IdempotencyInterceptor receives capability.result corrId "xyz":
   cache result, deliver to summary-agent (was in inFlight["xyz"])

⑩ SummaryAgent receives capability.result corrId "xyz":
   look up pending["xyz"] → outerCorrId = "abc"
   build report
   publish capability.result { corrId: "abc", result: "report" }

⑪ IdempotencyInterceptor receives capability.result corrId "abc":
   cache result, deliver to demo-runner (was in inFlight["abc"])

⑫ DemoRunner receives the report.
```

---

## A estrutura de diretórios reflete a arquitetura

```
MK8/
├── kernel/                          ← Layer 1 + Layer 2
│   ├── Kernel.java                  ← UDS server, routing tables, core interfaces
│   ├── KernelEvent.java             ← universal envelope, frame protocol (plugin SDK)
│   ├── KernelSocket.java            ← socket path, liveness, claim, pid file
│   ├── ProcessTree.java / Jbang.java← stopping process trees, portable jbang command
│   ├── Log.java                     ← logging API (plugin SDK)
│   └── interceptors/
│       ├── CatalogView.java             ← visão isolada/atômica do catálogo (helper compartilhado)
│       ├── CatalogEntry.java            ← registro compartilhado de capability no catálogo
│       ├── PluginScanner.java           ← varredura compartilhada de plugin.json (Plugin + Security)
│       ├── capability/CapabilityInterceptor.java   ← registry, auctions, routing
│       ├── idempotency/IdempotencyInterceptor.java ← cache, single-flight collapsing
│       ├── blackboard/BlackboardInterceptor.java   ← shared KV store, scopes, TTL, versioning
│       ├── log/LogInterceptor.java                 ← consolidated system.log
│       ├── security/SecurityInterceptor.java       ← controle de acesso declarativo de capabilities
│       ├── access/AccessInterceptor.java           ← política por conversa para capabilities "guarded"
│       ├── skill/SkillScopeInterceptor.java        ← opcional: a missão de cada chamada, e o limite da habilidade
│       └── plugin/
│           ├── PluginBase.java          ← plugin connection framework (plugin SDK)
│           ├── PluginConfig.java        ← plugin.json typed accessor (plugin SDK)
│           ├── PluginEnv.java           ← as variáveis que um plugin recebe, para o boot e o kernel
│           └── PluginInterceptor.java   ← discovery, catalog, process lifecycle, supervision
│
├── agent/                           ← shared agent runtime (Layer 3 library): Agent, AgentCore,
│                                       MissionRunner, SkillLoader, CapabilityRouter, LlmProviders…
├── helpers/BootHelper.java          ← shared launcher logic for the projects
│
└── projects/                        ← Layer 3
    ├── SimpleProject/               ← raw UDS plugins (no PluginBase)
    ├── PluginProject/               ← PluginBase plugins, simple pub/sub
    ├── InterceptorsProject/         ← tool + agent + transient client demo
    ├── BlackboardProject/           ← writer/reader demo for the shared blackboard
    ├── SupervisorProject/           ← crash-detection + auto-restart demo
    ├── ChatAI/                      ← LLM agent + interactive console UI
    ├── Agents/                      ← one agent on the shared runtime + console
    ├── LogStorm/                    ← JavaFX load-test dashboard
    └── Kiwi/                        ← the full multi-agent system (agents/, tools/, system/, helpers/)
```

O `kernel/` nunca importa nada de `projects/` nem de `agent/`. Os projetos importam do `kernel/`
(e os agentes do `agent/`) por diretivas `//SOURCES` do JBang. A seta de dependência sempre
aponta para baixo, nunca para cima.

---

## Resumo das responsabilidades

| Componente | Responsabilidade única |
|---|---|
| `Kernel` | Aceitar conexões UDS e rotear frames por tipo de evento |
| `KernelEvent` | Definir o envelope universal e o protocolo de frames |
| `Connection` | Ser dono da fila de escrita e da thread de escrita de uma conexão |
| `KernelBus` | Dar aos interceptors uma superfície segura para reinjetar eventos |
| `IdempotencyInterceptor` | Garantir que cada pedido seja processado exatamente uma vez |
| `CapabilityInterceptor` | Saber quem oferece cada capability e rotear até ele |
| `PluginInterceptor` | Saber o que existe no disco, gerenciar o ciclo de vida dos processos e supervisionar (detectar quedas e reiniciar) |
| `BlackboardInterceptor` | Guardar e servir estado chave-valor compartilhado entre plugins |
| `LogInterceptor` | Juntar os eventos `log.*` de todos os plugins num arquivo de log só |
| `PluginBase` | Abstrair a conexão UDS para que os plugins só escrevam a lógica de negócio |
| `PluginBoot` | Cuidar do handshake de boot UDS de baixo nível dos plugins |
| `PluginConfig` | Ler o `plugin.json` e expor a configuração tipada |
| runtime `agent/` | Rodar o laço de raciocínio de cada agente a partir da sua configuração |
| Plugins | Implementar a lógica de negócio de cada capability |

Cada componente faz exatamente uma coisa. Nenhum conhece os detalhes internos de outro.
