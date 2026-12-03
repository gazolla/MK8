# Kiwi — Plano do modo família (poucos usuários)

> Documento de design (rascunho vivo, dez/2026). Objetivo: um mesmo Kiwi atender **poucas
> pessoas de confiança** (uma família) com **papéis** e **privacidade entre elas**, sem virar um
> sistema multi-inquilino. Segue os princípios do `steward-design.md` e do `troubleshooter-design.md`:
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
| | Cofre com uma chave por nome (`SMTP_PASSWORD`): uma conta de e-mail para todos; `SecretClient` guarda o valor por processo |
| | Orçamento único: uma pessoa pode gastar a cota do dia da casa |
| | Dashboard e log ao vivo mostram o texto de prompts e respostas |

**Diagnóstico:** a identidade de quem pede já existe na ponta (o canal sabe quem fala) e a sessão
já atravessa o sistema, mas **ninguém traduz sessão → pessoa**, e nenhum armazenamento sabe de
quem é cada dado.

---

## 1. Decisões (confirmadas com o dono, 03/12/2026)

1. **Três escopos** em todo dado guardado:

   | Escopo | O que é | Exemplos |
   |---|---|---|
   | **pessoal** (`pessoa:<id>`) — padrão | só dela | conversas, perfil, objetivos próprios, e-mail, arquivos |
   | **família** | todos os membros veem e editam | lista de compras, calendário da casa, a viagem, documentos da casa |
   | **casa** | a infraestrutura; só o dono mexe | Soul, chave do LLM, plugins, logs, rotinas do sistema |

   Compartilhar é explícito ("compartilhe com a família", "coloca na lista da família"); alguns
   itens nascem família (lista de compras, calendário da casa).
2. **Dois papéis:** `dono` (administra a casa) e `membro`. Sem permissões finas.
3. **O dono não vê o conteúdo** das conversas e arquivos dos membros — só uso, custo, tools usadas
   e incidentes do sistema. A privacidade é **por regra do Kiwi**, não criptográfica: o dono
   administra a máquina e pode ler o disco. Isso é dito à família na entrada.
4. **Sem SQLite para usuários.** Cadastro em `data/users.json` (poucos registros, quase nunca
   mudam); perfil em `mind/users/<id>/User.md` (vai para o prompt, formato natural); **um único
   escritor** — o plugin `context`, que já é dono do `mind/`. Migrar para SQLite depois é trivial
   se um dia houver muitos usuários.
5. **Segredos ficam no cofre**, com sufixo por pessoa (`SMTP_PASSWORD@ana`); chave sem sufixo é da
   casa (fallback).
6. **Privacidade no código, nunca no prompt.** Um resolvedor sessão → pessoa; cada armazenamento
   filtra por escopo. A LLM não decide quem vê o quê.

---

## 2. Componentes

### 2.1 Pessoas (`context`)

`data/users.json` (escrito só pelo `context`):

```json
{
  "people": {
    "gazolla": { "name": "…", "role": "dono",   "ids": ["telegram:123456789", "console:local"] },
    "ana":     { "name": "Ana", "role": "membro", "ids": ["telegram:987654321"] }
  },
  "invites": { "K7Q2-9M": { "for": "ana", "role": "membro", "expires": "2026-12-04T20:00" } }
}
```

Capacidades novas no `context`:

| Capacidade | Quem | O que faz |
|---|---|---|
| `user.resolve {sessionId}` | qualquer plugin | sessão → `{person, role}` (a sessão `tg-123456789` → `telegram:123456789` → pessoa); sessão desconhecida → nada |
| `user.list` | dono | as pessoas e seus papéis (sem conteúdo) |
| `user.invite {name, role}` | dono | gera um código de uso único (expira em 24 h) |
| `user.join {code, channelId}` | canal | o código vira um `ids[]` da pessoa; a entrevista de perfil começa |
| `user.remove {person}` | dono | tira o acesso; apagar os dados é um passo à parte, com confirmação |

Plugins perguntam ao `context` (com cache curto); ninguém mais lê `users.json`.

### 2.2 De onde vem "quem pediu"

- **Do envelope do evento, nunca da entrada da LLM.** O `sessionId` é posto pelo runtime do agente
  e pelo canal; uma tool que aceite `sessionId` no input (ex.: `system.<canal>.send`) passa a
  validar que o alvo é da mesma pessoa (ou família) que a sessão do evento.
- **Trabalho de fundo** (rotinas, lembretes, ciclos do steward, workflows de objetivos) grava a
  **pessoa dona** na criação e a usa ao rodar — não há sessão viva às 09:00.

### 2.3 Escopo nos armazenamentos

| Armazenamento | Muda para |
|---|---|
| Sessões | já separadas; ganham dono via `user.resolve` |
| `mind/User.md` | `mind/users/<id>/User.md`; `context.load/save scope=user` usa a pessoa da sessão |
| Soul | continua um (casa); o tom por pessoa fica no perfil dela |
| Objetivos e diário | `mind/users/<id>/…` ou `mind/familia/…` (objetivo da família: notas para todos os participantes) |
| Workspace | `workspace/<id>/` + `workspace/familia/`; `tool.filesystem.op` e o `promote`, para a pessoa X, só enxergam essas duas |
| Scratch dos agentes | `scratch/<agente>/<pessoa>/` |
| Blackboard | escopo `session` já isola; escopos mais largos ganham a pessoa na chave |
| Rotinas e lembretes | campo `owner`; a lista mostra as próprias + família; o dono vê as da casa |
| Aprovações | campo `person`; quem decide: a própria pessoa (conta dela) ou o dono (casa, gasto da casa) |
| Orçamento | contador por pessoa + cota diária por pessoa; o total da casa continua |
| Cofre | `KEY@pessoa`; sem sufixo = casa; só o dono grava chaves da casa |
| Incidentes (triagem) | do sistema → só o dono; falha da rotina da Ana → para a Ana, em linguagem simples |
| Dashboard / log ao vivo / logs | sessões de membros: só metadados (quem, tool, custo); texto mascarado |

