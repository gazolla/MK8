# F1 — redesenho: a família como componente, a política num interceptor

Status: **aprovado e implementado** (14/12/2026; resultado em `family-design.md` §9). Substitui a primeira implementação da F1
(branch `feat/family-f1`, nada commitado), que espalhava a família por oito plugins e pela
plataforma (`helpers/People.java`).

## 1. Princípios (o que este desenho garante)

1. **Todo plugin é reutilizável sozinho.** Sem o plugin `family` instalado, nenhum plugin muda de
   comportamento: o Kiwi é exatamente o de hoje (V0).
2. **A base não sabe o que é família.** Nenhum plugin de base fala de pessoa, admin, membro, espaço
   ou recado. Eles falam de conceitos genéricos: *principal* (um id opaco de quem fala), *capacidade
   protegida*, *contas de um canal*.
3. **Componentes conversam só pelo barramento.** Ninguém lê o arquivo de outro.
4. **Uma regra, um lugar (DRY).** Quem pode chamar o quê é decidido uma vez, no interceptor; os
   plugins só **declaram** o que é protegido.
5. **Intercambiável.** `family` é um provedor de política; um plugin "time" ou "ldap" pode ocupar o
   mesmo lugar sem tocar em mais nada.
6. **O kernel não muda.** O interceptor novo usa o ponto de extensão que o kernel já oferece (a
   lista de interceptores por nome); `Kernel.java` não é editado (a fonte entra por `jbang -s`,
   verificado).

## 2. Visão geral

```
            ┌──────────── family (plugin novo) ─────────────┐
            │ registro (data/family/), person.*, space.*,    │
            │ recado, migração                               │
            │ publica: access.policy  (evento)               │
            └───────────────▲───────────────┬────────────────┘
       channel.accounts     │               │ access.policy
   (canais se apresentam)   │               ▼
┌──────────────┐     ┌──────┴──────────────────────────────────────┐
│ telegram     │     │ AccessInterceptor (kernel/interceptors/)     │
│ discord      │◄────│ guarda a política; a cada capability.invoke  │
│ console      │     │ de uma capacidade "guarded", confere a sessão│
└──────────────┘     └──────────────────────────────────────────────┘
  consomem a política     budget, vault, plugin-installer: só declaram
  (quem entra, avisos)    "guarded": true no plugin.json — zero código
```

## 3. Contratos genéricos (vão para o Plugin Manual)

### 3.1 `"guarded": true` — numa capacidade do `plugin.json`

Diz: "esta capacidade, chamada a partir de uma sessão, só pode seguir se a política deixar".
Não diz papel nenhum. Sem política carregada e sem provedor instalado, é ignorado.

Primeiras capacidades protegidas (só manifesto, sem código):

| Plugin | Capacidades |
|---|---|
| budget | `budget.approval.decide`, `budget.approval.revoke` |
| vault | `secret.set`, `secret.request` |
| plugin-installer | `tool.plugin.install`, `tool.plugin.apply`, `tool.plugin.remove` |
| workflow | `system.workflow.routine.save`, `.run`, `.delete` (rotina roda sem sessão: é da casa até a F2) |
| family | `person.add`, `person.update`, `person.remove`, `space.set` |

### 3.2 Evento `access.policy` — publicado pelo provedor de política

```json
{"version": 1,
 "principals": [
   {"id": "dono", "name": "Gazolla", "guarded": true,  "notices": true,  "primary": true,
    "accounts": ["telegram:42", "console:local"], "sessions": ["tg-42", "console-local"]},
   {"id": "ana",  "name": "Ana",     "guarded": false, "notices": false,
    "accounts": ["telegram:77"], "sessions": ["tg-77"]}],
 "unknownSessions": "deny-guarded"}
```

- `sessions`: prefixos de sessão; uma sessão é do principal quando é igual a um deles ou começa
  com ele seguido de `-` (`tg-77-1a2b3c4d`, depois do `/reset`). Quem os monta é o provedor, a
  partir do que os canais anunciaram (3.3) — o kernel e os canais só comparam texto.
