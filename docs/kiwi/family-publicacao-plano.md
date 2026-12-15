# Modo família — merge e publicação: plano

Status: **concluído** (15/12/2026). R0 (861baea), merge na `main`, tag `v1.0.3`, os 26 plugins e
as receitas `kiwi` 1.1.0 e `family` 1.0.0 no mk8.tools, e o aceite R4 — ver §9.

## 1. Onde estamos

**Git.** A `main` (`4ec6889`, kiwi 1.0.1) não andou desde que a branch nasceu: o merge é direto
(fast-forward), sem conflitos.

**Plataforma.** O `VERSION` diz 1.0.3; a última tag é `v1.0.2`. Mudaram, desde a `v1.0.2`:
- `AccessInterceptor`, novo, e `Boot.java` (que o liga ao kernel);
- os helpers do modelo de instalação: `KernelClient`, `SecretClient` e `Workspace`.

**mk8.tools.** O site tem 34 plugins e a receita `kiwi` 1.0.1. A `t-kiwi` está à frente em 25 plugins:

| Situação | Plugins |
|---|---|
| Novos (nunca publicados) | `family`, `family-care`, `family-decide`, `tool-lists`, `tool-vision`, `google-calendar` |
| Versão nova | assistant 1.2.0, budget 1.1.0, console 2.1.0, context 1.1.0, dashboard 1.1.0, discord 1.0.0-beta.3, gmail-watch 1.1.0, plugin-installer 1.4.0, telegram 1.3.0, vault 1.3.0, workflow 1.1.0, email-sender-tool 1.2.0, gmail 1.1.0, rss-news-tool 1.3.0, tool-audio 1.1.0, tool-browser 1.4.0, tool-compute 1.1.0, tool-filesystem 1.3.0, tool-render 1.3.0 |

**Receitas.** A `kiwi` 1.1.0 e a `family` 1.0.0 estão no repositório, as duas com
`platform >=1.0.3`. Só a `kiwi` 1.0.1 está no site.

## 2. O que falta antes de publicar (fase R0, na branch)

### R0.1 Instalações existentes recebem os helpers novos
- **O problema:**
  - os helpers garantidos (`KernelClient`, `SecretClient`, `Net`, `Workspace`) só são copiados
    para a instalação no `mk8 new`;
  - um Kiwi criado com a 1.0.2 continua com os antigos, mesmo depois de atualizar a plataforma;
  - os plugins novos usam `KernelClient.invoke(…, sessão)`, `SecretClient.get(chave, sessão)` e
    `Workspace.principal/locate`, então **não compilariam** nele.
- **Proposta:**
  - o `Boot` (plataforma) passa a sincronizar, ao iniciar, os helpers garantidos da instalação com
    os do `launcher/template/helpers` da plataforma, quando diferem;
  - grava uma linha no log; são arquivos da plataforma, não do usuário;
  - um teste do launcher cobre isso.
- É a pendência que a memória da F2 deixou ("como Kiwis existentes recebem os helpers novos").

### R0.2 `requires.platform >=1.0.3` em quem compila contra os helpers novos
- **Quem muda:** budget, console, context, discord, gmail-watch, google-calendar,
  plugin-installer, telegram, workflow, email-sender-tool, gmail, tool-audio, tool-browser,
  tool-compute, tool-filesystem, tool-render, tool-lists e tool-vision.
- **Quem não muda:** assistant, dashboard, vault e rss-news-tool não usam esses helpers e ficam
  como estão.
- **Efeito:** numa plataforma antiga, o instalador recusa com mensagem clara, em vez de falhar na
  compilação.
- **Versões:** ficam as mesmas, porque nenhuma foi publicada.

### R0.3 Testes, Smoke e commit
- Todas as suítes e o Smoke, com o backup da `t-kiwi` antes.
- Commit na branch. Push só com o seu "sim".

## 3. Merge e plataforma (R1)
1. **Merge:** `main` ← `feat/family-f1` (fast-forward) e push da `main`.
2. **Tag `v1.0.3` no GitHub**, como a `v1.0.2`: é o que torna a plataforma 1.0.3 "publicada".
   - Vem **antes** dos plugins, porque eles exigem `>=1.0.3`.

## 4. Plugins no mk8.tools (R2)
- **Mesmo procedimento da Q1**, para cada plugin:
  - empacotar a partir da `t-kiwi`;
  - passar no validador do site;
  - compilar numa instalação vazia da plataforma 1.0.3;
  - publicar com o seu token;
  - baixar de volta e conferir versão e sha256.
