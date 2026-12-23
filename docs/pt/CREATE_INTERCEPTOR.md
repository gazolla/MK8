# Criar um Interceptor

Este guia mostra como construir um interceptor novo para o microkernel MK8: código que roda
*dentro* do kernel, para todo evento. Todo interceptor do sistema (`IdempotencyInterceptor`,
`CapabilityInterceptor`, `PluginInterceptor`, `BlackboardInterceptor` e `LogInterceptor`) segue
as convenções descritas aqui.

> A maioria das extensões **não** precisa de um interceptor: um plugin
> ([Manual de Plugins](PLUGIN_MANUAL.md)) roda no seu próprio processo e não consegue quebrar o
> kernel. Escreva um interceptor só para uma preocupação transversal que precisa ver todo evento
> (cache, roteamento, auditoria).

---

## O que é um interceptor?

Um interceptor é uma classe que se encaixa na cadeia de roteamento de eventos do Kernel. Antes de
qualquer evento ir para o broadcast aos plugins assinantes, o Kernel o passa pela cadeia de
interceptors, em sequência. Cada interceptor pode:

- **Observar** o evento e atualizar o seu estado interno (devolve `false`).
- **Consumir** o evento e parar todo o roteamento seguinte (devolve `true`).
- **Reagir** publicando eventos novos de volta no bus, via `KernelBus`.

Os interceptors são carregados no boot a partir dos argumentos posicionais da linha de comando:
nenhum arquivo de registro, nenhuma anotação, nenhuma configuração:

```bash
jbang Kernel.java IdempotencyInterceptor CapabilityInterceptor PluginInterceptor BlackboardInterceptor LogInterceptor MyInterceptor
```

O launcher de cada projeto monta essa linha de comando: o Kiwi lista os seus interceptors em
`launcher/Boot.java` (the platform launcher).

A ordem importa: cada interceptor vê o evento antes dos que vêm depois dele na lista.

---

## Passo 1 — Implementar `EventInterceptor`

Todo interceptor precisa implementar a interface `EventInterceptor`, definida em `Kernel.java`:

```java
interface EventInterceptor {
    boolean intercept(KernelEvent event, String json) throws Exception;
    default boolean handles(String eventType) { return true; }
    default Set<String> publishes()  { return Set.of(); }
    default Set<String> subscribes() { return Set.of(); }
}
```

### `intercept()`: o método central

Chamado pelo Kernel para todo evento que passa pelo filtro `handles()`.

| Valor devolvido | Significado |
|---|---|
| `true` | Evento **consumido**: a cadeia de interceptors para e o broadcast é totalmente pulado. |
| `false` | Só efeito colateral: a cadeia continua e o evento vai para o broadcast normalmente depois. |

**Devolva `true`** quando você tratou o evento por completo: enviou uma resposta, serviu um acerto
de cache ou iniciou um processo e não quer que o evento siga para o broadcast.

**Devolva `false`** quando você só observou o evento para atualizar o estado interno (por exemplo,
acompanhar carimbos de uso, atualizar um registro, montar um índice local).

### `handles()`: o pré-filtro

Chamado pelo Kernel *antes* de `intercept()`. Se devolver `false`, `intercept()` nunca é chamado
para aquele tipo de evento. Implemente sempre: sem ele, o Kernel chama `intercept()` para todo
evento do bus.

```java
// Exact match — most efficient
@Override
public boolean handles(String type) {
    return type.equals("my.event.invoke")
        || type.equals("my.event.result");
}

// Prefix match — useful for domain namespaces
@Override
public boolean handles(String type) {
    return type.startsWith("my.domain.");
}
```

### `publishes()` e `subscribes()`: declarações do contrato

Não são usados em runtime para rotear. O Kernel os lê uma vez no boot, para log e introspecção.
Implemente os dois para deixar o contrato do interceptor explícito e legível por máquina.

```java
@Override public Set<String> publishes()  { return Set.of("my.event.result", "my.event.error"); }
@Override public Set<String> subscribes() { return Set.of("my.event.invoke", "my.event.notify"); }
```

---

## Passo 2 — Escolher o construtor certo

O Kernel instancia os interceptors por convenção, tentando os construtores nesta ordem:

```
1. MyInterceptor(KernelBus bus, KernelConfig config)
2. MyInterceptor(KernelBus bus)
3. MyInterceptor()
```

Declare só o que você precisa:

