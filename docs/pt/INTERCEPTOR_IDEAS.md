# Ideias de Interceptors (Roadmap / Backlog)

Candidatos a extensões transversais para o kernel MK8, organizados por área. Nenhum deles está implementado hoje em [`kernel/`](../../kernel/Kernel.java).

> Antes de colocar código dentro do kernel, consulte [Criar um Interceptor](CREATE_INTERCEPTOR.md): só preocupações transversais que precisam inspecionar todo evento do bus pertencem ao kernel. Regras de domínio pertencem a plugins na Camada 3.

---

## 1. Segurança e Controle de Acesso

| Candidato | Papel na cadeia | Notas / encaixe no MK8 |
|---|---|---|
| `AuthorizationInterceptor` | Verifica se `event.source()` tem permissão para invocar a capability antes de o `CapabilityInterceptor` rotear. | Complementar ao portão de políticas de `system/budget` no Kiwi (que aplica allow-lists por sujeito em DAGs e heartbeat). |
| `RateLimitInterceptor` | Limita invocações por plugin ou capability em uma janela de tempo, respondendo `capability.error` se excedido. | Encaixa no início da cadeia junto ao `IdempotencyInterceptor`. |

## 2. Observabilidade

| Candidato | Papel na cadeia | Notas / encaixe no MK8 |
|---|---|---|
| `TracingInterceptor` | Enriquece ou exporta `traceId`/`spanId` do `KernelEvent` (ex.: OpenTelemetry). | Aproveita `KernelEvent.CURRENT_TRACE_ID` / `CURRENT_SPAN_ID` já propagados pelo `PluginBase`. |
| `MetricsInterceptor` | Conta invocações, mede latência entre pedido e resposta e publica métricas (ex.: Micrometer/Prometheus). | Apenas observa (`intercept()` retorna `false`) ou exporta de forma assíncrona. |
| `AuditInterceptor` | Persiste um log imutável append-only dos eventos (quem invocou o quê e quando). | Deve usar fila assíncrona limitada (mesmo padrão do `LogInterceptor`) para não bloquear o roteamento com I/O em disco. |

## 3. Resiliência

| Candidato | Papel na cadeia | Notas / encaixe no MK8 |
|---|---|---|
| `CircuitBreakerInterceptor` | Monitora `capability.error` consecutivos de uma capability e abre o circuito temporariamente. | Atua sobre `capability.invoke` / `capability.error`. |
| `RetryInterceptor` | Reenvia um `capability.invoke` em caso de `capability.error` transitório (com backoff e limite de tentativas). | Seguro principalmente para capabilities com `"idempotent": true`. |
| `TimeoutInterceptor` | Aplica prazo máximo para `correlationId`s em voo e publica `capability.error` ao expirar. | Complementa o timeout em voo do `IdempotencyInterceptor` (`-Dmk8.idempotency.inFlightSeconds`). |

## 4. Transformação e Validação de Dados

| Candidato | Papel na cadeia | Notas / encaixe no MK8 |
|---|---|---|
| `ValidationInterceptor` | Valida o payload de `capability.invoke` contra o `inputSchema` da capability no catálogo (`CatalogView`). | Permite rejeitar entradas inválidas com `capability.error` antes mesmo de subir um plugin *on-demand*. |
| `TransformInterceptor` | Converte payloads entre versões diferentes de contrato de uma capability. | Útil para evoluir schemas sem quebrar chamadores antigos. |
| `EncryptionInterceptor` | Criptografa/descriptografa payloads de capabilities marcadas como sensíveis. | No Kiwi, segredos já ficam fora do barramento/LLM via `system/vault`. |

## 5. Fluxo e Orquestração

| Candidato | Papel na cadeia | Notas / encaixe no MK8 |
|---|---|---|
| `PriorityInterceptor` | Ordena ou agenda invocações conforme prioridade declarada no evento. | Cuidado com contenção: manter o despacho não bloqueante nas virtual threads de leitura. |
| `WorkflowInterceptor` | Encadeia capabilities em sequência/paralelo a partir de uma definição declarativa. | **Já implementado como plugin na Camada 3 no Kiwi**: [`projects/Kiwi/system/workflow`](../../projects/Kiwi/system/workflow/WorkflowEngine.java) (motor DAG durável em SQLite WAL), mantendo o kernel livre de estado de domínio. |