- **Ordem:**
  1. a base de que os outros dependem: vault, context, budget, workflow, console, plugin-installer;
  2. os canais;
  3. as ferramentas;
  4. family, family-care, family-decide;
  5. assistant.
- **`google-calendar`:** veja a decisão 3.
- **Depois do `gmail` 1.1.0,** a `RegistryTests` deve passar: a falha atual é o `gmail` 1.0.0
  publicado contra o `gmail-watch` local.

## 5. Receitas no mk8.tools (R3)
- `kiwi` 1.1.0 e `family` 1.0.0, por `POST /api/recipes` com o seu token, depois que todo
  `plugin@versão` delas existir no catálogo.

## 6. Aceite (R4)
- **Num clone limpo da `main`, em pasta temporária:**
  - `jbang mk8 new kiwi teste` e `jbang mk8 new family casa` montam a partir do site, e o
    verificador do gerador passa;
  - nenhum arquivo é necessário fora do site.
- **`tests/Setup.java` remonta a `t-kiwi` pela receita publicada.**
  - Antes, confiro que o publicado é idêntico ao backup da `t-kiwi` (conteúdo e versão), porque
    hoje a `t-kiwi` é a única cópia do código.
- **Todas as suítes e o Smoke.** Esperado: só a falha conhecida do contrato do `mk8-registry` na
  `ToolsTests`, que é o card à parte.
- **Docs:** `plano-montagem.md` (registro), `family-design.md` (publicado) e a memória.

## 7. Fora deste plano
- **O seu `projects/Kiwi` (a sua instalação) não é tocado.** Atualizá-lo para a 1.0.3 e para os
  plugins novos é outra etapa, com backup e o seu "sim", depois do aceite.
- **A falha do contrato do `mk8-registry` na `ToolsTests`** é o card proposto antes
  (`task_50e644e9`).

## 8. Decisões para o dono
1. **R0.1: o `Boot` sincroniza os helpers garantidos a cada início.** *Recomendo: sim*, porque sem
   isso nenhum Kiwi existente instala os plugins novos.
   - A alternativa é pedir ao usuário para recriar a instalação.
2. **Publicar tudo junto (25 plugins + 2 receitas), em vez de só o modo família.** *Recomendo:
   sim*, porque as receitas dependem das versões novas e a plataforma é uma só.
3. **`google-calendar`:** a verificação OAuth do Google (`docs/google-oauth-verification.md`) ainda
   não foi concluída. Sem ela, cada usuário precisa criar o próprio cliente Google, como o README
   já ensina.
   - **Opção A:** publicar a 1.1.0 assim e manter nas receitas.
   - **Opção B:** tirar das duas receitas até a verificação.
   - *Recomendo A:* o plugin já funciona com o cliente do próprio usuário, e o onboarding explica
     no chat.
4. **Cada passo externo com um "sim" seu,** na ordem:
   1. push da R0;
   2. merge e push da `main`;
   3. tag `v1.0.3`;
   4. publicação dos plugins;
   5. publicação das receitas.
   - Faço um de cada vez e mostro o resultado antes do próximo.

## 9. Registro (15/12/2026)
- **R0:** 861baea, push e fast-forward da `main`; tag `v1.0.3` (anotada) no 861baea.
- **Desvio na verificação dos pacotes:** o empacotador do `mk8-registry` recusava o campo
  `account` dos segredos (F5), o que barrava `gmail-watch`, `gmail`, `email-sender-tool` e
  `google-calendar`. Corrigido no `mk8-registry` 1.5.1 (aceita `account` com `pessoal`/`casa`,
  recusa o resto; teste na `RegistryTests`), b93b626 na `main`. Por isso são **26** plugins, não 25.
- **R2:** os 26 pacotes passaram nas verificações do instalador numa instalação vazia; enviados
  pelo dono com o próprio token, cada um baixado de volta com o sha256 conferido.
- **R3:** receitas `kiwi` 1.1.0 e `family` 1.0.0 publicadas, depois de conferido que cada
  `plugin@versão` delas está no site.
- **R4:**
  - clone limpo da `main` (b93b626): `mk8 new kiwi` (37 plugins, 46 casos) e `mk8 new family`
    (33 plugins, 40 casos) montaram do site;
  - `tests/Setup.java` agora monta a `t-kiwi` da **união** das receitas `kiwi` e `family` (um
    plugin nas duas tem de estar fixado igual), porque as suítes da família compilam contra os
    plugins dela; o código remontado é idêntico ao backup (só o `app.json` muda);
  - 34 suítes com as chaves de LLM e busca: só a falha conhecida do contrato do `mk8-registry`
    na `ToolsTests` (card `task_50e644e9`); a `RegistryTests` ao vivo passou a passar.

