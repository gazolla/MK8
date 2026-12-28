# Conceitos do Sistema

Este documento descreve os conceitos, as técnicas e as características fundamentais do
microkernel MK8.

---

## O que é este sistema?

O MK8 é um **microkernel orientado a eventos**. Um único processo central (o Kernel) fica no meio
de tudo, e todos os outros processos (os plugins) se conectam a ele. Nenhum plugin fala
diretamente com outro: toda comunicação passa pelo Kernel, na forma de eventos.

Pense numa praça pública: o Kernel é a praça, os plugins são as pessoas, e os eventos são os
bilhetes que circulam entre elas.

---

## Conceito 1 — O evento como unidade universal

Tudo no sistema é um `KernelEvent`. Não importa se é um pedido, uma resposta, um erro, um sinal
de boot ou o aviso da morte de um processo: tudo tem a mesma forma:

```json
{
  "id":            "uuid",
  "type":          "capability.invoke",
  "payload":       "{\"name\":\"text.wordcount\",\"text\":\"...\"}",
  "source":        "demo-runner",
  "correlationId": "abc-123",
  "sessionId":     "session-1",
  "workflowId":    "wf-456",
  "replyTo":       null,
  "traceId":       "trace-789",
  "spanId":        "span-001",
  "timestamp":     "2026-05-31T10:00:00.000"
}
```

| Campo | Para quê |
|---|---|
| `id` | Identificador único desta instância do evento |
| `type` | Chave de roteamento: o que este evento é (por exemplo `capability.invoke`) |
| `payload` | O conteúdo: um objeto JSON em forma de string |
| `source` | Quem enviou |
| `correlationId` | A que pedido ele pertence; usado para rotear respostas assíncronas |
| `sessionId` | A que conversa ou contexto de sessão |
| `workflowId` | A que execução de workflow longo; propagado por `KernelEvent.reply()` |
| `replyTo` | Indicação opcional do plugin destinatário |
| `traceId` | Identificador da transação no rastreamento distribuído |
| `spanId` | Identificador do passo no rastreamento distribuído |

Esse envelope único faz com que qualquer parte do sistema consiga tratar qualquer evento sem
saber de onde ele veio nem para onde vai.

---

## Conceito 2 — Transporte por Unix Domain Socket

A comunicação física entre o Kernel e os plugins usa um **Unix Domain Socket (UDS)**: um arquivo
especial no disco que funciona como um canal rápido entre processos da mesma máquina. O caminho é
`-Dmk8.socket`, senão a variável de ambiente `MK8_SOCKET`, senão `/tmp/mk8/kernel.sock`; a
variável é herdada por todo processo que um launcher inicia, então vários sistemas podem rodar
lado a lado em sockets diferentes.

O UDS é mais rápido que o TCP porque não passa pela pilha de rede. Cada plugin é um processo
separado do sistema operacional, mas todos se comunicam como se compartilhassem memória.

### Protocolo de frames

Um fluxo de bytes cru não tem fronteiras entre mensagens. O MK8 resolve isso com um **protocolo de
frames com prefixo de tamanho**:

```
┌─────────────────────────┬───────────────────────────────────────┐
│  Length Header (4 bytes) │  Payload (N bytes)                    │
│  Big-endian 32-bit int   │  UTF-8 encoded JSON KernelEvent       │
└─────────────────────────┴───────────────────────────────────────┘
```

O leitor lê exatamente 4 bytes para obter o tamanho N do payload e depois lê exatamente N bytes
para obter a string JSON completa. Isso elimina toda fragmentação e todo custo de procurar
delimitadores.

---

## Conceito 3 — Roteamento publish/subscribe

O Kernel mantém uma tabela de roteamento: `tipo de evento → lista de conexões`. Quando um evento
chega, ele procura o tipo e o entrega a cada assinante.

```
"data.item"     → [consumer-1, consumer-2]
"chat.response" → [console]
"plugin.ready"  → [producer, demo-runner]
```

