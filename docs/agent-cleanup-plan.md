# MK8 — Plano de limpeza do runtime `agent/`

> Documento de plano (dez/2026). Objetivo: limpar dívidas de DRY e KISS acumuladas em `agent/`
> durante a migração MK7 → MK8, mantendo o modelo JBang de 1 entry point (`agent/Agent.java`),
> todas as funcionalidades externas preservadas e zero alteração em `kernel/`.

---

## 0. Invariantes (o que NÃO muda)

1. **Modelo JBang preservado:** continua com 1 entry point (`agent/Agent.java`), sem migração para
   Maven/Gradle nem mudança de empacotamento.
2. **`kernel/` intocado** (incluindo `kernel/interceptors/plugin/PluginConfig.java`).
3. **Arquivos standalone mantidos independentes:**
   - `agent/LlmEndpoints.java` — incluído isoladamente via `//SOURCES` em `projects/Kiwi/Boot.java`
     (sem dependência de LangChain4j nem de outras classes de `agent/`).
   - `agent/SessionStore.java` — incluído isoladamente via `//SOURCES` em `tests/SecurityTests.java`
     (sem depender de `AgentCore`, `MissionRunner` ou outras classes de `agent/`).
4. **Protocolo UDS e contrato `plugin.json` inalterados.**
5. **APIs públicas de `AgentConfig`, `Agent.promptSession(String)`, `SkillLoader`,
   `CapabilityRouter`, `MissionRunner` e `AgentCore` preservadas** (getters públicos mantidos;
   apenas assinaturas internas package-private são simplificadas).

---

## 1. Passos de limpeza (abordagem evolutiva)

### Passo 1 — Remover código morto e constantes duplicadas (DRY puro)
- Remover `AgentCore.RESEARCH_CACHE_TTL_SECONDS` (constante não usada; o TTL real fica em uma
  única definição).
- Centralizar `SCOPE_SESSION` e `BB_KEY_TASK_CONTEXT` apenas em `BlackboardClient`, removendo
  as cópias em `AgentCore` e `MissionRunner`.
- Alinhar `SkillLoader.DEFAULT_MAX_TOOL_CALLS` (hoje `10`) com `MissionRunner.DEFAULT_MAX_TOOL_CALLS`
  / `PluginConfig` (`20`) para eliminar divergência quando o bloco `"agent"` estiver ausente.
- Remover o parâmetro não usado `originalQuery` de `AgentCore.publishAnswer(...)` e mudar
  `AgentCore.runActualMission(...)` para `void`.
- Manter `SessionStore.EMPTY_RESPONSE` independente de `MissionRunner` para preservar o
  carregamento standalone em `SecurityTests.java`.

### Passo 2 — Remover herança artificial e realocar utilitários deslocados (KISS)
- Remover `extends LlmEndpoints` em `LlmProviders`, usando `LlmEndpoints.Endpoint`,
  `LlmEndpoints.endpoints(...)` e `LlmEndpoints.isBlank(...)` diretamente (atualizando `AgentCore`
  e as referências internas em `tests/AgentTests.java`).
- Mover `looksLikeHallucinatedToolCall(...)` de `AgentCore` para `MissionRunner` (seu único
  consumidor).
- Unificar o truncamento `LlmProviders.cut(...)` com `AgentCore.truncate(...)` (método estático
  único).

### Passo 3 — Enxugar e cachear `AgentConfig` (DRY + menos alocações)
- Pré-instanciar `AgentView`, `LlmView`, `eventTriggers` e `capabilities` uma única vez no
  construtor de `AgentConfig` (campos `final`), eliminando `new AgentView(pc)` / `new LlmView(pc)`
  e recriação de listas a cada chamada durante os turnos.
- Manter todos os getters públicos intactos e documentar claramente a fronteira entre
  `PluginConfig` (campos compartilhados com o kernel) e `AgentConfig` (extensões exclusivas de
  agentes).

### Passo 4 — Eliminar parse duplo de JSON no loop principal (`Agent.java`)
- Em `Agent.promptSession(String)`, adicionar fast-path barato antes do `MAPPER.readTree(json)`
  (`if (!json.contains("\"chat.prompt\"")) return null;`), mantendo `Agent.promptSession(String)`
  compatível com `tests/AgentTests.java`.
- No loop principal de `Agent.main`, parsear `KernelEvent` uma única vez e repassá-lo para
  `AgentCore.dispatch(KernelEvent, String, OutputStream)` (mantendo `dispatch(String, OutputStream)`
  delegando para o overload).

### Passo 5 — Remover vocabulário residual de `"research"` do runtime genérico
- `BlackboardClient`: renomear `TAG_RESEARCH` (`"research"`) → `TAG_CONTEXT` (`"context"`).
- `AgentCore`: renomear `BB_KEY_RESEARCH_CACHE_PREFIX` (`"research.cache."`) →
  `BB_KEY_CAPABILITY_CACHE_PREFIX` (`"capability.cache."`), `researchCacheKey(...)` →
  `capabilityCacheKey(...)`, e o rótulo `"Research query: "` → `"Task: "` (mantendo
  `normalizeQueryKey` intacto).

---

## 2. O que propositalmente NÃO fazer (anti-over-engineering)
- **Não** criar abstração genérica forçada para unificar `BlackboardClient.requestReply` e
  `CapabilityRouter.trySingleInvoke`: os dois têm ~15–20 linhas com tipos de retorno (`KernelEvent`
  vs. `String`) e políticas de erro/timeout diferentes.
- **Não** migrar `agent/` para Maven/Gradle nem quebrar em subpacotes neste momento.

---

## 3. Verificação
- Após cada passo: `jbang tests/AgentTests.java`, `jbang tests/AgentPluginsTests.java`,
  `jbang tests/SecurityTests.java`.
- Ao final da branch: todas as 17 suítes unitárias (`tests/*Tests.java`, incluindo
  `ToolsTests.java --offline`) + `jbang tests/Smoke.java --no-build`.

---

## 4. Registro de execução
- **Status:** implementado e verificado na branch `refactor/clean-agent` (10/12/2026).
- **Arquivos atualizados:** `agent/Agent.java`, `agent/AgentConfig.java`, `agent/AgentCore.java`,
  `agent/BlackboardClient.java`, `agent/LlmProviders.java`, `agent/MissionRunner.java`,
  `agent/SkillLoader.java`, `tests/AgentTests.java`.
- **Invariantes verificados:** `kernel/` intocado; `LlmEndpoints.java` e `SessionStore.java`
  mantidos standalone; nenhuma API pública quebrada.
- **Verificação:** todas as 17 suítes unitárias com `0` falhas (`AgentTests` 30/30 com novo caso
  `cleanupInvariants`, `AgentPluginsTests` 24/24, `SecurityTests` 21/21, `DocExamplesTests` 7/7 com
  1 skipped por chave LLM ausente, `ToolsTests --offline` 22/22 com 1 skipped offline) e
  `Smoke.java --no-build` com `SMOKE OK`.
