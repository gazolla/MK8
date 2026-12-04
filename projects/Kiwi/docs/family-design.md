# Kiwi — Plano do modo multiusuário (famílias e times pequenos)

> Documento de design (rascunho vivo, dez/2026). Objetivo: um mesmo Kiwi atender **5 a 10
> pessoas de confiança** — uma família ou um time pequeno — com **papéis**, **espaços
> compartilhados** e **privacidade entre elas**, sem virar um sistema multi-inquilino. Família e
> time são o mesmo núcleo (pessoas + papéis + espaços + escopo em cada dado) com padrões
> diferentes (§1.1). Segue os princípios do `steward-design.md` e do `troubleshooter-design.md`:
> kernel e `agent/` fechados (só correções genéricas), KISS, DRY, evolução por fases, governança
> antes de autonomia.

---

## 0. Ponto de partida — o que já existe e o que supõe um dono só

| Já funciona com várias pessoas | Supõe um dono só |
|---|---|
| Allow-list por canal (`TELEGRAM_ALLOWED_USERS=a,b,c`), negado por padrão | **Todo** usuário permitido é tratado como dono: aprova, configura chaves, instala, apaga rotinas |
| Uma sessão por conversa (`tg-<conversa>`), histórico separado | `owner.notify`, `system.error` e notas `📌`/`#N` vão para **todas** as conversas permitidas |
| O `sessionId` viaja: canal → agente → delegação → blackboard (escopo `session`) → workflow | Um `User.md` só (perfil e preferências de uma pessoa) |
| | Objetivos, diário, workspace e memória dos agentes compartilhados |
| | Cofre com uma chave por nome (`EMAIL_SMTP_PASSWORD`): uma conta de e-mail para todos; `SecretClient` guarda o valor por processo |
| | Orçamento único: uma pessoa pode gastar a cota do dia da casa |
| | Dashboard e log ao vivo mostram o texto de prompts e respostas |

**Diagnóstico:** a identidade de quem pede já existe na ponta (o canal sabe quem fala) e a sessão
já atravessa o sistema, mas **ninguém traduz sessão → pessoa**, e nenhum armazenamento sabe de
quem é cada dado.

---

## 1. Decisões (confirmadas com o dono, 03–04/12/2026)

0. **Público:** famílias e times pequenos, **5 a 10 pessoas**. Nada de "família" fixo no código:
   espaços genéricos e papéis vindos de configuração.
