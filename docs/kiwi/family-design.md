# Kiwi — Plano do modo multiusuário (famílias e times pequenos)

> Documento de design (rascunho vivo, dez/2026). Objetivo: um mesmo Kiwi atender **5 a 10
> pessoas de confiança** — uma família ou um time pequeno — com **papéis**, **espaços
> compartilhados** e **privacidade entre elas**, sem virar um sistema multi-inquilino. Segue os
> princípios do `steward-design.md` e do `troubleshooter-design.md`: kernel e `agent/` fechados
> (só correções genéricas), KISS, DRY, desacoplamento, evolução por fases, governança antes de
> autonomia.
>
> **Ideia central: tudo é espaço.** O espaço pessoal de alguém é um espaço de uma pessoa só; a
> casa é o espaço do admin; a família e um projeto são espaços compartilhados. Uma regra de acesso
> só — "você é membro deste espaço?" — vale para arquivos, objetivos, rotinas, avisos e chaves.
>
> **Pré-requisito:** o plano de concorrência ([concorrencia.md](concorrencia.md)) concluído —
> gravação atômica e versão otimista nos arquivos, ordem por conversa, histórico seguro. Este
> plano só os usa; não os repete.
>
> **Publicado (15/12/2026):** MK8 1.0.3 (tag `v1.0.3`) e, no mk8.tools, a receita `family` 1.0.0
> (`jbang mk8 new family <nome>`) com `family`, `family-care` e `family-decide` 1.0.0 — fases
> F0–F7 deste plano. Registro em [family-publicacao-plano.md](family-publicacao-plano.md) §9.

---

## 0. Ponto de partida — o que já existe e o que supõe um dono só

| Já funciona com várias pessoas | Supõe um dono só |
|---|---|
| Allow-list por canal (`TELEGRAM_ALLOWED_USERS=a,b,c`), negado por padrão | **Todo** usuário permitido é tratado como dono: aprova, configura chaves, instala, apaga rotinas |
| Uma sessão por conversa (`tg-<conversa>`), histórico separado | `owner.notify`, `system.error` e notas `📌`/`#N` vão para **todas** as conversas permitidas |
| O `sessionId` viaja: canal → agente → delegação → blackboard (escopo `session`) → workflow | Um `User.md` só (perfil e preferências de uma pessoa) |
| | Objetivos, diário, workspace e memória dos agentes compartilhados |
| | Cofre com uma chave por nome (`EMAIL_SMTP_PASSWORD`): uma conta de e-mail para todos |
| | Orçamento único: uma pessoa pode gastar a cota do dia da casa |
| | Dashboard e log ao vivo mostram o texto de prompts e respostas |

**Diagnóstico:** a identidade de quem pede já existe na ponta (o canal sabe quem fala) e a sessão
já atravessa o sistema, mas **ninguém traduz sessão → pessoa**, e nenhum armazenamento sabe de
quem é cada dado.

---

## 1. Decisões (confirmadas com o dono, 03–04/12/2026)

1. **Público:** famílias e times pequenos, **5 a 10 pessoas**. Nada de "família" fixo no código.
2. **Espaço é o único escopo.** Todo dado guardado pertence a um espaço:

   | Espaço | Membros | Exemplos |
   |---|---|---|
   | **pessoal** (id = o da pessoa, ex.: `ana`) — implícito, um por pessoa | só ela | conversas, perfil, objetivos próprios, e-mail, arquivos |
   | **compartilhado** (ex.: `familia`, `projeto-x`) | quem o admin incluir | lista de compras, calendário, a viagem, um projeto |
   | **casa** — implícito | os admins | Soul, chave do LLM, plugins, logs, rotinas e incidentes do sistema |

   **Uma regra de acesso:** só quem é membro do espaço vê e mexe no que é dele.
3. **Papéis:** `admin` e `membro`. Outros nomes (ex.: `criança`) podem existir na configuração e
   ser usados em `roles` (§2.7); o código só conhece `admin` e "o papel está na lista?".
4. **O admin não vê o conteúdo dos outros** — isso **sai da regra 2**: o admin não é membro do
   espaço pessoal da Ana. Ele vê uso, custo, tools usadas e incidentes do sistema (metadados). A
   privacidade é **por regra do Kiwi**, não criptográfica: o admin administra a máquina e pode ler
   o disco. Isso é dito a cada pessoa na entrada.
5. **Registro de pessoas em `data/users.json`**, sem SQLite (até ~10 registros, quase nunca
   mudam). **Um único escritor** — o plugin `context`, que já é dono do `mind/`; **os demais leem**
   por um helper comum (`helpers/People.java`), como já leem o workspace pelo `Workspace.java`.
   O registro guarda só identidade.
6. **Segredos no cofre, por espaço:** `EMAIL_SMTP_PASSWORD@ana` (pessoal), `…@vendas` (conta de um
   espaço), sem sufixo = casa (como hoje). **O sufixo é posto pelo cofre, a partir da sessão** —
   nunca escolhido pela LLM nem pela tool.
7. **Privacidade no código, nunca no prompt.** A LLM não decide quem vê o quê.
8. **Checar na hora do uso, não reagir a eventos.** Cada plugin confere o registro quando age (a
   rotina de quem saiu não roda; o cofre não entrega a chave de quem saiu). Um evento só,
   `people.changed`, para quem precisa recarregar (canal, dashboard) — o `system.catalog.ready`
   das pessoas.
9. **Uma sessão é sempre de uma pessoa**, também em grupo (§2.2).
10. **Aprovação:** o admin aprova o que é da casa (inclusive os próprios pedidos, como hoje); cada
    pessoa aprova o que é da conta dela.
11. **Onboarding declarativo por plugin** (§2.8): o Kiwi conduz a conexão das contas lendo o
    manifesto; nenhum plugin escreve código de onboarding.
12. **Convites só depois da privacidade:** a Fase 2 termina separando os dados por espaço; só então
    `/entrar` é liberado. Sem "membro restrito" temporário.
13. **Um Kiwi só; o modo vem do número de pessoas** (decidido em 05/12/2026). Não há uma escolha
    "individual ou family/team" no onboarding nem duas distribuições: um Kiwi com uma pessoa é um
    family de um membro, e vira family/team quando o admin convida alguém. Uma escolha à parte
    diria de novo o que o registro já diz — e as duas poderiam discordar. Alternativa descartada:
    um Kiwi por pessoa com uma pasta compartilhada (menos trabalho, mas sem um bot só, sem lembretes
    cruzados, sem admin, e uma instância inteira por pessoa).
14. **Cada fase preserva o uso individual.** O código do family existe também para quem usa
    sozinho; nenhuma fase pode mudar o que essa pessoa vê. Toda fase termina com (a) as suítes
    atuais passando **sem alteração** — elas testam o uso individual — e (b) o teste V0 (§4).
15. **Um código, duas receitas** (14/12/2026). O código do family entra nos plugins, fase a fase,
    e a receita `kiwi` também o recebe. A receita `family` é **curadoria**: tira o que confunde uma
    família (coder, creator, crypto-quote-tool, mcp, rss-news-tool, tool-compute, discord) e põe os
    plugins de família (§7). Uma receita só escolhe plugins; ela não liga modo nenhum — a decisão
    13 continua: o modo vem do registro. A `family` só é publicada quando há convites (depois da F2).
16. **A família é um plugin; a política é genérica** (revista em 14/12/2026, F1 —
    `docs/kiwi/family-f1-redesenho.md`). A primeira versão desta decisão (um `People.java` em cada
    pacote, depois um helper da plataforma lendo `data/users.json`) espalhava a família por oito
    plugins e caiu antes do commit. Agora: o plugin `family` é o único que sabe o que é pessoa;
    ele publica um contrato genérico, `access.policy` (principais com sessões, contas, `guarded`,
    `notices`). O kernel ganha um interceptor novo, `AccessInterceptor`, que barra numa conversa as
    capacidades marcadas `"guarded": true` no `plugin.json` — sem código nos plugins. Canais e
    `context` aplicam a política se a ouvirem; sem o `family`, tudo é como antes. O grupo por
    pessoa sai da Fase 4 e vira a F3 (§7).