- `guarded`: pode chamar capacidades protegidas.
- `notices`: recebe os avisos do sistema (`owner.notify` sem destino, `system.error`).
- `primary`: o dono da instalação (o perfil dele continua `mind/User.md`).
- `unknownSessions`: o que vale para uma sessão que não é de ninguém (um grupo, um estranho com
  `*`): `deny-guarded` (padrão) ou `allow`.
- Uma chamada **sem sessão** (plugin chamando plugin, rotina) nunca é barrada — como hoje.

### 3.3 Evento `channel.accounts` — publicado por cada canal ao subir

```json
{"channel": "telegram", "prefix": "tg", "accounts": ["42"]}
```

As contas que o canal permite pela própria configuração (pareamento, `*_ALLOWED_USERS`) e o
prefixo das suas sessões. O canal não sabe quem escuta; sem `family`, ninguém escuta.

### 3.4 `owner.notify {text, icon?, to?}` — campo `to` (aditivo)

`to`: o id de um principal (ou lista). Com `to`, o canal entrega só às contas desse principal.
Sem `to`, como hoje, aos que têm `notices: true` (sem política: a todos de hoje).

## 4. Os componentes

### 4.1 `AccessInterceptor` (plataforma) — novo, ~150 linhas

- Arquivo novo `kernel/interceptors/access/AccessInterceptor.java`; o `Kernel.java` não muda.
- `launcher/Boot.java`: o nome na lista `INTERCEPTORS` (depois do `SecurityInterceptor`, antes do
  `IdempotencyInterceptor`: uma resposta em cache nunca chega a uma conversa que a política nega) e
  a fonte por `jbang --sources`. Plataforma 1.0.3.
- Aprende quais capacidades são `guarded` pelo catálogo (`system.catalog.entry`, como o
  `SecurityInterceptor`) e quem é provedor de política pelo manifesto (`"accessPolicy": true`).