Isso é **publish/subscribe**: quem publica não sabe quem recebe o evento. Quem consome não sabe
quem o publicou. O Kernel é o único intermediário.

Além da correspondência exata, os plugins podem assinar com **padrões de prefixo**: assinar
`logs.*` entrega `logs.info`, `logs.error`, `logs.warn` e qualquer outro evento cujo tipo comece
com `logs.`.

A entrega direta, ponto a ponto, também existe, via `message.<pluginId>`: um evento do tipo
`message.summary-agent` é entregue só ao plugin `summary-agent`, sem passar pelo broadcast.

---

## Conceito 4 — Capabilities e invocação por nome

Acima do pub/sub fica uma abstração mais poderosa: as **capabilities**. Em vez de publicar para
um endereço fixo, um plugin declara *o que sabe fazer*:

```
"text.wordcount" → the word-count plugin provides this
"text.analyze"   → the summary-agent provides this
"chat.respond"   → the assistant agent provides this
```

Quando alguém quer usar uma capability, publica um evento `capability.invoke` com o nome dela. O
`CapabilityInterceptor` descobre quem está registrado e roteia o pedido, sem que quem chama
precise saber o id do plugin provedor.

É como chamar um serviço de táxi: você pede um táxi, não o carro específico de placa XYZ-1234.

### Fluxo de registro de uma capability

```
Plugin starts
    ↓
PluginBase sends "capability.register" { name, pluginId, triggerEvent, bidWeight }
    ↓
CapabilityInterceptor adds to live registry
    ↓
capability.invoke { name: "text.wordcount" } arrives
    ↓
CapabilityInterceptor looks up registry, routes to registered provider
```

---

## Conceito 5 — Pedido e resposta assíncronos via `correlationId`

O sistema é totalmente assíncrono. Quando um plugin envia um pedido, ele não fica bloqueado
esperando a resposta na mesma pilha de chamadas. Em vez disso:

1. Quem chama inclui um `correlationId` único no evento `capability.invoke`.
2. O `CapabilityInterceptor` guarda: `corrId → pluginId de quem chamou`.
3. O provedor processa o pedido e devolve `capability.result` com o mesmo `corrId`.
4. O `CapabilityInterceptor` consulta a tabela e entrega o resultado a quem chamou.

```
DemoRunner ──corrId="abc123"──► CapabilityInterceptor ──► SummaryAgent
           ◄─corrId="abc123"─── CapabilityInterceptor ◄── SummaryAgent
```

O `correlationId` é o fio que liga um pedido à sua resposta num mundo assíncrono e sem estado.
Sem bloqueio, sem polling, sem referências compartilhadas entre processos.

---

## Conceito 6 — A cadeia de interceptors

Antes de chegar aos assinantes pelo broadcast, todo evento passa por uma **cadeia sequencial de
interceptors**. Cada interceptor pode:

- **Observar** e deixar o evento passar: devolve `false`.
- **Consumir** o evento e parar todo o roteamento seguinte: devolve `true`.

A cadeia padrão (o launcher de cada projeto escolhe os interceptors que quer):

```
Incoming event
      ↓
[IdempotencyInterceptor]   ← cache hit? collapse duplicate?
      ↓
[CapabilityInterceptor]    ← resolve provider, run auction, spawn if needed
      ↓
[PluginInterceptor]        ← discovery, process lifecycle, supervision
      ↓
[BlackboardInterceptor]    ← shared key-value store (blackboard.*)
      ↓
[LogInterceptor]           ← consolidated log (log.*) → logs/system.log
      ↓
Broadcast to subscribers
```

Pense num aeroporto: o evento é um passageiro que passa pela imigração (idempotência), depois
pelo check-in (roteamento de capabilities), depois pelo portão (ciclo de vida do plugin), e só
então embarca no avião (broadcast aos assinantes). Cada interceptor só olha os seus próprios
tipos de evento, então a ordem entre eles raramente importa.

