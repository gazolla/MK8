# MK8 — Plano de limpeza do `kernel/`

> Documento de plano (dez/2026). Objetivo: eliminar dívidas concretas de DRY, KISS e pequenos bugs
> acumulados em `kernel/` e seus interceptors, mantendo o modelo JBang de 1 entry point
> (`kernel/Kernel.java`), preservando **todos** os caminhos de `//SOURCES` dos 30+ plugins/projetos
> e mantendo 100% da compatibilidade do protocolo UDS.

---

## 0. Invariantes (o que NÃO muda)

1. **Modelo JBang preservado:** 1 entry point (`kernel/Kernel.java`), mesmas 2 `//DEPS` (Jackson),
   sem migração para Maven/Gradle nem subpacotes agora.
2. **Zero quebra de `//SOURCES` externos:** nenhum arquivo incluído por plugins, `agent/`,
   `helpers/` ou testes muda de caminho (`KernelEvent.java`, `KernelSocket.java`, `SafePath.java`,
   `ProcessTree.java`, `Jbang.java`, `Log.java`, `interceptors/plugin/PluginBase.java`,
   `interceptors/plugin/PluginConfig.java`).
3. **Contrato público e protocolo UDS inalterados:** `EventInterceptor`, `InterceptorLifecycle`,
   `KernelBus`, `PluginBase.EventHandler`, formato de frames, eventos `plugin.*`/`capability.*`/
   `blackboard.*`/`system.*`/`log.*` e argumentos CLI do `Kernel.java` permanecem intactos.
4. **Arquivos standalone preservados:** `KernelSocket.java`, `SafePath.java`, `Jbang.java` e
   `ProcessTree.java` continuam sem dependência de Jackson (usados por `helpers/BootHelper.java` e
   `tests/Smoke.java`).

---

## 1. Passos de limpeza (abordagem evolutiva)

### Passo 1 — Corrigir bug de resposta e limpar `SecurityInterceptor`
- **Bug de destino no erro de acesso (`SecurityInterceptor.java`):** em `enforceInvoke()`, manter o
  remetente original (`String rawSource = event.source()`) separado do dono julgado
  (`String caller = owner(rawSource)`), enviando `sendDeniedError(event, rawSource, denial)` para
  que conexões efêmeras (`<pluginId>.client-<sufixo>`) recebam o `capability.error` imediatamente
  em vez de ficarem em timeout esperando resposta.
- **Substituir `runtimeCaps` por `CatalogView<CapPolicy>`:** em `SecurityInterceptor.java`,
  estagiar entradas de `system.catalog.entry` em `CatalogView` e fazer `commit()` em
  `system.catalog.ready`, eliminando vazamento de políticas antigas quando plugins são removidos ou
  atualizados.
- **Remover menção a projeto específico nos comentários:** trocar `"Kiwi's KernelClient"` por
  descrição genérica da convenção `<pluginId>.client-<suffix>`.

### Passo 2 — Eliminar alocações e re-parse no hot path de `IdempotencyInterceptor`
- **Evitar alocação de `Set` a cada evento:** substituir `subscribes().contains(type)` em
  `IdempotencyInterceptor.handles(String)` por uma constante `private static final Set<String> SUBSCRIBED`
  (compartilhada com `subscribes()`).
- **Reutilizar `Kernel.parsePrefixes(...)`:** parsear `mk8.privatePrefixes` uma única vez no
  construtor (mesmo padrão de `Kernel.java`) via `Kernel.parsePrefixes(...)`, eliminando o
  `System.getProperty` + `split(",")` repetido a cada `capability.invoke`.

### Passo 3 — Unificar varredura de `plugin.json` e reutilizar `PluginConfig` (DRY)
- **Extrair helper compartilhado de varredura (`kernel/interceptors/PluginScanner.java` ou método
  estático compartilhado):** remover o `Files.walkFileTree` e `DEFAULT_SCAN_EXCLUDE` duplicados
  entre `PluginInterceptor.findPluginFiles()` e `SecurityInterceptor.reloadFromDisk()`.
- **Adicionar `//SOURCES interceptors/plugin/PluginConfig.java` em `Kernel.java`:** reutilizar
  `PluginConfig` em `PluginInterceptor.scan()` e `SecurityInterceptor.parseManifest()` para ler
  `id`, `type`, `lifecycleMode`, `onDemand`, `persistent`, `idleTimeoutSeconds`, `launchCommand`,
  `capabilities`, `agentSeeInternalTools` e `agentToolTags` em uma única fonte de verdade.

### Passo 4 — Corrigir contrato e duplicações em `CapabilityInterceptor` + extrair `CatalogEntry`
- **Extrair `CatalogEntry` para `kernel/interceptors/CatalogEntry.java`** (ao lado de
  `CatalogView.java`, incluído em `Kernel.java`), eliminando o acoplamento oculto em que
  `PluginInterceptor` instancia um `record` definido dentro de `CapabilityInterceptor.java`.
- **Corrigir `publishes()` e `subscribes()` em `CapabilityInterceptor.java`:**
  - Remover `EVT_CATALOG_REFRESH` (declarado e listado em `publishes()`, mas nunca publicado);
  - Mover `EVT_QUERY_RESULT` de `subscribes()` para `publishes()` (ele publica `capability.query.result`
    em `handleQuery`, não subscreve).
- **Remover constantes duplicadas no mesmo arquivo:** consolidar `F_PLUGIN_ID`/`FC_PLUGIN_ID`,
  `F_CAP_NAME`/`FC_CAP_NAME`, `F_TRIGGER`/`FC_TRIGGER` e `F_BID_WEIGHT`/`FC_BID_WEIGHT`.