- Guarda a última `access.policy` **só se vier do provedor**; a de qualquer outro plugin é
  descartada ali mesmo (não chega a canal nem ao `context`, que por isso confiam no que ouvem). Dois
  provedores instalados: recusa os dois e emite `system.error` (a mesma regra de "capacidade
  oferecida duas vezes não é adivinhada").
- Em cada `capability.invoke` de capacidade `guarded` com sessão: confere na memória, sem ida e
  volta. Negado → `capability.error` ao chamador com o motivo ("só quem cuida da casa faz isso").
- **Fail-closed:** provedor instalado e política ainda não recebida → chamadas protegidas com
  sessão são negadas ("a política ainda não carregou"). Sem provedor instalado → tudo passa (hoje).
- Não conhece pessoa, família, canal nem formato de sessão além de "começa com".

### 4.2 `family` (plugin novo, `system`, persistente, `"accessPolicy": true`)

- Dono do registro (`data/family/users.json`): pessoas, papéis (admin/membro), espaços, contas.
- Capacidades: `person.list`, `person.add`, `person.update`, `person.remove`, `space.set`,
  `space.notify` (recado → `owner.notify {to}`).
- Escuta `channel.accounts`: na primeira vez cria o registro com o dono (admin, `primary`) dono de
  todas as contas anunciadas (migração B); depois, conta nova anunciada vai ao admin até haver
  convites (F2).
- Traduz o registro em `access.policy` (admin → `guarded`+`notices`; membro → nenhum dos dois) e a
  republica a cada mudança e ao subir.
- Reaproveita quase inteiro o `Household.java` da primeira tentativa.

### 4.3 Canais — telegram, discord, console (`Channel.java`, idêntico nos três)

- Publicam `channel.accounts` ao subir e depois de um `/pair`/`unpair`.
- Assinam `access.policy` (opcional; um canal recriado por um `/pair` guarda a que ouviu): uma conta de um principal entra sem reiniciar e sai na hora;
  avisos sem `to` vão a quem tem `notices`; com `to`, às contas daquele principal; `send` pedido da
  sessão de um principal só alcança as contas dele; a chave capturada vai ao cofre com a sessão.
- Sem política: exatamente o comportamento de hoje.

### 4.4 `context`

- Assina `access.policy` (opcional; como é sob demanda, se não ouviu nenhuma pede uma vez a
  capacidade `access.policy`) só para duas coisas que são dele: o perfil (`user`) do
  principal que fala (`mind/users/<id>/User.md`; o `primary` continua `mind/User.md`) e a Soul
  (salvar a Soul exige `guarded`). `context.status` ganha `you` (id, nome) quando há política.
- O registro **não** fica mais no `context`.

### 4.5 `assistant` — só texto

O `mind.md` §6 da primeira tentativa, com `person_list`/`space_notify` vindos do `family`.

### 4.6 Não mudam

`budget`, `vault`, `plugin-installer`, `workflow` (só o manifesto: `"guarded": true`; a rotina por
pessoa vai para a F2, junto com o V14 e o V-bg), `agent/`, `Kernel.java`, todos os outros plugins.

## 5. O que sai da primeira tentativa

| Sai | Por quê |
|---|---|
| `helpers/People.java` (template, `New.java`, `GeneratorTests`, mk8-registry) | estado compartilhado por arquivo e domínio na plataforma |
| registro e `person.*` dentro do `context` | o registro é da família |
| checagens em código em budget, vault, installer, workflow | viram `"guarded"` no manifesto |
| `ensureHelpers` no installer | perde o motivo |

Fica: F0 inteira, os cenários V0–V10 do `FamilyTests`, a lógica do `Household.java` (vai para o
`family`), a lógica de destino no `Channel.java` (passa a ler a política em vez do arquivo), o
`mind.md` §6. `VERSION` 1.0.3 continua (agora pelo interceptor).

## 6. Passos evolutivos (cada um testado antes do próximo)

1. **Interceptor** + `Boot.java` + `tests/AccessTests.java` (interceptor isolado: guarded,
   sem sessão, sem provedor, provedor sem política, dois provedores, política de impostor).
   `KernelTests` e `SecurityTests` sem mudança.
2. **Manifestos** `"guarded": true` em budget, vault e installer (versões só de manifesto).
3. **Plugin `family`**: registro, migração por `channel.accounts`, `access.policy`, `person.*`,
   `space.notify`.
4. **Canais**: `channel.accounts` e consumo da política.
5. **`context`**: perfil por principal e Soul protegida.
6. **`assistant`**: persona.
7. **`FamilyTests`** V0–V10 religados aos contratos; Smoke e RoutingEval com o Kiwi parado; teste ao
   vivo com uma segunda conta.

## 7. Testes que provam os princípios

- **V0 sem `family`**: todas as suítes atuais passam sem mudança; o Kiwi sem o plugin é o de hoje.
- **V0 com `family`**, dono sozinho: vê o mesmo de antes (V0f).
- **Intercambiável**: o `AccessTests` usa um provedor falso (não o `family`) — o interceptor não
  depende dele.
- **Reutilizável**: cada plugin de base roda nos seus testes sem política e sem `family`.
- **V1–V10**: avisos só a quem tem `notices`, aprovação negada a membro, `send` só às próprias
  contas, recado só com espaço em comum, lista sem espaços alheios, remoção imediata, `/reset`
  mesma pessoa, perfil próprio, quem é quem sem o `family` responder (o interceptor e os canais
  guardam a última política).

## 8. Riscos

- **O interceptor roda no processo do kernel**: pequeno, sem I/O, sem chamadas; testado à parte.
- **Política atrasada no boot**: o `family` é persistente e sobe antes dos canais; até a política
  chegar, o fail-closed nega só as ações protegidas.
- **Impostor de política**: aceita só do plugin com `"accessPolicy": true`, e nunca de dois.
- **Sessão de grupo** (`tg--100…`): é desconhecida → `deny-guarded`; o grupo por pessoa é a F3.

## 9. Decisões do dono (aprovadas em 14/12/2026, com as recomendações)

1. **`unknownSessions` padrão**: `deny-guarded` (recomendado: um grupo ou um estranho não aprova
   nem instala) ou `allow` (idêntico a hoje para quem não está no registro).
2. **A receita `kiwi` inclui o `family`?** Recomendo **não**: o `kiwi` fica como hoje; quem quer
   família usa a receita `family` (ou instala o plugin). Revê a decisão 15 ("um código, duas
   receitas" passa a ser "uma base, um plugin a mais").
3. **Rotina por pessoa fora da F1** (vai para a F2 com o V14/V-bg): recomendado, mantém o
   `workflow` intocado agora.