Os interceptors são **totalmente desacoplados**: nunca importam uns aos outros. Eles se coordenam
só por eventos no bus.

---

## Conceito 7 — Leilões em tempo real

Quando **vários plugins** oferecem a mesma capability, o Kernel não escolhe ao acaso. Ele faz um
**leilão em tempo real**:

1. Envia `capability.bid.request` a todos os candidatos registrados.
2. Cada candidato responde com o seu `score` (o peso de lance configurado) e o seu `load` (quão
   ocupado está, de `0.0` a `1.0`; o `PluginBase` informa `0.0` por padrão, então, sem nada a
   mais, vence o maior `bidWeight`; um plugin que responde os lances por conta própria pode
   informar a carga real).
3. O Kernel calcula a **pontuação efetiva**: `score × (1 − load)`.
4. Roteia a invocação para o vencedor.

$$\text{Pontuação efetiva} = \text{score} \times (1.0 - \text{load})$$

Isso dá um **balanceamento de carga natural**: uma instância mais ocupada dá lances menores, e o
tráfego vai para o provedor mais disponível. A janela do leilão é de 500 ms; se todos os
candidatos responderem antes, o leilão se resolve na hora.

---

## Conceito 8 — Ciclo de vida sob demanda

Os plugins não precisam rodar o tempo todo. O `PluginInterceptor` gerencia dois modos de ciclo de
vida:

**Persistent**: inicia com o sistema e nunca é parado automaticamente. Usado para agentes,
interfaces e infraestrutura.

**On-demand**: fica parado até que a sua capability seja invocada. Quando chega um
`capability.invoke` para uma capability sem provedor vivo, a sequência é:

```
invoke arrives → no live provider found
    ↓
invoke queued in pendingInvokes
    ↓
system.plugin.spawn published
    ↓
PluginInterceptor spawns child process via ProcessBuilder
    ↓
plugin registers its capabilities
    ↓
pendingInvokes queue drained → all waiting requests delivered
    ↓
[idle for idleTimeoutSeconds]
    ↓
PluginInterceptor kills the process
```

Se o provedor não consegue iniciar (`launch.command` errado, queda antes de registrar) ou não
registra dentro do timeout de on-demand (padrão 120 s), quem estava na fila recebe um
`capability.error` em vez de esperar para sempre.

Se ele cai depois de receber a chamada, quem chamou recebe o erro na hora, com `"outcome": "unknown"`:
o trabalho pode ter sido feito ou não. Um plugin com chamada em aberto não é considerado ocioso.

Isso economiza memória e CPU para tools pouco usadas. A verificação de ociosidade roda a cada 60
segundos.

---

## Conceito 9 — Idempotência e colapso single-flight

Dois problemas clássicos de sistemas distribuídos, resolvidos no nível do kernel:

### Cache de janela deslizante (idempotência)

Se o mesmo pedido chega duas vezes com o mesmo `correlationId` (por um retry, uma falha de rede
ou um bug), o segundo é respondido na hora, do cache. O processamento real acontece uma vez só.

As entradas do cache expiram após um TTL de 5 minutos, gerenciado por um agendador em segundo
plano. Só resultados de sucesso vão para o cache; erros são entregues mas não guardados, então um
retry ganha uma tentativa nova. Por padrão a chave é o `correlationId`: use um novo para cada
pedido logicamente diferente.

**Idempotência semântica (opcional).** Uma capability que declara `"idempotent": true` no seu
`plugin.json` é identificada pelo *que* é pedido (o nome mais o JSON canônico da entrada) em vez
do `correlationId`. Dois agentes fazendo a mesma busca passam a compartilhar uma
única consulta, e a resposta fica em cache por `idempotentTtlSeconds`. Cada chamador continua
recebendo a resposta com o seu próprio `correlationId`. Só capabilities de leitura devem usar isso.

### Colapso single-flight