```java
// Needs to publish events back into the bus
MyInterceptor(KernelBus bus) {
    this.bus = bus;
}

// Needs the bus + project filesystem paths (logs dir, scan root)
MyInterceptor(KernelBus bus, KernelConfig config) {
    this.bus     = bus;
    this.logsDir = config.logsOverride() != null
            ? config.logsOverride()
            : config.scanRoot().resolve("logs");
}

// No external dependencies
MyInterceptor() { }
```

O `KernelConfig` fornece:
- `config.scanRoot()`: o diretório raiz do projeto, usado para descobrir os `plugin.json`.
- `config.logsOverride()`: um diretório de logs explícito opcional (pode ser `null`).
- `config.scanExclude()`: os nomes de diretório dados com `--scan-exclude=a,b`.

> **Nunca inicie threads em segundo plano no construtor.** O `KernelBus` ainda não está ligado às
> conexões vivas no momento da construção. Use `InterceptorLifecycle.onStart()` para isso (veja o
> Passo 3).

---

## Passo 3 — Trabalho em segundo plano com `InterceptorLifecycle` (opcional)

Se o seu interceptor precisa iniciar threads, agendadores ou varreduras em segundo plano,
implemente `InterceptorLifecycle` junto com `EventInterceptor`. O Kernel chama `onStart()` logo
depois da construção, antes de começar o laço de accept. O que você publicar no barramento a partir
dali fica guardado e é entregue, em ordem, quando todos os interceptors já iniciaram.

```java
class MyInterceptor implements EventInterceptor, InterceptorLifecycle {

    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "my-interceptor-timer");
                t.setDaemon(true);
                return t;
            });

    @Override
    public void onStart() {
        // Safe to use bus here — connections are about to start being accepted.
        Thread.ofVirtual().start(this::initialScan);
        scheduler.scheduleAtFixedRate(this::periodicCheck, 60, 60, TimeUnit.SECONDS);
    }
}
```

Use uma **thread daemon** nos agendadores, para que eles não impeçam a JVM de encerrar.

---

## Passo 4 — Rotear eventos via `KernelBus`

Os interceptors nunca devem referenciar uns aos outros diretamente. Toda comunicação acontece por
eventos no bus. O `KernelBus` oferece quatro métodos:

```java
// Injects an event into the full Kernel pipeline (runs through all interceptors + broadcast)
bus.route(KernelEvent.of("my.event.out", payload, "my-interceptor"));

// Delivers a raw JSON frame directly to a specific plugin's write queue (bypasses routing entirely)
bus.sendTo("target-plugin-id", json);

// Records that pluginId is waiting for the reply with this correlationId
bus.addPendingRoute(event.correlationId(), event.source());

// Retrieves and removes the waiting plugin for a given correlationId
String callerId = bus.removePendingRoute(event.correlationId());
```

### Padrão de pedido e resposta

O padrão para rotear um pedido até um plugin e entregar a resposta a quem chamou:

```java
// On invoke: record who is waiting
private void handleInvoke(KernelEvent event) throws Exception {
    bus.addPendingRoute(event.correlationId(), event.source());
    bus.route(KernelEvent.reply(event, "target.trigger.event", event.payload(), SOURCE));
}

// On result: deliver back to the original caller
private void handleResult(KernelEvent event, String json) {
    String callerId = bus.removePendingRoute(event.correlationId());
    if (callerId != null) bus.sendTo(callerId, json);
}
```

Chame sempre `bus.removePendingRoute()` quando um resultado chega, para não vazar memória.

---

## Passo 5 — Usar `switch` para despachar os tipos de evento

A estrutura interna idiomática de `intercept()` é uma expressão `switch` que despacha para
métodos privados e, ao mesmo tempo, declara o valor devolvido:

```java
@Override
public boolean intercept(KernelEvent event, String json) throws Exception {
    return switch (event.type()) {
        case EVT_INVOKE  -> { handleInvoke(event);          yield true;  } // consumed
        case EVT_RESULT  -> { handleResult(event, json);    yield true;  } // consumed
        case EVT_NOTIFY  -> { handleNotify(event);          yield false; } // side-effect only
        case EVT_REGISTER-> { handleRegister(event);        yield false; } // side-effect only
        default          ->                                        false;
    };
}
```

Mantenha cada handler no seu próprio método privado: `intercept()` deve se ler como uma tabela de
roteamento, sem conter regra de negócio.

---

## Passo 6 — Segurança entre threads

Os interceptors recebem eventos de muitas virtual threads concorrentes. Nunca use estado mutável
sem sincronização.