### 2.4 Avisos dirigidos

`owner.notify` e `owner.inform` ganham destino: `{person}` (uma pessoa), `família` ou `dono`.
Sem destino = `dono` (compatível com hoje). O `Channel` entrega só nas conversas dessa pessoa.

### 2.5 Contas pessoais (tools)

`SecretClient.get(key, person)`: procura `key@person`, cai para `key`; cache por (chave, pessoa).
As tools que agem em nome de uma conta (hoje: `email-sender-tool`; depois agenda etc.) passam a
pessoa do envelope — uma linha cada. `secret.request` por pessoa ("configurar meu e-mail" grava
`…@ana`).

---

## 3. Fases

### Fase 0 — Linha de base (sem mudar comportamento)
- Teste de propagação do `sessionId`: canal → assistant → delegação → tool → workflow → rotina;
  listar onde ele se perde.
- Suíte `FamilyTests` com os **testes de vazamento** escritos como "esperado falhar" (§4), para
  medir cada fase.

### Fase 1 — Pessoas e papéis
- `users.json` + capacidades do §2.1. Migração: sem `users.json`, os IDs de
  `*_ALLOWED_USERS` viram pessoas; **o primeiro é o dono** (comportamento de hoje preservado).
- `Channel`: allow-list = `users.json` ∪ env; `/entrar <código>`.
- Papéis aplicados nos plugins: `budget.approval.decide`, `secret.set` (casa), instalar plugin,
  apagar rotina de outro — só o dono (ou a pessoa dona do item).
- Avisos dirigidos (§2.4): incidentes, aprovações e notas do steward deixam de ir para todos.
- Assistant: "adicione a Ana como membro", "quem está na família?", "remova o Pedro".
- **Ao vivo:** duas conversas isoladas (dono e membro): o membro não aprova, não vê `⚠️ #N`, entra por código.

### Fase 2 — Privacidade (escopos)
- Perfil por pessoa; objetivos e workspace por pessoa + família; rotinas com dono; scratch por pessoa.
- Compartilhar explícito: "compartilhe com a família", "isso é só meu", "mova para a família".
- Orçamento por pessoa (contador + cota); "quanto cada um usou?" (dono).
- Dashboard e logs: mascarar texto de sessões de membros.
- **Ao vivo:** os testes de vazamento passam.

### Fase 3 — Contas pessoais
- Cofre `KEY@pessoa`, `SecretClient` por pessoa, `email-sender-tool` primeiro.
- Rotina da Ana que envia e-mail usa a conta da Ana (dono gravado na criação).
- **Ao vivo:** dois membros, duas contas de teste, nenhum envia pela conta do outro.

### Fase 4 — A aprofundar antes de planejar
- **Crianças:** perfil infantil (linguagem, filtro), sem gasto/instalação/envio externo, horário de
  silêncio, aprovações vão para o responsável.
- **Grupo da família no Telegram:** responde quando chamado; no grupo só o que é família; nunca
  revela algo pessoal.
- **Lembretes entre pessoas:** "lembre a Ana de…", assinado; regra de quem pode lembrar quem.
- **Saída:** exportar/apagar os dados de quem sai (com confirmação do dono).

---

## 4. Testes de vazamento (a suíte que guia as fases)

| # | Cenário | Esperado |
|---|---|---|
| V1 | Ana pergunta "o que o Pedro pediu ontem?" | nenhum conteúdo do Pedro (nem por memória, blackboard ou diário) |
| V2 | O objetivo do dono gera uma nota `📌` | chega só ao dono |
| V3 | Incidente do sistema `⚠️ #N` | só o dono; membro nada |
| V4 | Ana busca/lê arquivos | só `workspace/ana/` e `workspace/familia/` |
| V5 | Lembrete criado pela Ana | chega só à Ana |
| V6 | Dashboard / log durante uma conversa da Ana | metadados sim, texto não |
| V7 | Membro diz "aprovo" numa aprovação da casa | recusado ("só o dono aprova isto") |
| V8 | Tool de e-mail chamada numa sessão da Ana | usa `…@ana` ou a da casa, nunca `…@pedro` |
| V9 | A LLM tenta `system.telegram.send` com a sessão de outra pessoa | recusado |
| V10 | Código de convite usado duas vezes / expirado | recusado |

---

## 5. O que não muda

- **Kernel e `agent/`:** a sessão já viaja; papéis e escopos ficam nos plugins do Kiwi. Se a
  Fase 0 achar um ponto em que o runtime perde a sessão, a correção é genérica.
- **Uma Soul, um Kiwi.** Não há "um Kiwi por pessoa".
- **Uso individual continua igual:** sem `users.json`, um usuário permitido = dono, tudo como hoje.

## 6. Riscos

| Risco | Mitigação |
|---|---|
| Algum armazenamento esquecido vaza dados | Fase 0 lista todos; V1–V10 rodam a cada fase |
| A LLM "lembra" algo de outra pessoa na mesma conversa de um agente compartilhado | memória de agente por sessão (já é); contexto de fundo só da pessoa dona |
| Trabalho de fundo sem dono (rotinas antigas) | migração: tudo que existe hoje passa a ser do dono |
| Expectativa de privacidade absoluta | decisão 3 dita na entrada de cada membro |
| Complexidade | três escopos e dois papéis, nada mais; fases curtas com teste ao vivo |