### Passo 5 — Ciclo de vida limpo (`onStart`) e publicação sincronizada no SDK
- **Mover timers e shutdown hook para `onStart()` (`InterceptorLifecycle`):**
  - `BlackboardInterceptor` implementa `InterceptorLifecycle` e agenda o `cleaner` (TTL) em
    `onStart()` em vez do construtor (e remove o `if (expVersion >= 0)` redundante em `handleWrite`).
  - `PluginInterceptor` agenda `checkIdlePlugins` e registra o shutdown hook em `onStart()` em vez
    do construtor — evita criar threads e hooks em testes unitários que apenas instanciam a classe
    (como `KernelTests` e `SecurityTests`; tanto `Kernel.main` quanto `TestKernel` já chamam
    `onStart()`).
- **Sincronizar envios em `PluginBase.java`:** fazer `PluginBase.registerCapabilities()` (e o
  handshake em `PluginBoot`) reutilizar `PluginBase.publish(...)`, garantindo uma única rotina de
  serialização sincronizada em `out`.

---

## 2. O que propositalmente NÃO fazer agora (KISS / evolutivo)

- **Não** mover `PluginBase.java` nem `PluginConfig.java` para fora de `kernel/interceptors/plugin/`
  (quebraria `//SOURCES` em 30+ plugins, exemplos e `mk8-conventions.md`; fica para quando o SDK
  virar JAR versionado).
- **Não** dividir `PluginInterceptor` em 3 interceptors CLI diferentes (mudaria o comando de boot de
  todos os projetos).
- **Não** alterar `PluginBase.EventHandler` (preserva 100% dos plugins existentes).
- **Não** mexer na política de `buildPluginEnv` / `llmKeyEnv` além de comentários/clareza, para não
  alterar o isolamento já testado por `SecurityTests`.

---

## 3. Testes e critérios de aceite

- **Novos casos de regressão:**
  - `tests/SecurityTests.java`: validar que o `capability.error` de um caller efêmero bloqueado
    (`untrusted.client-1a2b3c4d`) é entregue via `bus.sendTo` para `untrusted.client-1a2b3c4d` (e não
    para `untrusted`), e que `SecurityInterceptor` descarta `runtimeCaps` antigos após
    `system.catalog.ready`.
  - `tests/KernelTests.java`: validar que `CapabilityInterceptor.publishes()` contém
    `capability.query.result` e não contém `system.catalog.refresh`, e que
    `BlackboardInterceptor` / `PluginInterceptor` iniciam limpos via `onStart()`.
- **Verificação obrigatória antes do push:** todas as 17 suítes unitárias (`tests/*Tests.java`,
  incluindo `ToolsTests.java --offline`) + `jbang tests/Smoke.java --no-build`.

---

## 4. Registro de execução
- **Status:** implementado e verificado na branch `refactor/clean-kernel` (base `main` em `8deaf5a`).
- **Mudanças aplicadas:**
  - `kernel/interceptors/PluginScanner.java` e `kernel/interceptors/CatalogEntry.java` criados e incluídos em `kernel/Kernel.java` (junto com `interceptors/plugin/PluginConfig.java`).
  - `SecurityInterceptor.java`: resposta `capability.error` preservando `rawSource` para conexões efêmeras `<pluginId>.client-*`, migração de `runtimeCaps` para `CatalogView<CapPolicy>`, reuso de `PluginScanner` + `PluginConfig` e remoção de menção específica de projeto no Javadoc.
  - `IdempotencyInterceptor.java`: `SUBSCRIBED` estático compartilhado entre `subscribes()` e `handles()`, e cache de `mk8.privatePrefixes` no construtor via `Kernel.parsePrefixes(...)`.
  - `PluginInterceptor.java` e `BlackboardInterceptor.java`: reuso de `PluginScanner`/`PluginConfig`, timers/shutdown hook movidos para `onStart()` idempotente (`InterceptorLifecycle`), e remoção do `if (expVersion >= 0)` redundante em `BlackboardInterceptor.handleWrite()`.
  - `CapabilityInterceptor.java`: remoção de `CatalogEntry` (extraído), remoção de `EVT_CATALOG_REFRESH`, `EVT_QUERY_RESULT` movido de `subscribes()` para `publishes()`, e consolidação das constantes `F_*`/`FC_*`.
  - `PluginBase.java`: `registerCapabilities()` e `PluginBoot.connectAndRun()` reutilizam `PluginBase.publish(...)` sincronizado.
  - Documentação atualizada em `docs/en/ARCHITECTURE.md` e `docs/pt/ARCHITECTURE.md`.
- **Verificação executada:**
  - 17/17 suítes unitárias em `tests/*Tests.java` (incluindo `ToolsTests.java --offline`): **317 passed, 0 failed, 2 skipped** (`DocExamplesTests`: 7 passed, 1 skipped em `tools/sentiment` sem chave LLM; `ToolsTests --offline`: 22 passed, 1 skipped nas regression suites online; `KernelTests`: 31 passed; `SecurityTests`: 21 passed).
  - `jbang tests/Smoke.java` completo: **56/56** entry points JBang compilados com sucesso + **8/8** projetos E2E (`SimpleProject`, `PluginProject`, `BlackboardProject`, `SupervisorProject`, `InterceptorsProject`, `LogStorm`, `ChatAI`, `Agents`) com `SMOKE OK`.