| Use isto | Em vez de |
|---|---|
| `ConcurrentHashMap<K,V>` | `HashMap<K,V>` |
| `CopyOnWriteArrayList<E>` | `ArrayList<E>` |
| `map.compute(key, (k, v) -> ...)` | get + put separados |
| `ConcurrentHashMap.newKeySet()` | `HashSet<E>` |
| `AtomicBoolean` / `AtomicReference` | `boolean` / referência simples |

### O padrão do compute atômico

Quando você precisa verificar e agir de forma atômica (evitando uma corrida entre ler e
escrever), use `compute()` num `ConcurrentHashMap`:

```java
// Classic race condition — DO NOT do this:
if (!inFlight.containsKey(corrId)) {    // thread A checks here
    // ... thread B also checks here and passes
    inFlight.put(corrId, callerList);   // both threads register — duplicate execution
}

// Correct — atomic check and act:
inFlight.compute(corrId, (k, existing) -> {
    if (existing != null) {
        existing.add(event.source()); // collapse duplicate
        return existing;
    }
    var first = new CopyOnWriteArrayList<String>();
    first.add(event.source());
    return first; // first execution — register in-flight
});
```

---

## Passo 7 — Declarar constantes com os nomes dos eventos

Nunca espalhe strings literais pelo código. Declare todos os nomes de tipo de evento como
constantes privadas no topo da classe:

```java
class MyInterceptor implements EventInterceptor {

    // Events this interceptor publishes
    private static final String EVT_RESULT  = "my.event.result";
    private static final String EVT_ERROR   = "my.event.error";

    // Events this interceptor subscribes to
    private static final String EVT_INVOKE  = "my.event.invoke";
    private static final String EVT_NOTIFY  = "my.event.notify";

    // Source identifier for events emitted by this interceptor
    private static final String SOURCE = "my-interceptor";
}
```

Assim `handles()`, `intercept()`, `publishes()` e `subscribes()` referenciam todos a mesma
constante: renomeie uma vez e tudo continua em sincronia.

---

## Modelo mínimo

```java
// No JBang header — this file is included via //SOURCES in Kernel.java

import java.util.*;
import java.util.concurrent.*;

class MyInterceptor implements EventInterceptor {

    // ── Event name constants ──────────────────────────────────────────────────

    private static final String EVT_INVOKE = "my.event.invoke";
    private static final String EVT_RESULT = "my.event.result";
    private static final String EVT_ERROR  = "my.event.error";
    private static final String SOURCE     = "my-interceptor";

    // ── State ─────────────────────────────────────────────────────────────────

    private final KernelBus bus;

    // ── Construction ──────────────────────────────────────────────────────────

    MyInterceptor(KernelBus bus) {
        this.bus = bus;
    }

    // ── Contract declarations ─────────────────────────────────────────────────

    @Override public Set<String> publishes()  { return Set.of(EVT_RESULT, EVT_ERROR); }
    @Override public Set<String> subscribes() { return Set.of(EVT_INVOKE); }

    // ── EventInterceptor ──────────────────────────────────────────────────────

    @Override
    public boolean handles(String type) {
        return type.equals(EVT_INVOKE);
    }

    @Override
    public boolean intercept(KernelEvent event, String json) throws Exception {
        return switch (event.type()) {
            case EVT_INVOKE -> { handleInvoke(event); yield true; }
            default         ->                              false;
        };
    }

    // ── Handlers ──────────────────────────────────────────────────────────────

    private void handleInvoke(KernelEvent event) throws Exception {
        try {
            String result = process(event.payload());
            String payload = KernelEvent.MAPPER.writeValueAsString(Map.of("result", result));
            bus.route(KernelEvent.withCorrelation(
                    EVT_RESULT, payload, SOURCE,
                    event.correlationId(), event.sessionId()));
        } catch (Exception e) {
            String payload = KernelEvent.MAPPER.writeValueAsString(Map.of("reason", e.getMessage()));
            bus.route(KernelEvent.withCorrelation(
                    EVT_ERROR, payload, SOURCE,
                    event.correlationId(), event.sessionId()));
        }
    }

    private String process(String payload) throws Exception {
        // your logic here
        return "processed: " + payload;
    }
}
```

---

## Modelo com trabalho em segundo plano