Se um pedido idêntico chega *enquanto o primeiro ainda está sendo processado* (os dois em voo ao
mesmo tempo), o duplicado é colapsado: entra na fila junto com o primeiro. Quando o único
resultado chega, todos os chamadores em espera o recebem ao mesmo tempo, mas o trabalho foi
executado exatamente uma vez.

```
Request #1 ──────────────── processing ───────────────► result delivered
Request #2 (duplicate) ──┘  (collapsed, waits)         ► same result
Request #3 (later)     ──── cache hit ─────────────────► result in < 1ms
```

Um pedido em voo que nunca recebe um resultado (o provedor caiu) expira depois de um timeout
(padrão 10 min): todos os chamadores em espera recebem um `capability.error` e a chave é liberada.

A lógica de colapso usa um bloco atômico `compute()` num `ConcurrentHashMap` para fechar a janela
de corrida entre um cache miss e o registro em voo, sem locks explícitos.

---

## Conceito 10 — Descoberta por convenção

Nenhum arquivo central de configuração. Nenhuma varredura de anotações. Nenhum registro de
serviços.

**Descoberta de plugins**: o `PluginInterceptor` percorre a árvore do projeto no boot procurando
arquivos `plugin.json`. Cada arquivo encontrado é lido e as suas capabilities são indexadas. A
recarga a quente é disparada pelo evento do kernel `system.catalog.refresh` (um installer o
publica depois de gravar um plugin); quando a varredura termina o kernel anuncia
`system.catalog.ready`, e os consumidores releem o catálogo por `system.capability.list`.

**Carga dos interceptors**: os interceptors são nomeados como argumentos posicionais da linha de
comando. O Kernel os carrega pelo nome da classe, por reflexão, tentando estas assinaturas de
construtor em ordem:

```
1. Interceptor(KernelBus, KernelConfig)
2. Interceptor(KernelBus)
3. Interceptor()
```

**Descoberta da raiz do projeto**: o `Start.java` sobe a partir do diretório atual procurando
`kernel/Kernel.java`. Todos os caminhos são resolvidos de forma absoluta a partir dali: você pode
rodar de qualquer diretório dentro da árvore do projeto.

---

## Técnica 1 — Virtual threads (Java 21+)

Todo I/O concorrente usa **virtual threads do Java**: threads muito leves, gerenciadas pela JVM e
não pelo sistema operacional. Cada conexão de plugin ganha a sua própria virtual thread de
leitura. Cada evento recebido é despachado numa virtual thread nova.

O resultado: o sistema atende centenas de conexões simultâneas com consumo mínimo de recursos. O
código se lê como lógica sequencial simples (sem callbacks, sem futures, sem cadeias reativas),
mas executa de forma concorrente por baixo.

---

## Técnica 2 — Produtor-consumidor por conexão

Todo plugin conectado tem três componentes:

```
[Reader virtual thread] → reads frames from socket
                       → calls Kernel.route()
                       → route() calls enqueue()

[writeQueue: LinkedBlockingQueue<byte[]>] ← receives frames from routing

[Writer virtual thread] → drains the queue
                        → writes frames to socket
```

Leitura e escrita ficam totalmente desacopladas. O Kernel nunca fica bloqueado esperando um
plugin lento: ele enfileira o frame de saída e segue imediatamente. O escritor esvazia a fila no
ritmo que o socket permitir.

---

## Técnica 3 — Concorrência sem locks

O estado compartilhado entre virtual threads é gerenciado com estruturas de
`java.util.concurrent`, sem blocos `synchronized` explícitos nas estruturas de dados:

| Estrutura | Usada para |
|---|---|
| `ConcurrentHashMap` | Todos os mapas compartilhados: thread-safe sem locks globais |
| `CopyOnWriteArrayList` | Listas de provedores e de chamadores: leitura concorrente segura |
| `map.compute(key, ...)` | Verificar-e-agir atômico: fecha janelas de corrida entre leitura e escrita |
| `ConcurrentHashMap.newKeySet()` | Conjuntos concorrentes (por exemplo, a guarda contra spawn duplo) |
| `AtomicBoolean` | Guardas de execução única (por exemplo, a inicialização no `plugin.ready`) |

