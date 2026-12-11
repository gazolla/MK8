# Plano — plugins instaláveis e o MK8 limpo

Objetivo: o Kiwi (ou qualquer aplicação MK8) leva só o núcleo e instala, atualiza e remove plugins
do mk8.tools. Plugins oficiais vivem num repositório próprio; os de terceiros, nos repositórios
deles, com uma cópia imutável no mk8.tools. Método: KISS, DRY, evolutivo. Cada etapa deixa o Kiwi
funcionando e o smoke verde. **O kernel não muda em nenhuma etapa.**

## O que já existe (levantamento)

| Peça | Já faz | Falta |
|---|---|---|
| Kernel (`PluginInterceptor`) | `system.catalog.refresh` refaz o catálogo do zero (plugin apagado some); `system.plugin.stop` para sem reinício automático; `system.plugin.restart` inicia um plugin persistente; `system.plugin.list` | nada |
| `plugin-installer` (system) | instala de uma pasta (`bundlePath`) com teste num kernel isolado, backup e rollback; para um plugin já instalado faz proposta com diff → `apply` (**isso já é "atualizar"**); refresh no fim | **remover** |
| `mk8-registry` (tool) | `search` (marca os instalados), `inspect` (autor, versões, sha256, segredos, `requires`), `fetch` (baixa, confere sha256, desempacota) | dizer **qual versão está instalada** e se há **atualização** |
| mk8.tools | valida `requires {plugins, capabilities}` no envio | nada |
| Boot | sobe o kernel e os plugins persistentes encontrados por `plugin.json` | nada |

## Simplificações em relação ao que conversamos

1. **Sem `mk8.lock` por enquanto (YAGNI).** O `plugin.json` de cada pasta já tem `id` e `version`, e o
   sha256 só importa no download, que o `fetch` já confere. "O que está instalado" = as pastas;
   "há atualização" = comparar a versão local com a do mk8.tools. O lock só volta se o gerador
   (etapa 3) precisar fixar versões, e aí ele é a própria **receita** da aplicação.
2. **Atualizar não é capacidade nova:** é `fetch` + `propose` + `apply`, que já existem.
3. **`requires` não é campo novo:** já existe (`plugins`, `capabilities`) e é validado no mk8.tools. Só
   falta preenchê-lo nos plugins e o instalador conferir antes de instalar.
4. **Pastas por tipo** (`tools/`, `system/`, `agents/`), como hoje.

## Etapa 1 — gestão de plugins ✅ (feita)

Pesquisar, ver instalados (com a situação no registro), instalar/atualizar, remover, conferir e
publicar — ver o README do Kiwi (Plugin Installer, MK8 Registry) e mk8.tools/tokens.

### Como estava planejada

- `tool.plugin.remove {id, purgeData?}` no `plugin-installer`: `system.plugin.stop` → move a pasta
  para `_backup-<id>-<ts>/` (desfaz se algo falhar) → `system.catalog.refresh` → apaga o backup.
  Mantém segredos e `data/` (só apaga com `purgeData`). Pede aprovação do dono, como instalar.
- Plugins essenciais não se removem: `"core": true` no `plugin.json` (vault, assistant, console,
  plugin-installer, mk8-registry, context, budget, triage, heartbeat, workflow). Declarativo, viaja
  com o plugin.
- Antes de instalar, o instalador confere `requires` contra o catálogo vivo e recusa com a
  explicação ("precisa de `secret.get`, que esta aplicação não oferece").
- `mk8-registry`: `search` e `inspect` mostram `installedVersion` e `updateAvailable`.
- Preencher `requires` nos plugins que usam o cofre, `owner.notify` ou os eventos de conversa.
- Testes, smoke, docs, commit.

## Etapa 2 — repositório `mk8-plugins`

- Criar `gazolla/mk8-plugins`: uma pasta por plugin oficial (código, `plugin.json`, README,
  `regression.json`, teste), mais `shared/` com os helpers que vários plugins usam (Pairing,
  Channel, ChatRender…). O empacotador embute esses helpers em cada pacote (já faz).
- Trazer para o repositório as ferramentas que hoje estão no meu rascunho: o **empacotador** e o
  **gate** (`jbang publish.java <plugin>` → valida, testa, publica no mk8.tools).
- Mover os plugins opcionais para lá: telegram, discord, gmail, gmail-watch, google-calendar,
  weather, crypto, rss, search, browser, render, audio, email, mcp, dashboard (a decidir).
- No Kiwi, eles deixam de vir no repositório e passam a ser instalados. Para desenvolver: o
  instalador já aceita uma pasta local (`bundlePath`), então `jbang dev-install <pasta>` instala a
  cópia de trabalho.
- `docs/google-oauth-verification.md` e afins mudam junto com o plugin.

## Etapa 3 — receita da aplicação e o gerador

- Uma receita no mk8.tools (tipo `app`): os arquivos da aplicação (Boot, Start, Onboard, agentes,
  helpers) + a lista de plugins do núcleo (`id@versão`) + os opcionais oferecidos no onboarding.
- `jbang https://mk8.tools/new kiwi meu-kiwi`: cria a pasta, baixa o kernel (release do MK8 no
  GitHub) e as peças, confere os sha256 e mostra o que vai baixar antes. O onboarding pergunta
  Telegram? Gmail? Agenda? e instala só o escolhido.
- Atualizar nunca toca no que é do usuário: `.env`, cofre, `data/`, `workspace/`.

## Etapa 4 — MK8 limpo

- Quando o Kiwi gerado passar no smoke de ponta a ponta: o repositório MK8 fica com kernel, SDK,
  testes do kernel e o gerador. A aplicação Kiwi (Boot, Start, Onboard, agentes, helpers) vai para
  o `mk8-plugins` como receita, ou para um repositório `kiwi` próprio (decidir na hora).

## Decisões pendentes

- Quais plugins são `core` (lista proposta na etapa 1).
- `dashboard` e `mcp`: núcleo ou opcional.
- Onde fica a aplicação Kiwi na etapa 4.