```java
class MyInterceptor implements EventInterceptor, InterceptorLifecycle {

    private static final String EVT_INVOKE  = "my.event.invoke";
    private static final String EVT_REFRESH = "my.event.refresh";
    private static final String SOURCE      = "my-interceptor";

    private final KernelBus bus;
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "my-interceptor-timer");
                t.setDaemon(true);
                return t;
            });

    MyInterceptor(KernelBus bus) { this.bus = bus; }

    @Override
    public void onStart() {
        Thread.ofVirtual().start(this::initialLoad);
        scheduler.scheduleAtFixedRate(this::periodicCheck, 60, 60, TimeUnit.SECONDS);
    }

    @Override public Set<String> publishes()  { return Set.of(); }
    @Override public Set<String> subscribes() { return Set.of(EVT_INVOKE, EVT_REFRESH); }

    @Override
    public boolean handles(String type) {
        return type.equals(EVT_INVOKE) || type.equals(EVT_REFRESH);
    }

    @Override
    public boolean intercept(KernelEvent event, String json) throws Exception {
        return switch (event.type()) {
            case EVT_INVOKE  -> { handleInvoke(event);   yield true;  }
            case EVT_REFRESH -> { Thread.ofVirtual().start(this::initialLoad); yield false; }
            default          ->                                               false;
        };
    }

    private void initialLoad() { /* scan, fetch, or initialize state */ }
    private void periodicCheck() { /* cleanup, expiry, health check */ }
    private void handleInvoke(KernelEvent event) throws Exception { /* business logic */ }
}
```

---

## Carregar sem editar a plataforma

A partir do MK8 1.0.5, o `launcher/Boot.java` acrescenta interceptors à pilha padrão a partir de fora
do código da plataforma. A aplicação os declara no seu `app.json`, em `"kernel"`, ou num `kernel.json`
ao lado dele (o mesmo objeto, sem o nível `"kernel"`):

```json
{
  "kernel": {
    "extraSources": ["interceptors/audit/AuditInterceptor.java"],
    "interceptors": ["before:SecurityInterceptor:AuditInterceptor"]
  }
}
```

O ambiente faz o mesmo para uma execução, com os itens separados por `,` ou `;`:
`MK8_EXTRA_SOURCES` e `MK8_EXTRA_INTERCEPTORS`. A ordem é `app.json`, `kernel.json` e depois o
ambiente, cada um aplicado sobre o resultado do anterior.

| Item em `interceptors` | Onde entra |
|---|---|
| `before:<Alvo>:<Nome>` | Logo antes de `<Alvo>`; o primeiro da pilha, se o alvo não estiver carregado |
| `after:<Alvo>:<Nome>` | Logo depois de `<Alvo>`; o último, se o alvo não estiver carregado |
| `<Nome>` | O último, a menos que já esteja na pilha |

Um caminho relativo é procurado em `kernel/` e depois na pasta da aplicação; um caminho absoluto é
usado como está.

Por padrão, o kernel avisa que não conseguiu carregar um interceptor e sobe sem ele. Quando o
interceptor impõe algo (segurança, auditoria), inicie com `--strict-interceptors` ou
`MK8_STRICT_INTERCEPTORS=true`: aí o kernel se recusa a subir.

---

## Checklist

Antes de entregar o seu interceptor, confira:

- [ ] `handles()` está implementado e filtra só os tipos de evento que importam.
- [ ] `intercept()` devolve `true` só quando o evento foi totalmente tratado.
- [ ] `intercept()` devolve `false` quando só atualiza o estado interno.
- [ ] `publishes()` e `subscribes()` listam todos os tipos de evento com exatidão.
- [ ] Todo estado mutável usa estruturas de `java.util.concurrent`.
- [ ] Nenhuma referência direta a outra classe de interceptor: só eventos.
- [ ] Threads em segundo plano (se houver) iniciam em `onStart()`, não no construtor.
- [ ] `bus.removePendingRoute()` é chamado sempre que um resultado é entregue.
- [ ] O arquivo-fonte e o nome da classe estão declarados no `app.json` ou no `kernel.json` da aplicação ([acima](#carregar-sem-editar-a-plataforma)); nas demos, na linha de comando do kernel montada pelo `Start.java`.
- [ ] O kernel continua genérico: nenhum id de plugin, nome de projeto ou evento definido por plugin no interceptor.
- [ ] `jbang tests/KernelTests.java` passa, com um teste para o comportamento novo.

Veja [Ideias de Interceptors](INTERCEPTOR_IDEAS.md) para um backlog organizado de candidatos a interceptors do kernel.