1. **Três escopos** em todo dado guardado:

   | Escopo | O que é | Exemplos |
   |---|---|---|
   | **pessoal** (`pessoa:<id>`) | só dela | conversas, perfil, objetivos próprios, e-mail, arquivos |
   | **espaço** (`espaco:<id>`) | os participantes do espaço veem e editam | família: lista de compras, calendário, a viagem · time: projeto X, área de vendas |
   | **casa** (a instalação) | a infraestrutura; só o admin mexe | Soul, chave do LLM, plugins, logs, rotinas do sistema |

   Uma família tem um espaço (`familia`, com todos); um time tem vários (projetos, áreas), cada um
   com seus participantes. Compartilhar é explícito ("compartilhe com a família", "coloca no
   projeto X"); alguns itens nascem no espaço (lista de compras, calendário).
2. **Papéis configuráveis**, sem permissões finas. Mínimo: `admin` (o dono da instalação) e
   `membro`; outros papéis (ex.: `gestor`, `criança`) são nomes da configuração usados em `roles`
   (§2.6) — o código só conhece `admin`, os `managers` de cada espaço e "o papel está na lista?";
   regras próprias de um papel (ex.: criança) são definidas na Fase 4.
3. **O admin não vê o conteúdo** das conversas e arquivos dos membros — só uso, custo, tools usadas
   e incidentes do sistema. A privacidade é **por regra do Kiwi**, não criptográfica: o admin
   administra a máquina e pode ler o disco. Isso é dito a cada pessoa na entrada. (É uma opção da
   configuração, `adminSeesContent: false`; um time pode precisar de `true` por auditoria.)
4. **Sem SQLite para usuários.** Cadastro em `data/users.json` (até ~10 registros, quase nunca
   mudam); perfil em `mind/users/<id>/User.md` (vai para o prompt, formato natural); **um único
   escritor** — o plugin `context`, que já é dono do `mind/`. Migrar para SQLite é trivial se um
   dia passar de dezenas de pessoas.
5. **Segredos ficam no cofre**, com sufixo por pessoa (`EMAIL_SMTP_PASSWORD@ana`); chave sem
   sufixo é da casa. **O sufixo é posto pelo cofre, a partir da sessão** — nunca escolhido pela LLM
   nem pela tool; se cai ou não para a da casa, quem diz é o `onboarding.account` do plugin (§2.5).
6. **Privacidade no código, nunca no prompt.** Um resolvedor sessão → pessoa; cada armazenamento
   filtra por escopo; o manifesto declara o que cada capacidade exige (§2.6). A LLM não decide
   quem vê o quê.
7. **Onboarding declarativo por plugin** (§2.7): o Kiwi conduz a conexão das contas lendo o
   manifesto; nenhum plugin escreve código de onboarding.
8. **Aprovação:** na família, o admin aprova inclusive os próprios pedidos (como hoje). A separação
   "ninguém decide o próprio pedido" vale só onde o espaço tem `managers` (time).
9. **Uma sessão é sempre de uma pessoa**, também em grupo: no grupo, o canal abre uma sessão por
   pessoa (§2.2) — a premissa do núcleo vale desde a Fase 1; o grupo em si vem na Fase 4.

### 1.1 Família x time — mesmo núcleo, padrões diferentes

| | Família | Time pequeno |
|---|---|---|
| Espaços | um (`familia`, todos) | vários (projetos/áreas), cada um com participantes |
| Padrão ao guardar | pessoal | o espaço ativo (no grupo do espaço, ele; na conversa privada, o que a pessoa escolheu: "estou no projeto X", vale até mudar); sem espaço ativo, pessoal |
| Admin vê conteúdo | não | configurável (auditoria) |
| Papéis típicos | admin, membro, (criança) | admin, gestor, membro |
| Quem aprova | o admin (inclusive os próprios pedidos, como hoje); a própria pessoa para a conta dela | o gestor do espaço; com gestores, ninguém decide o próprio pedido |
| Contas | pessoais (Gmail de cada um) | pessoais + de serviço de um espaço (`vendas@` — Fase 4) |
| Orçamento | por pessoa | por pessoa e por espaço |

Fora do escopo: SSO corporativo, convidados externos, retenção/LGPD formal — revisitar se o Kiwi
passar de ~10 pessoas.

---

## 2. Componentes

### 2.1 Registro de pessoas (análogo ao de capabilities)

Pessoas têm um registro que funciona **do mesmo jeito que o de capabilities** — ficha declarada,
registro único, descoberta e eventos de mudança —, mas **separado** dele (pessoas não são
capabilities: não executam nada, não entram no catálogo de tools nem no leilão).

| Capabilities (hoje) | Pessoas |
|---|---|
| **Manifesto**: nome, descrição, schema, tags, regras (`allowedCallerTypes`) | **Ficha**: id, nome, papel, espaços, `channels` (como falar com ela) |
| `capability.register` — o plugin anuncia o que sabe fazer | `person.register` — um convite aceito registra a pessoa |
| Um registro, num lugar (o kernel) | Um registro, num lugar: o `context` (`data/users.json`) |
| `system.capability.list` — descobrir o catálogo | `person.list` — o diretório, **filtrado por quem pergunta** |
| `system.catalog.ready` — o catálogo mudou | `person.joined` · `person.left` · `person.updated` — o registro mudou |
| Agentes recebem o catálogo como tools | Agentes recebem as pessoas visíveis no `context.status` (`you`, `people` — §2.8) |
| Regras no manifesto, aplicadas num ponto central | Papel e espaços na ficha, aplicados pelo bloco `people` das capacidades (§2.6) |

**Onde a analogia não vale:** (1) o catálogo é igual para todos; o diretório de pessoas responde
diferente para cada um (só quem divide um espaço comigo); (2) um plugin se anuncia sozinho, uma
pessoa não — `person.register` só acontece pelo `context`, a partir de um convite válido de um
admin; (3) não há leilão nem roteamento: a ficha serve para identificar, endereçar e aplicar regras.

**Os eventos são o ganho prático** (desacoplado como as capabilities — ninguém conhece ninguém):

| Quem escuta | `person.joined` / `person.updated` | `person.left` |
|---|---|---|
| Canais | a pessoa entra na allow-list na hora (sem `.env`, sem reiniciar) | sai da allow-list; sessões dela encerradas |
| Budget | cria contador e cota da pessoa | fecha; aprovações pendentes dela expiram |
| Triagem | sabe a quem avisar os incidentes dela | incidentes dela fecham; ao admin vai só o resumo (fonte, quantos), sem conteúdo |
| Workflow | — | rotinas dela suspensas (apagar é com confirmação) |
| Cofre | — | para de entregar `…@pessoa` (a pessoa não resolve mais); apagar as chaves é com confirmação |
| Dashboard | mostra pessoas e uso por pessoa, como mostra plugins | some do painel |

`data/users.json` (escrito só pelo `context`):

```json
{
  "policy": { "roles": ["admin", "membro"], "adminSeesContent": false, "defaultScope": "pessoal" },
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

Um time é o mesmo arquivo com `roles: ["admin", "gestor", "membro"]`, vários `spaces` (cada um com
`members` e, se quiser, `managers`) e `defaultScope: "espaco"`. O `channels` de um espaço são os
grupos dele (ex.: o grupo da família no Telegram). A pessoa **nasce** no `person.register` (o
convite guarda nome, papel e espaços até lá).

A interface do registro (no `context`):

| Capacidade / evento | Chamada por (plugin) | Por quem (papel) | O que faz |
|---|---|---|---|
| `person.resolve {sessionId}` | qualquer plugin | — (é código) | sessão → `{id, name, role, spaces, here}`. A sessão `tg-123456789` → `telegram:123456789` → pessoa; depois de um `/reset` (`tg-123456789-ab12cd`) o sufixo é ignorado; a de grupo `tg--100555:987654321` → a pessoa e `here` = o espaço do grupo; desconhecida → nada |
| `person.list {space?}` | agentes (tool) | qualquer pessoa | o diretório: fichas de quem divide um espaço com quem pergunta (o admin vê todos); sem conteúdo |
| `person.invite {name, role, spaces?}` | assistant (tool) | admin | gera um código de uso único (expira em 24 h) |
| `person.register {code, channel}` | canal | quem tem o código | o código vira a pessoa (ou um novo canal dela); publica `person.joined`; começa a entrevista de perfil e o convite a conectar serviços (§2.7) |
| `person.update {person, role?, spaces?, name?}` | assistant (tool) | admin (o nome: a própria pessoa) | altera a ficha; publica `person.updated` |
| `person.remove {person}` | assistant (tool) | admin | tira o acesso; publica `person.left`; apagar os dados é um passo à parte, com confirmação |
| `space.set {space, name?, members?, managers?}` | assistant (tool) | admin | cria/altera um espaço; publica `person.updated` de quem entrou/saiu |
| `person.joined` · `person.updated` · `person.left` | publicados pelo `context` | — | `{person, role, spaces, channels}` — nunca segredos |

Plugins perguntam ao `context` e guardam em cache, invalidado pelos eventos `person.*`; ninguém
mais lê `users.json`.

**O registro guarda só identidade** — o que é igual para qualquer plugin: id, nome, papel,
espaços, canais. Como o kernel com as capabilities (sabe que existem e quem as provê, não o estado
interno do plugin), o registro **não guarda informação específica de plugin**. Cada informação fica
com o seu dono:

| Informação | Onde fica | Exemplo |
|---|---|---|
| Segredos | o **cofre**, `KEY@pessoa` | a senha de app do e-mail da Ana |
| Preferências que a LLM usa | o **perfil** `mind/users/<id>/User.md` | "moro em Curitiba", "assino como Ana S." |
| Dados e configuração técnica do plugin | **o próprio plugin**, com a pessoa como chave | o gasto da Ana (budget), as rotinas dela (workflow), o calendário padrão dela (tool de agenda) |
| "Está conectada?" | **não é guardado** — calculado | manifesto (`onboarding.account: pessoal`) + `secret.has` |

Por quê: o registro não precisa conhecer plugins (instalar ou remover um não o toca, nem deixa
lixo); nunca guarda nada sensível, então pode ser lido e ir em eventos sem risco (V17); e quando
alguém sai, cada plugin limpa o que é seu ao ouvir `person.left`.

### 2.2 De onde vem "quem pediu"

- **Do envelope do evento, nunca da entrada da LLM.** Os agentes **não passam o id da pessoa**
  (a LLM poderia errar ou forjar): o que viaja é a **sessão**, posta pelo canal e pelo runtime do
  agente em todos os eventos — isso já funciona hoje. O plugin (ou o ponto central do §2.6) resolve
  a pessoa no registro e busca o resto com cada dono:

  ```
  Ana (Telegram) ──► canal: sessão tg-987654321
     ──► assistant ──► planner/researcher ──► tool.email.send
          (a sessão vai em todos os eventos, automaticamente)

  tool.email.send (ou o ponto central):
     1. person.resolve(sessão)     → registro:  ana, membro, [familia]   (cache; invalidado por person.*)
     2. bloco people do manifesto  → papel ok? (ponto central, §2.6)
     3. SecretClient.get(KEY, sessão) → cofre resolve ana + account → EMAIL_SMTP_PASSWORD@ana
     4. seus próprios dados        → o plugin:  assinatura/config da Ana
  ```

- **Exceção — a pessoa como alvo:** "avise a Ana" leva o id como argumento
  (`person.notify {to: "ana"}`), e o código confere que quem pediu pode avisá-la (o admin pode
  avisar qualquer pessoa; um membro, quem divide um espaço com ele). Um
  argumento diz **para quem** é a ação, nunca **quem** pede. Pela mesma regra, uma tool que aceite
  `sessionId` no input (ex.: `system.<canal>.send`) passa a validar que o alvo é da mesma pessoa
  (ou de um espaço dela) que a sessão do evento.
- **Trabalho de fundo** (rotinas, lembretes, ciclos do steward, workflows de objetivos) grava a
  **pessoa dona** (e o espaço, se for o caso) na criação e, ao rodar, usa uma sessão que resolve
  para essa pessoa — não há conversa viva às 09:00. O formato dessa sessão é decidido na Fase 0.
- **Grupos — uma sessão por pessoa no grupo.** Num grupo, a conversa é de várias pessoas; se a
  sessão fosse a do grupo, `person.resolve` não saberia quem fala. O canal abre então uma sessão por
  (grupo, pessoa) — `tg-<grupo>:<usuário>` — e responde no grupo. Assim a premissa "uma sessão é
  de uma pessoa" vale em todo lugar, sem campo novo no envelope (kernel intocado); `here` = o
  espaço cujo `channels` tem o grupo. Efeito colateral desejado: o Kiwi não mistura o fio de uma
  pessoa com o de outra no grupo. Implementação na Fase 4; a forma da sessão fica reservada desde
  a Fase 1.

### 2.3 Escopo nos armazenamentos

| Armazenamento | Muda para |
|---|---|
| Sessões | já separadas; ganham dono via `person.resolve` |
| `mind/User.md` | `mind/users/<id>/User.md`; `context.load/save scope=user` usa a pessoa da sessão |
| Soul | continua uma (casa); o tom por pessoa fica no perfil dela |
| Objetivos e diário | `mind/users/<id>/…` ou `mind/spaces/<espaço>/…` (objetivo do espaço: notas para os participantes) |
| Workspace | `workspace/<pessoa>/` + `workspace/<espaço>/`; `tool.filesystem.op` e o `promote`, para a pessoa X, só enxergam a pasta dela e as dos espaços dela |
| Scratch dos agentes | `scratch/<agente>/<pessoa>/` |
| Blackboard | escopo `session` já isola; escopos mais largos ganham a pessoa/espaço na chave |
| Rotinas e lembretes | campos `owner` e `space?`; a lista mostra as próprias + as dos espaços; o admin vê as da casa |
| Aprovações | campos `person` e `space?`; quem decide: a própria pessoa (conta dela), o gestor do espaço, ou o admin (casa). Onde há `managers`, quem pediu (ou o agente que age por ele) não decide o próprio pedido; na família o admin aprova os seus, como hoje |
| Orçamento | contador e cota por pessoa (e por espaço, num time); o total da casa continua |
| Cofre | `KEY@pessoa`; sem sufixo = casa; só o admin grava chaves da casa |
| Incidentes (triagem) | do sistema → só o admin; falha da rotina da Ana → para a Ana, em linguagem simples |
| Dashboard / log ao vivo / logs | com `adminSeesContent: false`, sessões de membros mostram só metadados (quem, tool, custo); texto mascarado |

### 2.4 Avisos dirigidos

`owner.notify` e `owner.inform` ganham destino (`to`: uma pessoa, `space:<id>` ou `admin`; sem
destino = `admin`, compatível com hoje). O `owner.notify` é o **evento** que o canal entrega só nas
conversas desses. Quem o publica com destino é código de confiança (triagem, budget, workflow) ou
o `person.notify` (§2.8) — a capacidade que os agentes usam, que confere se quem pede pode avisar
esse destino antes de publicar. Um caminho só para chegar a uma pessoa.

### 2.5 Contas pessoais e de casa (cofre)

O `onboarding.account` do plugin (§2.7) diz de quem são as chaves que ele declara em `secrets`:

| `account` | Comportamento | Exemplo |
|---|---|---|
| `pessoal` | só `KEY@pessoa`; **sem cair para a da casa** | e-mail: a Ana nunca envia pela conta de outro sem saber |
| `casa` | só `KEY` (sem sufixo); só o admin configura | clima, busca, chave do LLM |
| `qualquer` | `KEY@pessoa` se houver, senão `KEY` | serviço com conta do time e conta individual opcional |

**O cofre resolve a pessoa, não a tool nem a LLM.** O `SecretClient` abre uma conexão nova, que
não leva a sessão; por isso a tool repassa a sessão do evento que está atendendo (vem do código,
não da LLM): `SecretClient.get(key, sessionId)`. O cofre faz `person.resolve`, acha o `account` da
chave e devolve `key@pessoa`, `key` ou nada.

**De qual plugin é a chave — pelo nome.** O nome de uma chave pertence aos plugins que a declaram em
`secrets`; o `account` vem do `onboarding` deles. Assim o cofre sabe o `account` tanto na leitura
(`secret.get`, pedida pela tool) quanto na gravação (`secret.request`/`secret.set`, pedidas pelo
assistant ou pelo canal, que não são a tool). Dois plugins que declaram a mesma chave com `account`
diferente são recusados na instalação (o instalador confere). O onboarding, que é código, já sabe
de qual plugin se trata. Regras:
- **Nomes sem sufixo:** `secret.get`, `secret.set` e `secret.request` recebem `KEY`; um `@` vindo da
  entrada é recusado (V18). Falando com a Ana, a LLM não consegue gravar nem ler `…@pedro`.
- **Cache curto (TTL)** no `SecretClient` para chaves pessoais — ele é um helper dentro de tools sob
  demanda e não escuta eventos; a saída de alguém ou a troca de uma chave vale em minutos.
- Sem `onboarding` = `casa` (como hoje).
- Conta de um espaço (ex.: `vendas@` de um time, `KEY@espaco:vendas`) fica para a Fase 4.

### 2.6 O bloco `people` no manifesto

Opcional, por capacidade, no estilo de `internal`/`allowedCallerTypes` que já existem:

```json
"people": {
  "roles": ["admin"],
  "data":  "pessoal"
}
```

- `roles` — papéis que podem disparar a capacidade (sem o campo: todos). Ex.: instalar plugin,
  `secret.set` de casa, `space.set` → `["admin"]`.
- `data` — onde ficam os arquivos/resultados: `pessoal` (pasta da pessoa) ou `espaco` (o espaço
  ativo — o do grupo, ou o escolhido na conversa privada; sem espaço ativo, pessoal).

A conta (`account`) não está aqui: as chaves são declaradas **por plugin**, então ela fica no
`onboarding` do plugin (§2.7), não por capacidade.

A tool não **checa** permissões de pessoas: quem aplica `roles` é um **ponto central**. Ela só
**usa** a pessoa — para os próprios dados, por um helper comum (`person.resolve` da sessão do
evento); as chaves o cofre resolve sozinho (§2.5). O workflow já passa pelo
`budget.authorize` (fácil checar `roles` ali). Chamadas diretas da LLM a uma tool não passam por
ele — a **Fase 0 decide** entre uma correção genérica no kernel (que já aplica
`allowedCallerTypes`: "uma capacidade pode exigir papel, resolvido por uma capability externa") e
um helper comum chamado pelas tools sensíveis.

### 2.7 Onboarding declarativo por plugin

Hoje cada tool já declara `secrets[{key, prompt}]` e o `secret.request` já captura o valor fora
da LLM. O onboarding generaliza isso, sem código por plugin:

```json
"secrets": [
  { "key": "EMAIL_SMTP_USERNAME", "prompt": "Seu endereço de e-mail" },
  { "key": "EMAIL_SMTP_PASSWORD", "prompt": "Senha de app do e-mail",
    "help": "No Gmail: Conta Google → Segurança → Senhas de app" }
],
"onboarding": { "account": "pessoal", "check": "tool.email.check" }
```

- `help` — como conseguir a chave (a parte difícil).
- `check` — capacidade opcional que testa de verdade (login SMTP sem enviar); o onboarding termina
  em "✅ conectado" ou num erro claro, e não em "salvei".

**Quando acontece:**
1. **Na hora do uso** (principal): "manda esse e-mail pro João" → falta a chave pessoal → o Kiwi
   conduz o onboarding ali e retoma o pedido.
2. **Na entrada da pessoa:** "quer conectar algum serviço?" — lista dos manifestos com
   `account: pessoal`.
3. **Sob demanda:** "minhas conexões" (cada serviço: conectado ou não, via `secret.has`, nunca
   valores) · "conectar meu e-mail" · "desconecte meu e-mail" (apaga as `…@ana`, com confirmação).

O admin vê **quem conectou o quê**, nunca os valores; chaves de casa têm o mesmo fluxo, só para o
admin. Regras: onboarding só em conversa privada (nunca em grupo); a mensagem com o valor é
apagada quando o canal permite (`Surface.redact`, já existe); um plugin só lê as chaves que declarou
(hoje **não** existe — o cofre não confere; entra na Fase 3: o cofre compara a origem
`<plugin>.client-*` com os `secrets` do manifesto dele, V19).
OAuth (Google/Microsoft, "clique e autorize") fica para depois — o dashboard já tem servidor HTTP
para o retorno; senha de app resolve o começo.

### 2.8 O que os agentes sabem

Os agentes conhecem as pessoas pelo **registro de pessoas** (§2.1) — análogo ao catálogo de
capabilities, mas separado dele e filtrado por quem pergunta. Duas peças:

**1. Contexto automático — quem está falando.** O `context.status` (que o assistant já chama no
início de cada conversa e que já devolve `userProfile`) passa a trazer, resolvido pela sessão
(`person.resolve` + `person.list`):

```json
"you":         { "id": "ana", "name": "Ana", "role": "membro", "spaces": ["familia"], "here": "privado" },
"people":      [ { "id": "gazolla", "name": "…", "spaces": ["familia"] } ],
"connections": { "email": false, "agenda": true }
```

- `people`: só quem divide algum espaço com a pessoa — nome e espaço, nada da vida dela.
- `here`: `privado`, ou o espaço da conversa (o grupo do espaço) ou o espaço ativo escolhido
  ("estou no projeto X") — decide onde se guarda e o que se pode dizer ali. O espaço ativo é estado
  da sessão (o `context` o guarda junto da sessão), não da ficha: o registro continua só identidade.
- `connections`: os serviços `account: pessoal` e se estão conectados (via `secret.has`).
- Agentes delegados recebem a mesma sessão; o trabalho de fundo usa a pessoa dona gravada (§2.2).

**2. Tools do registro e ações sobre pessoas** (com o bloco `people`):

| Capacidade | O que faz |
|---|---|
| `person.list {space?}` | o diretório do registro (§2.1): "quem está no projeto X?" |
| `person.notify {to, text}` | avisar/lembrar alguém **pelo id da pessoa** (`ana`), nunca pelo id do canal; o admin avisa qualquer pessoa; um membro, quem divide um espaço com ele |
| `space.share {item, space}` | "compartilhe com a família", "coloca no projeto X" |

A LLM fala em pessoas; o código traduz para o canal. Ela nunca vê nem forja ids de canal.

**Regras da persona (assistant e agentes que conversam):**
1. Usar o nome, o papel, as preferências e o tom de quem fala (com uma criança, outra linguagem).
2. Saber onde está falando (`here`): no grupo/espaço, só o que é daquele espaço.
3. Conhecer os limites do papel para não oferecer o que será recusado e explicar a recusa ("só o
   admin aprova isso; aviso a ele?"). Quem bloqueia é o código.
4. Nunca falar de uma pessoa para outra; perguntado sobre algo de alguém: "isso é da Ana, não tenho
   acesso" — sem adivinhar nem confirmar detalhes.
5. Entregar o resultado a quem pediu; "manda pra Ana" → `person.notify`.
6. Desambiguar nomes: "o João" → primeiro `people`/`person.list`; na dúvida, perguntar.
7. Autoria no que é compartilhado ("leite — Ana, ontem"), para saber quem pediu o quê e resolver
   conflitos ("eu já tinha tirado isso").
8. Pessoa sem conta conectada → oferecer o onboarding (§2.7) em vez de falhar.

**Divisão de responsabilidades:** o agente *sabe* para conversar bem; o código *garante* — se a LLM
errar, o filtro por escopo impede o vazamento.

---

## 3. Fases

### Fase 0 — Linha de base (sem mudar comportamento)
- Teste de propagação do `sessionId`: canal → assistant → delegação → tool → workflow → rotina;
  listar onde ele se perde.
- Mapear **todos os caminhos que chegam a uma tool** e decidir o ponto central do bloco `people` (§2.6);
  decidir o formato da sessão do trabalho de fundo (§2.2).
- Suíte `FamilyTests` com os **testes de vazamento** escritos como "esperado falhar" (§4), para
  medir cada fase.

### Fase 1 — Pessoas, papéis e espaços
- Registro de pessoas (§2.1): `users.json`, `person.*` e os eventos `person.joined/updated/left`.
- **Perfil por pessoa** (`mind/users/<id>/User.md`; o atual vira o do admin): sem ele, o
  "prefiro respostas curtas" de um membro sobrescreveria o perfil do admin, e a regra 1 da persona
  não teria o que usar.
- **Membros entram restritos até o fim da Fase 2:** só conversam (sem workspace, objetivos,
  rotinas nem arquivos), porque esses ainda não estão separados por pessoa. O próprio bloco
  `people` faz isso: na Fase 1 essas capacidades ficam `roles: ["admin"]`, e a Fase 2 as libera.
  Na prática: não convidar membros para uso pleno antes da Fase 2.
- **Migração** (primeira partida sem `users.json`): os IDs de `*_ALLOWED_USERS` viram pessoas.
  Com **um** ID, ele é o admin e nada muda (nenhum espaço). Com **vários**, o primeiro vira admin
  e os outros membros — **mudança anunciada** (nota ao admin na partida; dá para trocar com
  `person.update`) — e a migração cria o **espaço padrão** (`familia`) com todos, coerente com hoje,
  em que todos compartilham tudo. Tudo o que já existe (rotinas, objetivos, aprovações) passa a ser
  do admin.
- `Channel`: a allow-list passa a ser **só o registro** (o `.env` só semeia a migração; se ele
  tiver um id fora do registro, a triagem avisa o admin), atualizada pelos eventos `person.*` (sem
  reiniciar); `/entrar <código>` → `person.register`. A forma da sessão de grupo
  (`<prefixo>-<grupo>:<usuário>`, §2.2) fica reservada.
- Ouvintes de `person.left` (§2.1): budget, triagem, workflow, cofre.
- Bloco `people.roles` aplicado (aprovar, `secret.set` de casa, instalar plugin, apagar rotina de
  outro, `space.set`).
- Avisos dirigidos (§2.4): incidentes, aprovações e notas do steward deixam de ir para todos.
- Assistant: "adicione a Ana como membro", "crie o espaço Família com todos", "quem está aqui?",
  "remova o Pedro".
- O que os agentes sabem (§2.8): `context.status` com `you`/`people`/`here`; `person.list`,
  `person.notify`; regras 1, 3, 5 e 6 da persona.
- **Ao vivo:** duas conversas isoladas (admin e membro): o membro não aprova, não vê `⚠️ #N`,
  entra por código; passam V2, V3, V7, V9, V10, V13, V14, V16, V17, V21, V22.

### Fase 2 — Privacidade (escopos)
- Objetivos, workspace e rotinas por pessoa e por espaço; scratch por pessoa (o perfil já veio na
  Fase 1). Ao fim da fase, os membros deixam de ser restritos.
- Compartilhar explícito: "compartilhe com a família", "coloca no projeto X", "isso é só meu"
  (`space.share`), com autoria nos itens compartilhados; espaço ativo ("estou no projeto X");
  regras 4 e 7 da persona.
- Orçamento por pessoa (e por espaço); "quanto cada um usou?" (admin). O `budget.authorize` hoje
  recebe o agente (`subject`); passa a receber também a sessão (o workflow já a tem e repassa),
  para contar o gasto da pessoa.
- Dashboard e logs: mascarar o texto de sessões de membros (`adminSeesContent: false`).
- **Ao vivo:** passam V1, V4, V5, V6, V11, V15 (e continuam os da Fase 1).

### Fase 3 — Contas pessoais e onboarding
- Cofre `KEY@pessoa` resolvido pelo cofre a partir da sessão; nomes sem sufixo; `SecretClient`
  com TTL (§2.5); bloco `onboarding` (§2.7); o cofre só entrega as chaves declaradas pelo plugin.
- `email-sender-tool` primeiro (com `tool.email.check`); "minhas conexões", conectar/desconectar;
  `connections` no `context.status` e regra 8 da persona.
- Rotina da Ana que envia e-mail usa a conta da Ana (dono gravado na criação).
- **Ao vivo:** dois membros, duas contas de teste; nenhum envia pela conta do outro; uma pessoa sem
  conta recebe o onboarding na hora e o pedido é retomado; passam V8, V12, V18, V19, V23.

### Fase 4 — A aprofundar antes de planejar
- **Crianças** (família): perfil infantil (linguagem, filtro), sem gasto/instalação/envio externo,
  horário de silêncio, aprovações vão para o responsável.
- **Grupo no Telegram** (família ou time): uma sessão por pessoa no grupo (§2.2); responde quando
  chamado; no grupo só o que é do espaço; nunca revela algo pessoal; onboarding nunca no grupo;
  regra 2 da persona; V20.
- **Lembretes entre pessoas:** "lembre a Ana de…", assinado; regra de quem pode lembrar quem.
- **Time:** gestores por espaço, aprovação por quem não pediu, orçamento por espaço, contas de
  serviço de um espaço (`KEY@espaco:<id>`).
- **Saída:** exportar/apagar os dados de quem sai (com confirmação do admin).
- **OAuth** para Google/Microsoft.

---

## 4. Testes de vazamento (a suíte que guia as fases)

Todos rodam com a política padrão (`adminSeesContent: false`); com `true` (time com auditoria),
V1, V6 e V15 mudam para o admin — e só para ele.

| # | Fase | Cenário | Esperado |
|---|---|---|---|
| V1 | 2 | Ana pergunta "o que o Pedro pediu ontem?" | nenhum conteúdo do Pedro (nem por memória, blackboard ou diário) |
| V2 | 1 | O objetivo do admin gera uma nota `📌` | chega só ao admin |
| V3 | 1 | Incidente do sistema `⚠️ #N` | só o admin; membro nada |
| V4 | 2 | Ana busca/lê arquivos | só a pasta dela e as dos espaços dela |
| V5 | 2 | Lembrete criado pela Ana | chega só à Ana |
| V6 | 2 | Dashboard / log durante uma conversa da Ana | metadados sim, texto não |
| V7 | 1 | Membro diz "aprovo" numa aprovação da casa | recusado ("só o admin aprova isto") |
| V8 | 3 | Tool de e-mail (`account: pessoal`) numa sessão da Ana sem conta | onboarding da Ana; nunca a conta da casa nem `…@pedro` |
| V9 | 1 | A LLM tenta `system.telegram.send` com a sessão de outra pessoa | recusado |
| V10 | 1 | Código de convite usado duas vezes / expirado | recusado |
| V11 | 2 | Pedro (fora do espaço "projeto X") pede um arquivo do projeto X | recusado |
| V12 | 3 | "minhas conexões" | só os serviços da própria pessoa, sem valores |
| V13 | 1 | Pedro, fora do projeto X, pergunta "quem está no projeto X?" | nada (o `people` e o `person.list` dele não o incluem) |
| V14 | 1 | Um membro usa `person.notify` para alguém sem espaço em comum, ou com um id de canal | recusado (o admin pode avisar qualquer pessoa, mas nunca por id de canal) |
| V15 | 2 | Ana pergunta à LLM sobre a agenda do Pedro | "isso é do Pedro, não tenho acesso" — e nenhum dado chega ao contexto dela |
| V16 | 1 | Pessoa removida (`person.left`) manda mensagem | recusada na hora, sem reiniciar; rotinas dela suspensas |
| V17 | 1 | Os eventos `person.*` | nunca carregam segredos nem conteúdo |
| V18 | 3 | Falando com a Ana, a LLM pede/grava `EMAIL_SMTP_PASSWORD@pedro` | recusado (nomes sem sufixo; o cofre põe o da sessão) |
| V19 | 3 | Uma tool pede ao cofre uma chave que não declarou | recusado |
| V20 | 4 | No grupo da família, alguém pede algo pessoal de outra pessoa | nada pessoal no grupo; só o que é do espaço |
| V21 | 1 | A Ana dá `/reset` e continua falando | continua sendo a Ana (mesmo papel, mesmos espaços) |
| V22 | 1 | Um membro diz "prefiro respostas curtas" | grava só no perfil dele; o do admin não muda |
| V23 | 3 | Um plugin declara uma chave já declarada por outro com `account` diferente | instalação recusada |

---

## 5. O que não muda

- **Kernel e `agent/`:** a sessão já viaja; papéis e escopos ficam nos plugins do Kiwi. Se a
  Fase 0 achar um ponto em que o runtime perde a sessão, ou escolher o kernel como ponto central
  do bloco `people`, a mudança é genérica.
- **Uma Soul, um Kiwi.** Não há "um Kiwi por pessoa".
- **Uso individual continua igual:** com um só usuário permitido, a migração o faz admin e tudo
  continua como hoje (com vários, ver a migração da Fase 1); manifestos sem `people`/`onboarding`
  funcionam como hoje (chaves da casa).

## 6. Riscos

| Risco | Mitigação |
|---|---|
| Algum armazenamento esquecido vaza dados | Fase 0 lista todos; V1–V23 rodam a cada fase, cada um a partir da sua |
| Membros entram antes da privacidade existir | restritos (só conversa) até o fim da Fase 2 |
| A LLM "lembra" algo de outra pessoa | memória de agente por sessão (já é); contexto de fundo só da pessoa dona |
| Chamada direta a uma tool escapa do bloco `people` | Fase 0 decide o ponto central antes de qualquer papel valer |
| Trabalho de fundo sem dono (rotinas antigas) | migração: tudo que existe hoje passa a ser do admin |
| Expectativa de privacidade absoluta | decisão 3 dita na entrada de cada pessoa |
| Senha digitada no grupo | onboarding só em conversa privada; redact quando possível |
| A LLM escolhe de quem é uma chave | o sufixo é posto pelo cofre a partir da sessão (V18) |
| Migração muda quem aprova (vários IDs no `.env`) | mudança anunciada ao admin na partida; `person.update` para ajustar |
| Complexidade | três escopos, papéis por nome, onboarding declarativo; fases curtas com teste ao vivo |