O padrão mais importante é o **compute atômico**, usado no `IdempotencyInterceptor` para evitar
condições de corrida entre um cache miss e o registro em voo:

```java
// Without atomic compute, two threads could both miss the cache
// and both register a new in-flight entry — causing duplicate processing.
inFlight.compute(corrId, (k, existing) -> {
    if (cache.get(corrId) != null) { /* serve from cache */ return null; }
    if (existing != null)          { existing.add(caller); return existing; } // collapse
    var first = new CopyOnWriteArrayList<>();
    first.add(caller);
    return first; // first execution — register in-flight
});
```

---

## Técnica 4 — Isolamento de processos com captura de log

Quando o `PluginInterceptor` inicia um plugin on-demand, ele usa o `ProcessBuilder` e redireciona
stdout/stderr direto para um arquivo de log:

```java
new ProcessBuilder(command)
    .directory(pluginDir.toFile())
    .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile))
    .redirectErrorStream(true)
    .start();
```

Cada plugin tem o seu arquivo de log isolado na pasta `logs/` do projeto, com o nome do seu
`launch.name`:

```
logs/Kernel.log
logs/WordCount.log
logs/Assistant.log
logs/system.log      ← every component in one timeline (LogInterceptor)
```

Os plugins escrevem em `System.out` normalmente. A captura no nível do sistema operacional é
totalmente transparente: nenhum framework de log, nenhuma configuração dentro do plugin. Um
plugin que também queira as suas linhas na linha do tempo compartilhada usa a API `Log`
(`Log.configure(id, out)`, `Log.info(...)`), que publica eventos `log.<nível>` consumidos pelo
`LogInterceptor`.

---

## Característica — Desacoplamento total

Nenhum componente sabe da existência de nenhum outro. O `CapabilityInterceptor` não importa o
`PluginInterceptor`. O `SummaryAgent` não importa o `WordCountTool`. O `ConsolePlugin` não
importa o `Agent`. As regras estão listadas em
[Arquitetura → Regras de desacoplamento](ARCHITECTURE.md#regras-de-desacoplamento).

Os componentes só se conhecem pelos **nomes dos tipos de evento** que publicam e consomem.
Trocar qualquer peça por outra implementação não exige mudar nenhum outro arquivo do sistema.

Isso significa:
- Uma capability pode ser servida por um plugin Java hoje e por um plugin Python amanhã.
- Duas implementações da mesma capability podem rodar ao mesmo tempo, e o Kernel faz o leilão
  entre elas.
- O próprio Kernel não sabe o que nenhuma capability faz: ele só move eventos.

---

## O quadro completo

```
                    ┌────────────────────────────────────────┐
                    │                KERNEL                  │
                    │                                        │
Plugin A ──UDS───►  │  ┌──────────────────────────────────┐ │
                    │  │       Interceptor Chain           │ │
Plugin B ──UDS───►  │  │  [IdempotencyInterceptor]         │ │  cache / collapse
                    │  │           ↓                       │ │
Plugin C ──UDS───►  │  │  [CapabilityInterceptor]          │ │  registry / auction
                    │  │           ↓                       │ │
                    │  │  [PluginInterceptor]              │ │  spawn / kill
                    │  │           ↓                       │ │
                    │  │  [Blackboard] [Log]               │ │  shared KV / log
                    │  │           ↓                       │ │
                    │  │  [Broadcast / Direct Delivery]    │ │
                    │  └──────────────────────────────────┘ │
                    │       ↓           ↓           ↓       │
                    └───────┼───────────┼───────────┼───────┘
                           UDS         UDS         UDS
                            │           │           │
                        Plugin A    Plugin B    Plugin C
```

Todo plugin é um processo independente do sistema operacional. O Kernel é o único ponto de
encontro. Os eventos entram, são filtrados, roteados, guardados em cache e entregues, e cada
plugin só vê o que assinou.