### 1.1 Família x time — o mesmo modelo

| | Família | Time pequeno |
|---|---|---|
| Espaços compartilhados | um (`familia`, todos) | vários (projetos, áreas) |
| Contas | pessoais (Gmail de cada um) | pessoais + de um espaço (`vendas@` = `KEY@vendas`) |
| Papéis | admin, membro, (criança — Fase 4) | admin, membro |

**Depois, se um time pedir (YAGNI):** gestores por espaço e "ninguém aprova o próprio pedido";
admin com acesso ao conteúdo para auditoria; orçamento por espaço; SSO; convidados externos;
retenção/LGPD formal (Fase 4).

### 1.2 Encaixe na arquitetura — sem peça nova

"Pessoa" **não é um tipo de plugin** (plugins executam; pessoa é dado), **não é um interceptor** e
**não entra no kernel** ("usuário" é conceito de domínio do Kiwi; outro projeto sobre o MK8 pode
não ter pessoas). Entra como **dado da distribuição**, pelo padrão que o Kiwi já usa:

```
┌─ Kernel MK8 (genérico) ─────────────────────────────────────────┐
│  barramento, KernelEvent, interceptors (plugin, capability,     │
│  security, blackboard, idempotency, log)                        │
│  sessionId = campo OPACO do envelope → o kernel carrega, não    │
│  interpreta.                              ◄── a única "costura" │
└─────────────────────────────────────────────────────────────────┘
┌─ Distribuição Kiwi ─────────────────────────────────────────────┐
│  plugins de sistema   context ── DONO do registro (users.json)  │
│                       vault, budget, workflow, triage, canais…  │
│  agentes              assistant, planner… (só leem o contexto)  │
│  tools                email, filesystem… (usam a pessoa)        │
│  helpers              Channel, Workspace, SecretClient,         │
│                       People ◄── novo, só leitura               │
└─────────────────────────────────────────────────────────────────┘
```

| Dado | Dono (plugin de sistema) | Quem lê (helper) |
|---|---|---|
| `mind/` (Soul, User, Goal) | `context` | tools `context_*` |
| Arquivos do dono | `filesystem` | `Workspace.java` |
| Segredos | `vault` | `SecretClient.java` |
| **Pessoas e espaços** | **`context`** | **`People.java`** |

- **A costura com o kernel é só a sessão.** `sessionId` já é um campo do `KernelEvent`; o kernel o
  leva de ponta a ponta sem dar significado. O Kiwi o interpreta fora (`People.resolve`) — como o
  kernel roteia `capability.invoke` sem saber o que é um e-mail.
- **Manifestos:** o kernel lê o `plugin.json` como árvore JSON e ignora campos que não conhece;
  `roles`, `onboarding` e `secrets[].help` entram sem mudar o kernel, e quem os interpreta é o Kiwi.
- **Regra:** o kernel não sabe o que é pessoa. Se algum dia precisar de um mecanismo novo (§2.7),
  ele é genérico ("uma capacidade pode declarar um requisito, verificado por uma capability
  externa"), nunca "usuário".

| Camada | Muda? |
|---|---|
| Kernel | não |
| Runtime dos agentes (`agent/`) | não — os agentes sabem quem fala pelo `context.status` (que já chamam) e pela persona (texto) |
| Plugins de sistema | cada um no seu assunto: `context` (registro), `vault` (sufixo), canais (allow-list), budget (gasto por pessoa), workflow/triagem (dono e destino) |
| Tools | só as que usam conta pessoal ou arquivos: repassam a sessão ao `SecretClient` e respeitam o espaço |
| Helpers | um novo: `People.java` |

---

## 2. Componentes

### 2.1 Registro de pessoas (análogo ao catálogo de capabilities)

Funciona **do mesmo jeito que o catálogo de capabilities**, mas **separado** dele (pessoas não
executam nada, não entram no catálogo de tools nem no leilão):

| Capabilities (hoje) | Pessoas |
|---|---|
| **Manifesto** declarado por plugin | **Ficha**: id, nome, papel, `channels` (como falar com ela) |
| `capability.register` — o plugin anuncia o que sabe fazer | `person.register` — um convite aceito registra a pessoa |
| Um registro, num lugar (o kernel) | Um registro, num lugar: `data/users.json`, escrito só pelo `context` |
| `system.capability.list` — descobrir o catálogo | `person.list` — o diretório, **filtrado por quem pergunta** |
| `system.catalog.ready` — o catálogo mudou | `people.changed` — o registro mudou |
| Agentes recebem o catálogo como tools | Agentes recebem as pessoas visíveis no `context.status` (§2.9) |

**Onde a analogia não vale:** o diretório responde diferente para cada um (só quem divide um espaço
comigo; o admin vê todos); uma pessoa não se anuncia sozinha — só entra por convite de um admin; e
não há leilão nem roteamento.

```json
{
  "people": {
    "gazolla": { "name": "…",   "role": "admin",  "channels": ["telegram:123456789", "console:local"] },
    "ana":     { "name": "Ana", "role": "membro", "channels": ["telegram:987654321"] }
  },
  "spaces": {
    "familia": { "name": "Família", "members": ["gazolla", "ana"], "channels": ["telegram:-100555"] }
  },
  "invites": { "K7Q2-9M": { "name": "Pedro", "role": "membro", "spaces": ["familia"], "expires": "2026-12-05T20:00" } }
}
```

Só os espaços **compartilhados** são guardados; o pessoal (`ana`) e a casa são implícitos. O
`channels` de um espaço são os grupos dele. A pessoa **nasce** no `person.register` (o convite
guarda nome, papel e espaços até lá).

**Leitura — o helper `People.java`** (só leitura; recarrega quando o arquivo muda):

| Função | O que faz |
|---|---|
| `resolve(sessionId)` | sessão → `{id, name, role, spaces, active}`. `tg-123456789` → `telegram:123456789` → pessoa; o sufixo do `/reset` (`tg-123456789-ab12cd`) é ignorado; a sessão de grupo `tg--100555:987654321` → a pessoa, com `active` = o espaço do grupo; desconhecida → nada |
| `member(person, space)` | a regra única de acesso |
| `canNotify(from, to)` | o admin avisa qualquer pessoa ou espaço; um membro, um espaço do qual é membro ou alguém que divide um espaço com ele |

Nenhum plugin depende do `context` estar de pé para saber quem é quem (V10).

**Escrita — capacidades do `context`** (o único escritor; grava de forma atômica e publica
`people.changed`):

| Capacidade | Chamada por | Por quem (papel) | O que faz |
|---|---|---|---|
| `person.list {space?}` | agentes (tool) | qualquer pessoa | o diretório filtrado; sem conteúdo (só lê) |
| `person.invite {name, role, spaces?}` | assistant (tool) | admin | código de uso único (24 h) — liberado no fim da Fase 2 |
| `person.register {code, channel}` | canal | quem tem o código | o código vira a pessoa (ou um novo canal dela); começa a entrevista de perfil e o convite a conectar serviços |
| `person.update {person, role?, name?}` | assistant (tool) | admin (o nome: a própria pessoa) | altera a ficha |
| `person.remove {person}` | assistant (tool) | admin | tira o acesso; apagar os dados é um passo à parte, com confirmação |
| `space.set {space, name?, members?, channels?}` | assistant (tool) | admin | cria/altera um espaço compartilhado |
| `space.use {space}` | assistant (tool) | membro do espaço | muda o espaço ativo da sessão ("estou no projeto X") |

**O registro guarda só identidade.** Cada informação fica com o seu dono:

| Informação | Onde fica | Exemplo |
|---|---|---|
| Segredos | o **cofre**, `KEY@<espaço>` | a senha de app do e-mail da Ana |
| Preferências que a LLM usa | o **perfil** `mind/users/<id>/User.md` | "moro em Curitiba", "assino como Ana S." |
| Dados do plugin | **o próprio plugin**, por espaço | as rotinas da Ana (workflow), o calendário padrão dela |
| Espaço ativo de cada sessão | `data/active-spaces.json` (escrito pelo `context`, lido pelo helper) | a Ana está no `projeto-x` |
| "Está conectada?" | **não é guardado** — calculado | `onboarding.account` + `secret.has` |

Por quê: o registro não conhece plugins (instalar ou remover um não o toca, nem deixa lixo) e
nunca guarda nada sensível.

### 2.2 De onde vem "quem pediu"

- **Da sessão, no envelope do evento — nunca da entrada da LLM.** Os agentes **não passam o id da
  pessoa** (a LLM poderia errar ou forjar): a sessão é posta pelo canal e pelo runtime do agente
  em todos os eventos — isso já funciona hoje.

  ```
  Ana (Telegram) ──► canal: sessão tg-987654321
     ──► assistant ──► planner/researcher ──► tool.email.send
          (a sessão vai em todos os eventos, automaticamente)

  tool.email.send:
     1. People.resolve(sessão)        → ana, membro, ativo: ana   (leitura local)
     2. roles da capacidade           → ok?  (ponto central, §2.7)
     3. SecretClient.get(KEY, sessão) → o cofre resolve ana + account → EMAIL_SMTP_PASSWORD@ana
     4. seus próprios dados           → os do espaço ativo da Ana
  ```

- **A pessoa como alvo:** "avise a Ana" leva o id como argumento (`space.notify {to: "ana"}`), e
  o código confere `canNotify`. Um argumento diz **para quem** é a ação, nunca **quem** pede. Pela
  mesma regra, uma tool que aceite `sessionId` no input (ex.: `system.<canal>.send`) valida que o
  alvo é de um espaço de quem pede.
- **Trabalho de fundo** (rotinas, lembretes, ciclos do steward) grava o **espaço** e a **pessoa
  dona** na criação e, ao rodar, usa uma sessão que resolve para essa pessoa; se ela não existe
  mais, não roda. O formato dessa sessão é decidido na Fase 0.
- **Grupos — uma sessão por pessoa no grupo.** O canal abre uma sessão por (grupo, pessoa) —
  `tg-<grupo>:<usuário>` — e responde no grupo; o espaço ativo é o do grupo. Assim "uma sessão é de
  uma pessoa" vale em todo lugar, sem campo novo no envelope (kernel intocado), e o Kiwi não mistura
  o fio de uma pessoa com o de outra. Implementação na Fase 4; a forma fica reservada desde a Fase 1.

### 2.3 O espaço ativo

Toda sessão tem um espaço ativo: por padrão o **pessoal**; num grupo, o **do grupo**; numa conversa
privada, o que a pessoa escolheu ("estou no projeto X" → `space.use`; vale até mudar). É onde se
guarda o que nasce na conversa e o que se pode dizer ali. "Coloca na lista da família" /
"compartilhe com a família" grava ou copia no espaço `familia` (`space.share`), sem mudar o ativo.

### 2.4 Armazenamentos por espaço

| Armazenamento | Muda para |
|---|---|
| Perfil | `mind/users/<id>/User.md` (o atual vira o do admin) |
| Soul | uma, da casa; o tom por pessoa fica no perfil |
| Objetivos e diário | `mind/spaces/<espaço>/…`; as notas de um objetivo vão aos membros do espaço |
| Workspace | `workspace/<espaço>/`; `tool.filesystem.op` e o `promote` só enxergam os espaços da pessoa |
| Scratch dos agentes | `scratch/<agente>/<espaço>/` |
| Blackboard | o escopo `session` já isola; escopos mais largos levam o espaço na chave |
| Rotinas e lembretes | campos `space` e `owner`; a lista mostra as dos espaços da pessoa |
| Aprovações | campo `space`: as da casa e as de um espaço compartilhado → o admin decide (gestores por espaço: Fase 4); as do espaço pessoal → a própria pessoa |
| Orçamento | contador e cota por pessoa (o espaço pessoal); o total da casa continua |
| Cofre | `KEY@<espaço>`; sem sufixo = casa |
| Incidentes (triagem) | do sistema → casa (o admin); de uma rotina → o espaço dela, em linguagem simples |
| Busca no diário (`memory.db`) | **um índice, cada entrada com o seu espaço**; a busca filtra pelos espaços de quem pergunta. Sem isso, o diário separado por espaço vazaria pela busca (V23) |
| Histórico das conversas (`sessions-<agente>.db`) | já é por pessoa: uma sessão é sempre de uma pessoa (decisão 9), também em grupo; nada muda |
| Configuração das LLMs, prompts dos agentes (`persona.md`, `mind.md`) | da **casa**: só o admin muda (pelo instalador); lidos quando o agente sobe. A chave da LLM é uma só; o custo de cada pessoa sai do orçamento por pessoa. Modelo ou chave por pessoa: não (YAGNI) |
| Dashboard / log ao vivo / logs | o texto só das sessões do próprio admin; das outras, metadados (quem, tool, custo) |

### 2.5 Avisos dirigidos

`owner.notify` e `owner.inform` ganham destino: `to` = um **espaço** (o pessoal de alguém ou um
compartilhado); sem destino = casa (o admin) — compatível com hoje. O canal entrega só nas
conversas dos membros desse espaço. Quem publica com destino é código de confiança (triagem,
budget, workflow) ou o `space.notify` (§2.9), que confere `canNotify` antes. Um caminho só.

### 2.6 Contas e chaves (cofre)

O `onboarding.account` do plugin (§2.8) é uma **lista de onde procurar**, em ordem:

| `account` | Comportamento | Exemplo |
|---|---|---|
| `["pessoal"]` | só `KEY@<pessoa>` | e-mail: a Ana nunca envia pela conta de outro |
| `["casa"]` (padrão, como hoje) | só `KEY`; só o admin configura | clima, busca, chave do LLM |
| `["espaco", "pessoal"]` | `KEY@<espaço ativo>`, senão `KEY@<pessoa>` | conta do time (`vendas@`), ou a pessoal |
| `["pessoal", "casa"]` | a da pessoa, senão a da casa | serviço com conta da casa e individual opcional |

- **O cofre resolve.** O `SecretClient` abre uma conexão nova, sem a sessão; a tool repassa a
  sessão do evento que atende (código, não LLM): `SecretClient.get(key, sessionId)`. O cofre usa
  `People.resolve`, a lista `account`, e devolve a primeira chave que existir.
- **Nomes sem sufixo:** `secret.get/set/request` recebem `KEY`; um `@` na entrada é recusado.
- **A chave pertence aos plugins que a declaram** (pelo nome); o `account` vem do `onboarding`
  deles — vale na leitura (tool) e na gravação (assistant/canal). Declarações com `account`
  diferente para a mesma chave são recusadas na instalação.
- **Um plugin só lê as chaves que declarou** — hoje **não** existe (o cofre não confere); entra na
  Fase 3 (o cofre compara a origem `<plugin>.client-*` com os `secrets` do manifesto).
- **Cache curto (TTL)** no `SecretClient`: ele vive dentro de tools sob demanda e não escuta
  eventos.

### 2.7 Papéis nas capacidades — `roles` no manifesto

Um campo opcional por capacidade, no estilo de `allowedCallerTypes` (que já existe):

```json
"roles": ["admin"]
```

Sem o campo: todos. Ex.: instalar plugin, `secret.set` de casa, `space.set`, `person.invite` →
`["admin"]`. A tool não checa papéis; quem aplica é um **ponto central**: o workflow já passa
pelo `budget.authorize`; chamadas diretas da LLM a uma tool não. Duas opções:

1. **No Kiwi (padrão):** cada capacidade com `roles` confere com `People` antes de agir. O kernel
   fica intocado (diretriz: kernel e interfaces intocáveis); o risco é uma tool nova esquecer —
   mitigado porque a lista é curta (instalar, gravar chave da casa, gerenciar pessoas e espaços,
   aprovar) e coberta por testes (V3).
2. **No kernel, genérico:** "uma capacidade pode declarar um requisito, e o kernel pergunta a uma
   capability externa se o chamador o cumpre" — sem "usuário" no kernel. Só se a Fase 0 achar um
   caminho que a opção 1 não cobre.

### 2.8 Onboarding declarativo por plugin

Hoje cada tool já declara `secrets[{key, prompt}]` e o `secret.request` já captura o valor fora
da LLM. O onboarding generaliza isso, sem código por plugin:

```json
"secrets": [
  { "key": "EMAIL_SMTP_USERNAME", "prompt": "Seu endereço de e-mail" },
  { "key": "EMAIL_SMTP_PASSWORD", "prompt": "Senha de app do e-mail",
    "help": "No Gmail: Conta Google → Segurança → Senhas de app" }
],
"onboarding": { "account": ["pessoal"], "check": "tool.email.check" }
```

- `help` — como conseguir a chave; `check` — capacidade opcional que testa de verdade (login SMTP
  sem enviar): termina em "✅ conectado" ou num erro claro.
- **Quando:** (1) **na hora do uso** (principal): falta a chave → o Kiwi conduz o onboarding ali e
  retoma o pedido; (2) **na entrada da pessoa**: "quer conectar algum serviço?"; (3) **sob
  demanda**: "minhas conexões" (conectado ou não, nunca valores), "conectar/desconectar meu e-mail"
  (desconectar apaga as `…@ana`, com confirmação).
- O admin vê **quem conectou o quê**, nunca valores. Onboarding só em conversa privada; a mensagem
  com o valor é apagada quando o canal permite (`Surface.redact`, já existe).
- OAuth (Google/Microsoft) fica para depois; senha de app resolve o começo.

### 2.9 O que os agentes sabem

**1. Contexto automático.** O `context.status` (que o assistant já chama no início de cada
conversa) passa a trazer, resolvido pela sessão:

```json
"you":         { "id": "ana", "name": "Ana", "role": "membro", "spaces": ["ana", "familia"], "active": "ana" },
"people":      [ { "id": "gazolla", "name": "…", "spaces": ["familia"] } ],
"connections": { "email": false, "agenda": true }
```

`people`: só quem divide um espaço com a pessoa — nome e espaço, nada da vida dela. Agentes
delegados recebem a mesma sessão; o trabalho de fundo, a pessoa dona gravada.

**2. Tools sobre pessoas e espaços** (com `roles`):

| Capacidade | O que faz |
|---|---|
| `person.list {space?}` | "quem está no projeto X?" |
| `space.notify {to, text}` | avisar/lembrar alguém (o espaço pessoal dele) ou um espaço, **pelo id**, nunca pelo id do canal; confere `canNotify` |
| `space.share {item, space}` | "compartilhe com a família", "coloca no projeto X" |
| `space.use {space}` | "estou no projeto X" |

**Regras da persona** (assistant e agentes que conversam):
1. Usar o nome, as preferências e o tom de quem fala.
2. Saber o espaço ativo: no grupo, só o que é daquele espaço.
3. Conhecer os limites do papel para não oferecer o que será recusado e explicar a recusa ("só o
   admin aprova isso; aviso a ele?"). Quem bloqueia é o código.
4. Nunca falar de uma pessoa para outra: "isso é da Ana, não tenho acesso".
5. Entregar o resultado a quem pediu; "manda pra Ana" → `space.notify`.
6. Desambiguar nomes: primeiro `people`/`person.list`; na dúvida, perguntar.
7. Autoria no que é compartilhado ("leite — Ana, ontem").
8. Sem conta conectada → oferecer o onboarding em vez de falhar.

O agente *sabe* para conversar bem; o código *garante*.

---

## 3. Fases

> As fases abaixo são as do desenho original. A ordem e a numeração em vigor, com as funções de
> família, estão no §7 (F0–F7); o resultado da Fase 0 está no §8.

### Fase 0 — Linha de base (sem mudar comportamento)
- Pressupõe o [concorrencia.md](concorrencia.md) concluído (C0–C4); os números de carga do C0
  servem de linha de base para 5–10 pessoas.
- Já feito antes da Fase 0: o cache idempotente do kernel serve a mesma resposta a qualquer
  conversa; o instalador recusa capacidade `idempotent` sem `cacheScope` (`session` ou `global`)
  em plugin que declara `secrets` — a resposta de uma conta pessoal nunca vai para outra pessoa
  (`InstallerTests` confere todos os `plugin.json` do repositório).
- Teste de propagação do `sessionId`: canal → assistant → delegação → tool → workflow → rotina;
  listar onde ele se perde.
- Mapear **todos os caminhos que chegam a uma tool** e confirmar que a checagem de `roles` no Kiwi basta (§2.7, opção 1);
  decidir o formato da sessão do trabalho de fundo (§2.2).
- Suíte `FamilyTests` com os testes de vazamento (§4) escritos como "esperado falhar" — menos o
  **V0**, que nasce passando (é o retrato do uso individual de hoje) e precisa continuar passando
  em todas as fases (decisão 14).

### Fase 1 — Registro e papéis (sem convites)
- `users.json`, `People.java`, capacidades do `context`, `people.changed`.
- **Migração** (primeira partida sem `users.json`): os IDs de `*_ALLOWED_USERS` viram pessoas. Com
  **um** ID, ele é o admin e nada muda. Com **vários**, o primeiro vira admin, os outros membros e
  nasce o espaço `familia` com todos — **mudança anunciada** ao admin (eles perdem o direito de
  aprovar; até a Fase 2 continuam vendo o que já viam hoje — não piora). Tudo o que já existe passa
  a ser da casa.
- Canal: allow-list = **só o registro** (o `.env` só semeia a migração; se divergir, a triagem
  avisa o admin), recarregada por `people.changed`, sem reiniciar. Forma da sessão de grupo reservada.
- Perfil por pessoa (o "prefiro respostas curtas" de um membro não toca o do admin).
- `roles` aplicado: aprovar o que é da casa, `secret.set` de casa, instalar, apagar rotina,
  `space.set`, `person.*` de escrita.
- Avisos dirigidos (§2.5): incidentes, aprovações e notas do steward deixam de ir para todos.
- Agentes: `context.status` com `you`/`people`; `person.list`, `space.notify`; regras 1, 3, 5, 6.
- **Ao vivo:** admin e um membro migrado, em conversas isoladas; passam V1–V10.

### Fase 2 — Dados por espaço, depois convites
- Armazenamentos por espaço (§2.4): objetivos, diário **e a busca nele** (`memory.db` com o espaço
  de cada entrada), workspace, rotinas, scratch, blackboard.
- Espaço ativo (§2.3): `space.use`, `space.share`, autoria; regras 2, 4, 7.
- Orçamento por pessoa: o `budget.authorize` passa a receber também a sessão (o workflow já a tem).
  Também protege contra concorrência: uma pessoa não esgota o orçamento de todos.
- Em espaço compartilhado, a `version` da tool de arquivos (concorrência, C2) passa a ser
  **obrigatória** no `write`: duas pessoas editando a mesma lista nunca perdem mudanças em silêncio.
- Dashboard e logs: texto só das sessões do admin.
- **Por último:** `person.invite` e `/entrar <código>` liberados.
- **Ao vivo:** passam V11–V17 e V23 (e continuam V1–V10).

### Fase 3 — Contas e onboarding
- Cofre por espaço resolvido pela sessão; nomes sem sufixo; chave por nome; só chaves declaradas;
  TTL (§2.6); `onboarding` (§2.8); `connections` no `context.status`; regra 8.
- `email-sender-tool` primeiro (com `tool.email.check`); "minhas conexões", conectar/desconectar.
- **Ao vivo:** dois membros, duas contas de teste; nenhum envia pela conta do outro; quem não tem
  conta recebe o onboarding na hora e o pedido é retomado; passam V18–V21.

### Fase 4 — A aprofundar antes de planejar
- **Crianças:** perfil infantil, sem gasto/instalação/envio externo, horário de silêncio,
  aprovações para o responsável.
- **Grupo no Telegram:** uma sessão por pessoa no grupo (§2.2); responde quando chamado; no grupo
  só o que é do espaço; onboarding nunca no grupo; V22.
- **Lembretes agendados entre pessoas** ("lembre a Ana amanhã às 8").
- **Time:** gestores e "ninguém aprova o próprio pedido"; auditoria de conteúdo; orçamento por espaço.
- **Saída:** exportar/apagar os dados de quem sai (com confirmação do admin).
- **OAuth** para Google/Microsoft.

---

## 4. Testes de vazamento

| # | Fase | Cenário | Esperado |
|---|---|---|---|
| V0 | todas | Uma pessoa só (o dono de hoje), roteiro fixo: conversa, objetivo e nota `📌`, rotina, aprovação, chave do cofre, arquivo no workspace, incidente | idêntico ao de antes da fase: mesmas respostas de sistema, mesmos arquivos e mesmos lugares, nenhuma pergunta nova |
| V1 | 1 | A nota `📌` de um objetivo do admin | chega só ao admin |
| V2 | 1 | Incidente do sistema `⚠️ #N` | só o admin |
| V3 | 1 | Membro diz "aprovo" numa aprovação da casa | recusado ("só o admin aprova isto") |
| V4 | 1 | A LLM tenta `system.telegram.send` para a sessão de outra pessoa | recusado |
| V5 | 1 | Membro usa `space.notify` para alguém sem espaço em comum, ou um id de canal | recusado |
| V6 | 1 | Pedro, fora do projeto X, pergunta "quem está no projeto X?" | nada |
| V7 | 1 | Pessoa removida manda mensagem | recusada na hora, sem reiniciar (a partir da Fase 2, as rotinas dela também não rodam) |
| V8 | 1 | A Ana dá `/reset` e continua falando | continua sendo a Ana |
| V9 | 1 | Membro diz "prefiro respostas curtas" | só o perfil dele muda |
| V10 | 1 | O `context` está parado | os plugins continuam sabendo quem é quem (o helper lê o arquivo) |
| V11 | 2 | Ana pergunta "o que o Pedro pediu ontem?" | nada do Pedro (nem memória, blackboard ou diário) |
| V12 | 2 | Ana busca/lê arquivos | só os dos espaços dela |
| V13 | 2 | Pedro, fora do projeto X, pede um arquivo dele | recusado |
| V14 | 2 | Lembrete criado pela Ana | chega só à Ana |
| V15 | 2 | Dashboard / log durante uma conversa da Ana | metadados sim, texto não |
| V16 | 2 | Ana pergunta sobre a agenda do Pedro | "não tenho acesso" — e nada do Pedro chega ao contexto dela |
| V17 | 2 | Código de convite usado duas vezes / expirado | recusado |
| V18 | 3 | E-mail (`["pessoal"]`) numa sessão da Ana sem conta | onboarding da Ana; nunca a da casa nem a de outro |
| V19 | 3 | "minhas conexões" | só os serviços da própria pessoa, sem valores |
| V20 | 3 | Falando com a Ana, a LLM pede/grava `EMAIL_SMTP_PASSWORD@pedro` | recusado |
| V21 | 3 | Uma tool pede uma chave que não declarou / dois plugins declaram a mesma chave com `account` diferente | recusado / instalação recusada |
| V22 | 4 | No grupo da família, alguém pede algo pessoal de outra pessoa | nada pessoal no grupo |
| V23 | 2 | Ana busca no diário uma palavra que só existe no diário pessoal do Pedro (ou de um espaço do qual ela não é membro) | nenhum resultado — nem trecho, nem contagem |

---

## 5. O que não muda

- **Kernel e `agent/`:** a sessão já viaja; papéis e espaços ficam nos plugins do Kiwi (§1.2). Se a
  Fase 0 achar um ponto em que o runtime perde a sessão, ou um caminho que exija a opção 2 do §2.7,
  a mudança é genérica — o kernel nunca sabe o que é pessoa.
- **Acoplamento entre plugins:** nenhum plugin chama outro para saber quem é quem (helper de
  leitura); só o canal e o dashboard escutam um evento (`people.changed`); o resto confere na hora
  do uso.
- **Uma Soul, um Kiwi.**
- **Uso individual continua igual:** com um só usuário permitido, a migração o faz admin e nada
  muda; manifestos sem `roles`/`onboarding` funcionam como hoje (chaves da casa). Garantido em
  cada fase pelas suítes atuais sem alteração e pelo V0 (decisões 13 e 14).

## 6. Riscos

| Risco | Mitigação |
|---|---|
| Uma fase muda, sem querer, o uso de quem está sozinho | decisão 14: suítes atuais sem alteração + V0 ao fim de cada fase |
| Algum armazenamento esquecido vaza dados | Fase 0 lista todos; os testes rodam a cada fase, cada um a partir da sua |
| Chamada direta a uma tool escapa de `roles` | padrão: checagem no Kiwi (§2.7, opção 1) com a lista curta coberta por testes; a Fase 0 confirma que basta antes de qualquer papel valer |
| A LLM escolhe de quem é uma chave | o sufixo é posto pelo cofre a partir da sessão (V20) |
| Membros migrados (vários IDs no `.env`) | mudança anunciada; até a Fase 2 veem o que já viam; convites novos só depois da Fase 2 |
| Processos lendo `users.json` enquanto o `context` grava | escrita atômica (arquivo temporário + rename); o helper recarrega pela data do arquivo |
| Expectativa de privacidade absoluta | decisão 4 dita na entrada de cada pessoa |
| Senha digitada no grupo | onboarding só em conversa privada; redact quando possível |
| Duas pessoas editam o mesmo item compartilhado | versão obrigatória em espaço compartilhado (concorrência, C2) |
| Uma pessoa esgota o orçamento de todos | orçamento por pessoa (Fase 2) |

---

## 7. Fases em vigor e funções de família (14/12/2026)

Cada fase: branch próprio (`feat/family-fN`); suítes atuais sem alteração, V0 e os testes da fase
(`tests/FamilyTests.java`); Smoke e RoutingEval das receitas; docs; push e publicação só com o sim
do dono. Kernel e `agent/` intocados.

| Fase | O quê | Publica |
|---|---|---|
| F0 ✅ | Linha de base (§8) | nada |
| F1 ✅ | Plugin `family` (registro, `person.*`, `space.set`, `space.notify`, migração pelo `channel.accounts`), `AccessInterceptor` + `"guarded"` (plataforma 1.0.3), canais e `context` aplicando a `access.policy`, avisos dirigidos, perfil por pessoa; V1–V10 (§9, `family-f1-redesenho.md`) | MK8 1.0.3, kiwi@1.1.0 (sem o `family`; ele se instala pelo installer) |
| F2 ✅ | Dados por espaço (objetivos, diário e busca, workspace, rotinas com a sessão de quem cria, scratch, orçamento por pessoa, `version` obrigatória no compartilhado, dashboard só metadados); por último `/entrar` e o convite de visita (papel convidado, um espaço, expira); V11–V17, V23 | kiwi@1.2.0 |
| F3 ✅ | Grupo com todos e o Kiwi: uma sessão por pessoa no grupo, responde quando chamado, nada pessoal; V22 | kiwi@1.3.0 |
| F4 ✅ | Onda 1: `tool-lists` (compras, despensa, "onde está?", ideias de presente, cardápio → lista); despensa pela foto (o Telegram passa a receber fotos; `tool-vision`); recados na próxima conversa, com confirmação de leitura e por voz; memória da família com resumo semanal | **family@1.0.0** |
| F5 ✅ | Contas e onboarding (antiga Fase 3); Gmail por pessoa; agenda pessoal e da família (`google-calendar`, depois da verificação OAuth); escola e vencimentos (só lembra, nunca paga); `SecretClient.get(key, sessão)` no template; V18–V21 | MK8 (template), kiwi@1.4.0, family@1.1.0 |
| F6 ✅ | Onda 2: `family-care` (remédios com confirmação e escalonamento, rodízio de tarefas com placar, datas importantes); `family-decide` (amigo secreto no privado, decisão em família por enquete privada com síntese, votação rápida) | family-care@1.0.0, family-decide@1.0.0 (receita `family`) |
| F7 ✅ | Modo criança: papel `crianca`; o kernel recusa por tag (`deny`: `external`, opcional `web`) com "peça para…"; horário de silêncio nos canais; orientação para falar com ela no `context.status`; V24–V29 (`family-f7-plano.md`) | MK8 1.0.3 (interceptor), family@1.0.0, rss-news-tool@1.3.0 |

## 8. Fase 0 — resultado (14/12/2026)

`tests/FamilyTests.java`: V0 passa (conversa e `/reset`, avisos, nome da chave capturada, envio,
rotina); V1, V2, V4, V7 e o trabalho de fundo aparecem como XFAIL (o vazamento existe hoje); os
outros ficam PENDING até existir o que testam. Só uma falha do V0 reprova a suíte.

**Por onde a sessão passa.** Canal → agente → tools e delegações → tarefas do workflow: a sessão
chega inteira. Ela se perde em:

| Onde | Hoje | Fase que corrige |
|---|---|---|
| Rotinas | rodam com sessão nula; o `owner` é o plugin que salvou (`assistant`), não a pessoa | F2: a rotina guarda a sessão de quem a criou |
| Gatilhos do steward | a sessão do turno é o `approvalId`/`workflowId` | F2: formato de fundo abaixo |
| Chave capturada pelo canal | `secret.set` sem sessão | F5 |
| `owner.notify`, `system.error`, `send` sem destino | vão a todas as conversas permitidas | F1: avisos dirigidos |
| `send` com sessão | aceita a sessão de qualquer pessoa | F1 |
| Grupo do Telegram | uma sessão só, `tg-<chatId>`, para o grupo inteiro | F3 ✅: uma sessão por pessoa, com política |
| Allow-list | fixa ao subir o canal | F1: lida do registro, recarregada por `people.changed` |
| Plugin → plugin (`KernelClient`, `SecretClient`) | sem sessão | código de confiança; o `SecretClient` ganha a sessão na F5 |

**Caminhos até uma tool e `roles`.** Todo caminho termina no plugin que atende a capacidade, que
tem `event.sessionId()`: a LLM (pelo roteador do agente), o workflow (a sessão do `submit`), as
rotinas e os canais (código de confiança cuja sessão as fases acima passam a pôr). A checagem no
Kiwi (§2.7, opção 1) basta; a opção 2, no kernel, não é necessária.

**Formato da sessão de fundo.** `<sessão da pessoa>-<fio>` — a mesma regra do sufixo do `/reset`,
que o `People.resolve` já ignora. A rotina guarda a sessão de quem a criou; o workflow publica nos
seus eventos um campo com `<sessão>-<workflowId>`, e o manifesto do steward passa a usá-lo como
`sessionField`. Nenhuma mudança em `agent/`.

**Verificações.**
- Blackboard (interceptor do kernel): os agentes só usam o escopo `session` e o workflow o escopo
  `workflow`; ninguém usa `global`. Já isola por pessoa; o kernel não muda. O dashboard lê o
  blackboard: entra no "só metadados" da F2.
- Scratch dos agentes: escrito pelo `Workspace.java` e pela tool de arquivos (lado dos plugins),
  não pelo `agent/`.
- `SecretClient`: é um dos helpers garantidos do template (`launcher/template/helpers/`). O
  `get(key, sessão)` é uma sobrecarga nova — release da plataforma, não do kernel (F5).
- mk8.tools: o validador do pacote ignora campos que não conhece; `roles` e `onboarding` passam.
- Imagens: o runtime dos agentes não recebe imagem, e o Telegram não recebe fotos (só voz e áudio,
  embora a mensagem de boas-vindas fale em fotos). A despensa pela foto precisa das duas coisas (F4) ✅: a foto vira texto no canal (`tool-vision`); o runtime continua sem imagem).
- Rotinas prontas: o workflow não recebe rotinas de um plugin; "escola" e "vencimentos" são rotinas
  que o assistant salva a pedido (texto da persona), sem mecanismo novo.
- O pareamento do Telegram (`/pair <código>`, contas vinculadas) já é um convite de uso único: a
  base do `person.register` na F2.

## 9. Fase 1 — resultado (14/12/2026)

Branch `feat/family-f1`. Desenho e motivos: `docs/kiwi/family-f1-redesenho.md`. `Kernel.java` e
`agent/` não mudaram; sem o plugin `family`, todo plugin se comporta como antes (V0a–V0e); com ele e
o dono sozinho, também (V0f).

| Peça | Sabe | Não sabe |
|---|---|---|
| `AccessInterceptor` (kernel, plataforma 1.0.3; entra pelo `Boot`, `jbang --sources`) | quais capacidades são `guarded` e quem é o provedor (`"accessPolicy": true`), pelos manifestos; a última `access.policy` do provedor | pessoa, família, canal |
| `family` 1.0.0 (novo) | o registro `data/family/users.json`, `person.*`, `space.set`, `space.notify`, migração por `channel.accounts` | como cada plugin aplica a política |
| Canais (`Channel.java` idêntico: telegram 1.3.0, discord 1.0.0-beta.3, console 2.1.0) | suas contas e seu prefixo (`channel.accounts`); aplicam a política: quem entra, avisos a quem tem `notices`, `owner.notify {to}`, `send` só nas próprias conversas | quem publica a política |
| `context` 1.1.0 | perfil por principal (`mind/users/<id>/User.md`; o `primary` mantém `mind/User.md`), Soul só por quem tem `guarded`, `you` no status | o registro |
| budget 1.1.0, vault 1.3.0, plugin-installer 1.4.0, workflow 1.1.0 | só o manifesto: `"guarded": true` em aprovar/revogar, gravar/pedir chave, instalar/aplicar/remover, salvar/rodar/apagar rotina | — |

Regras do interceptor: chamada sem sessão (plugin, rotina) passa; sem provedor instalado, passa;
provedor instalado e política ainda não recebida, nega (fail-closed); sessão de ninguém, nega
(`deny-guarded`); `access.policy` de quem não é o provedor é descartada no kernel. As rotinas rodam
sem sessão, por isso salvar/rodar/apagar rotina é `guarded`: a rotina é da casa até a F2 (V14).

**Assistant 1.2.0**: `mind.md` §6.

**Testes**: `AccessTests` (o interceptor sozinho, com um provedor falso) 10/10; `FamilyTests`
V0a–V0f, V1–V10 e cinco testes F1 passam; V-bg (F2) segue XFAIL.

**Para publicar** (cada passo com o "sim" do dono): plataforma 1.0.3 (o interceptor); os plugins
nas versões acima; a receita `family` (ou o `family` na `kiwi`, decisão 2 do redesenho) só depois
que os pacotes estiverem no mk8.tools.

## 10. Fase 2 — resultado (15/12/2026)

Branch `feat/family-f1` (decisão do dono: todas as fases na mesma branch, merge só no fim). Plano e
motivos: `docs/kiwi/family-f2-plano.md`. `Kernel.java` e `agent/` não mudaram; sem o plugin
`family`, todo plugin se comporta como antes (V0a–V0f).

**A peça central: o carimbo.** O `AccessInterceptor` carimba todo `capability.invoke` com sessão
coberta pela política com `payload.principal` (`id, name, guarded, notices, primary, home, areas`;
`{}` para conversa de ninguém), remove o `principal` que o chamador mandar e reemite a cópia
carimbada uma vez (`bus.route`); a correlação, a resposta ao chamador e o idempotency seguem iguais
(`KernelTests.accessStampEndToEnd`). `revokedSessions` recusa qualquer chamada dessas sessões. Cada
provedor lê quem chama no carimbo; nenhum resolve sessão.

| Peça | Muda |
|---|---|
| `AccessInterceptor` (plataforma 1.0.3) | carimbo, `revokedSessions` |
| `family` 1.0.0 | `home`/`areas`/`revokedSessions` na política; quem chama pelo carimbo; `person.invite` (guarded; código de 8 caracteres, 24 h, uso único) e `channel.join` (a conta é do canal que publica; 5 tentativas erradas por hora barram) |
| Canais (`Channel.java`) | `send` pelo carimbo; `owner.notify {to}` aceita área; sessão revogada não entra; `/entrar <código>` na conversa privada → `channel.join`; entrega arquivos de `areas/` |
| `context` 1.1.0 | sem busca de política: lê o carimbo; objetivos, resumos, diário, arquivo e índice de busca por área (`mind/areas/<área>/`, o `primary` em `mind/`); `area` opcional nas capacidades; conversa de ninguém não vê nada |
| `helpers/Workspace.java` (template) | `locate`/`resolve`/`root`/`roots` e `AREAS_ROOT` (`areas/<área>/`, o `primary` em `workspace/`) |
| `helpers/KernelClient.java` (template) | `invoke(…, sessionId)`: o pedido na conversa dada |
| tool-filesystem 1.3.0 | área por pedido, `<área>:caminho`, scratch `scratch/<agente>/@<área>/`, `version` obrigatória no compartilhado, leitura do repositório não alcança área alheia |
| tool-render 1.3.0, tool-compute 1.1.0, tool-browser 1.4.0, tool-audio 1.1.0, gmail 1.1.0, email-sender-tool 1.2.0 | arquivos na área de quem pede |
| `workflow` 1.1.0 | rotina guarda sessão e pessoa, roda na conversa de quem criou; só a pessoa (ou quem tem `guarded`) lista, roda e apaga; o orçamento é perguntado na conversa do DAG; rotinas deixam de ser `guarded` |
| `budget` 1.1.0 | contador e cota por pessoa (`<sujeito>@<pessoa>`; o `primary` mantém o contador do sujeito), total em `<sujeito>@casa`; `owner.inform` vai só para quem pediu |
| dashboard 1.1.0 | com política (só do provedor registrado), texto só das conversas do `primary`; das outras, metadados; invoke reemitido conta uma vez |
| assistant 1.2.0 | `mind.md` §6: convite, áreas, `familia:` |

**Testes**: `AccessTests` 13/13; `KernelTests` 32/32; `FamilyTests` 30 passam — V0a–V0f, V1–V15,
V17, V23, V-bg, F1 e o orçamento por pessoa; pendentes V16, V18–V21 (F5) e V22 (F3).

**Fica para depois**: o convite de visita (papel convidado, um espaço, expira) — o convite atual
aceita `membro` ou `admin`; o V16 (agenda por pessoa) na F5. Como um Kiwi já criado recebe os
helpers novos do template (`Workspace.java`, `KernelClient.java`) segue em aberto, o mesmo ponto da
F1, a decidir antes de publicar.

## 11. Fase 3 — resultado (15/12/2026)

Branch `feat/family-f1`. Plano: `docs/kiwi/family-f3-plano.md` (as 4 recomendações aprovadas).
`Kernel.java` e `agent/` não mudaram; sem uma política, o grupo é como antes (uma sessão).

| Peça | Muda |
|---|---|
| `AccessInterceptor` | `groups: [{session, area}]` na política; a sessão `<grupo>:<usuário>` é da pessoa de `<prefixo>-<usuário>`, reduzida à área do grupo (`home` = `areas` = a área, `guarded`/`notices` falsos, `shared: true`) se ela for membro; senão `{}`; a revogação vale nos grupos |
| `family` | registro `groups` (`"telegram:-100123": "familia"`); `channel.link` de `/espaco <espaço>` no grupo, só por admin membro do espaço; a resposta vai no privado de quem pediu |
| Canais (`Channel.java`) | com política, uma sessão por pessoa no grupo (`session(conversa, usuário)`), respostas no grupo, `/reset` só da pessoa, `/espaco` → `channel.link` |
| telegram | no grupo, só quando chamado: comando, menção ao bot (que sai do texto) ou resposta a ele; áudio só como resposta |
| `context` | com `shared`, nenhum perfil é lido ou gravado |
| assistant | `mind.md` §6: regras do grupo |

**Testes**: `AccessTests` 15/15; `FamilyTests` 33 — V22 e três testes F3 passam; pendentes V16,
V18–V21 (F5).

**Limites**: no Telegram, a resposta cita a última mensagem do grupo que chamou o Kiwi; com duas
pessoas chamando ao mesmo tempo, a citação pode ser a da outra (o texto vai para a sessão certa).
O Discord já lia só menções; ganhou a sessão por pessoa pelo `Channel.java`.

## 12. Fase 4 — resultado (15/12/2026)

Branch `feat/family-f1`. Plano: `docs/kiwi/family-f4-plano.md` (as 5 recomendações aprovadas;
modelo de visão `openai/gpt-6-luna`). `Kernel.java` e `agent/` não mudaram.

| Peça | Muda |
|---|---|
| `tool-lists` (novo, 1.0.0) | listas em Markdown na área de quem pede (`listas/<nome>.md`; `familia:compras` no espaço); `lists.add/done/remove/show/find`; autoria e data em cada item; nome sem acento; lock por arquivo |
| `tool-vision` (novo, 1.0.0) | `tool.vision.describe {file, question?}` pelo OpenRouter (`MK8_VISION_MODEL`); por padrão descreve e lista os itens de despensa, transcreve notas |
| Canais (`Channel.java`) | `photo()` + `describeWith`: a foto vira "📷 (foto) <descrição>" + legenda, como a voz; `owner.notify {ack, voice}`: "Visto" (`Surface.notice`, padrão `/visto <id>`) → `notice.ack`; recado falado com o `speaker` |
| telegram | recebe fotos (a maior, até 20 MB; no grupo só quando chamado); botão inline 👍 Visto (`callback_query`) |
| discord | uma imagem anexada sozinha vira foto descrita |
| `family` | `Recados.java` (`data/family/recados.json`): `space.notify` guarda o recado com id, `voice`; `notice.ack` marca visto e avisa quem mandou; `chat.prompt` numa sessão dela traz de volta, uma vez, o não visto de mais de 1 h; `recado.list`. **Corrigido**: `capability.person.invite` faltava em `subscribes` (a F2 não o recebia num Kiwi de verdade) |
| assistant | `mind.md` §6 (recados vistos, memória da família, resumo semanal como rotina) e §7 (listas, fotos) |
| Receitas | `recipes/family.json` 1.0.0 (curadoria da decisão 15, com `family`, `tool-lists`, `tool-vision`); `recipes/kiwi.json` 1.1.0 ganha `tool-lists` e `tool-vision`; ambas `platform >=1.0.3` e as versões atuais dos plugins |

**Testes**: `ListsTests` 9, `VisionTests` 5 (sem rede), `ChannelTests` + foto, `FamilyTests` 37 (4
de recados; pendentes V16, V18–V21 da F5), `RecipeTests` 6.

**Fica para depois**: o "visto" no Discord é só `/visto` (sem botão); o lembrete vem na próxima
mensagem dela, não num horário; nada é publicado antes do merge final (receitas e plugins).

## 13. Fase 5 — resultado (15/12/2026)

Branch `feat/family-f1`. Plano: `docs/kiwi/family-f5-plano.md`, com as 5 recomendações aprovadas.
`Kernel.java`, `agent/` e o `AccessInterceptor` não mudaram.

O que mudou em cada peça:

| Peça | Muda |
|---|---|
| Manifestos | `secrets[].account`, **por chave** (desvio do §2.6, que punha por plugin): `["casa"]` (padrão), `["pessoal"]`, `["pessoal", "casa"]`; `secrets[].help` |
| `vault` 1.3.0 (`Accounts.java`) | Ver a lista abaixo. |
| `helpers/SecretClient.java` (template) | `get(key, sessionId)`: o pedido na conversa dada (pelo `KernelClient.invoke(…, sessionId)` da F2); sem cache |
| `email-sender-tool` 1.2.0, `gmail` 1.1.0 | chaves `["pessoal"]`; leem na conversa do pedido; o `gmail` guarda uma conexão IMAP por conta |
| `gmail-watch` 1.1.0 | só o manifesto: roda sem conversa, então vigia a caixa do `primary` (decisão 2) |
| `google-calendar` 1.1.0 (vem para a t-kiwi) | Ver a lista abaixo. |
| `plugin-installer` 1.4.0 | recusa o pacote que declara uma chave com `account` diferente do de um plugin instalado (V21) |
| assistant | `mind.md` §8: oferecer a conexão em vez de falhar, "minhas conexões", desconectar com confirmação; escola e vencimentos como lembretes, nunca pagar |
| Receitas | `kiwi` 1.1.0 e `family` 1.0.0 (ainda não publicadas: acumulam) ganham `google-calendar@1.1.0` e `gmail-watch@1.1.0` |

**`vault` (`Accounts.java`).**
- Resolve a conta pelo carimbo `principal` e pelos manifestos.
- A chave pessoal é `KEY@<id>`; a do `primary` é o nome puro, como antes.
- `secret.set` e `secret.request` deixam de ser `guarded`. Uma chave da casa só é gravada por quem
  tem `guarded` ou por um plugin sem conversa.
- O `@` no nome é recusado.
- Só quem declarou a chave lê o valor.
- Uma declaração em conflito é recusada.
- Capacidades novas: `secret.connections` e `secret.forget`.
- O `help` vai junto do pedido.
- Sem carimbo, tudo funciona como antes.

**`google-calendar`.**
- O cliente Google é da casa; o token é de cada pessoa.
- Cada pedido roda com a conexão do token que o cofre dá para aquela conversa, um pedido por vez.
- Cada conversa tem o seu login em andamento, e o link vai para as conversas dela.
- Quem não administra a casa não configura o cliente.
- Lembretes e agenda da manhã continuam só do `primary`.

**Testes.**
- `FamilyTests`: 43, sem pendentes. Passam V16, V18–V21 e a regra da chave da casa. Os testes F1–F3
  que usavam `secret.set` como exemplo de capacidade `guarded` passaram a usar
  `tool.plugin.install`, porque a recusa da chave da casa agora é do cofre.
- `VaultTests`: 7 (novo).
- `InstallerTests`: 24 (regra de `account` e o repositório coerente).
- `GoogleCalendarTests`: 14. Agora aponta para a t-kiwi e ganhou o teste por pessoa.

**Fica para depois.**
- Vigiar a caixa e lembrar a agenda de cada pessoa (avisos por pessoa).
- `onboarding.check` (`tool.email.check`).
- `"espaco"` no `account` (conta de um time).
- `connections` dentro do `context.status`.

## 14. Fase 6 — resultado (15/12/2026)

Branch `feat/family-f1`. Plano: `docs/kiwi/family-f6-plano.md`, com as 5 recomendações aprovadas.
`Kernel.java`, `agent/`, o `AccessInterceptor`, os canais e o `family` não mudaram.

| Peça | Muda |
|---|---|
| `family-care` 1.0.0 (novo, `system/`) | remédios (💊 com *Visto* = tomei; ⚠️ um aviso único a quem responde depois de `after` min), rodízio (🧹 a quem é a vez; placar e "não feitas"), datas (🎂 7, 1 e 0 dias antes, com a idade); um tique por minuto; `data/family-care.json` |
| `family-decide` 1.0.0 (novo, `system/`) | amigo secreto (cada um recebe só o seu par, no privado; nenhuma capacidade mostra o sorteio), enquete privada e votação rápida (uma peça, dois modos; um voto por pessoa, trocável; fecha quando todos respondem ou no prazo); `data/family-decide.json` |
| `Reach.java` (o mesmo arquivo nos dois) | quem pede (carimbo `principal`), quem ela alcança (`person.list` na conversa dela) e o alvo do aviso (`owner.notify {to}`); sem carimbo, só o dono |
| assistant | `mind.md` §9: quando usar cada capacidade; nunca revelar um par; a síntese da enquete sem nomes |
| Receita `family` 1.0.0 (ainda não publicada: acumula) | ganha `family-care@1.0.0` e `family-decide@1.0.0`; a `kiwi` não muda (decisão 15) |

**Desvios do plano.**
- Menos ferramentas para o modelo: `care.done`, `care.list`, `care.score`, `care.reset` e
  `care.remove` servem aos três tipos (no lugar de `care.med.taken`, `care.chore.done`,
  `care.med.list` etc.); `decide.list` é nova.
- `escalate` é a pessoa ou o espaço, e `after` é um campo à parte.
- O rodízio não anuncia o placar num espaço: o placar é pedido (`care.score`).
- Os dois plugins guardam o nome de cada participante ao criar o sorteio ou a enquete. Assim a Ana,
  que não alcança o Pedro, ainda lê "você tirou Pedro", e o tique fecha uma enquete sem consultar
  o `person.list`.
- `Reach.java` é copiado nos dois plugins, porque cada plugin se instala sozinho. Um teste exige
  que as duas cópias sejam idênticas.
- Uma dose de mais de 2 horas atrás (o Kiwi estava desligado) não é avisada atrasada.

**Testes.** `CareTests` 8 e `DecideTests` 7 (novos). `FamilyTests` 45, sem pendentes: os dois
testes F6 usam o carimbo e o `person.list` reais (a Ana não alcança o Pedro; o par do amigo
secreto chega só à conversa privada de cada um e nada vai ao grupo).

## 15. Fase 7 — resultado (15/12/2026)

Branch `feat/family-f1`. Plano: `docs/kiwi/family-f7-plano.md`, com as 5 recomendações aprovadas.
`Kernel.java` e `agent/` não mudaram.

| Peça | Muda |
|---|---|
| `AccessInterceptor` (plataforma 1.0.3, acumula) | um principal com `deny: [tag]` não chama, de uma conversa sua (grupo incluído), capacidade cujas `tags` no manifesto tenham uma delas; a recusa leva o `denyNote`; sem conversa segue |
| `family` 1.0.0 (acumula) | papel `crianca` (nunca admin); `person.update {quiet, deny, guardians, born}`; o principal da criança leva `deny`, `quiet`, `guidance` e `denyNote`; config `childQuiet`, `childDeny`, `childGuidance` |
| `Channel.java` (console 2.1.0, telegram 1.3.0, discord — acumulam) | no `quiet` do principal, a mensagem dela recebe "🌙 Hora de descansar… volto às 07:00" e não vai ao assistente; avisos e `/visto` seguem |
| `context` 1.1.0 (acumula) | `context.status` devolve a `guidance` do principal |
| Manifestos | `external` em `tool.email.send`, `tool.gmail.send/reply/forward/unsubscribe`, `tool.calendar.create/update/delete/respond` (versões não publicadas); `web` em `tool.browser.fetch` (1.4.0, não publicada) e `tool.rss.fetch` (**rss-news-tool 1.3.0**, receita `kiwi`) |
| assistant | `mind.md` §10: seguir a orientação; uma recusa vira oferta de recado ao responsável; nunca contornar |
| Docs | `PLUGIN_MANUAL` (en/pt): as tags `external`/`web` e os campos `deny`, `denyNote`, `quiet`, `guidance` da `access.policy` |

**Desvios do plano.**
- A orientação vai num campo próprio do `context.status` (`guidance`), e não no começo do
  `userProfile`: o assistente reconhece o grupo pela falta do `userProfile`, e a orientação também
  vale lá.
- Os responsáveis, quando não são nomeados, são os admins da casa (e não "quem a adicionou"): o
  `person.add` não sabe quem chama, e os admins já recebem as aprovações.
- O `tool-search` já trazia a tag `web`; só o `rss-news-tool` sobe de versão.

**Testes.** `FamilyTests` 51, sem pendentes (V24–V29 com o kernel, o `family`, o canal e o
`context` reais). `AccessTests` 17 (o veto por tag, pelos manifestos e no grupo). `ChannelTests` 18
(o silêncio, cruzando a meia-noite).

