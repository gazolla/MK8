# F3 — grupo com todos e o Kiwi: plano

Status: **implementado** (15/12/2026, aprovado no mesmo dia). Resultado: `docs/kiwi/family-design.md` §11. Segue na branch `feat/family-f1`.
Fecha o V22 (nada pessoal no grupo). Publica nada: tudo vai junto no merge final.

## 1. Onde estamos

Hoje um grupo é **uma sessão só** para todos (`tg--100123`). Com a F2, o kernel carimba essa sessão
com `{}` (ninguém): no grupo o Kiwi não vê arquivo, objetivo nem perfil de ninguém, e nada protegido
passa. É seguro, mas inútil: ele não sabe quem fala, mistura o fio de uma pessoa com o de outra e
não tem onde guardar o que é do grupo ("põe leite na lista").

A F3 faz o grupo funcionar **sem abrir nada pessoal**: cada pessoa tem a sua sessão no grupo, e
nessa sessão ela só alcança a área do espaço ligado ao grupo.

## 2. Os mesmos princípios

1. **Todo plugin é reutilizável sozinho.** Sem uma política de acesso (sem o `family`), o grupo é
   exatamente como hoje: uma sessão, as mesmas respostas (V0).
2. **A base não sabe o que é família.** O kernel e os canais conhecem só *conversa compartilhada*
   ligada a uma *área*. Espaço, admin e convite continuam só no `family`.
3. **Quem chama vem do carimbo**, como na F2. Nenhum plugin resolve sessão de grupo.

## 3. A peça central: a sessão de uma pessoa num grupo

Forma já reservada desde a F1: `<prefixo>-<grupo>:<usuário>`, por exemplo `tg--100123:77` (e
`tg--100123:77-ab12cd` depois de um `/reset` dela no grupo).

A política ganha uma lista `groups`:

```json
"groups": [{"session": "tg--100123", "area": "familia"}]
```

O `AccessInterceptor`, para uma sessão `<grupo>:<usuário>`:

1. acha o grupo pela parte antes do `:`; grupo não ligado → carimbo `{}` (como hoje);
2. acha a pessoa pela sessão privada dela, `<prefixo>-<usuário>` (o mesmo `covers` de sempre);
   ninguém, ou sessão revogada → `{}` / recusa;
3. a pessoa precisa ser membro da área do grupo; senão → `{}`;
4. carimba a pessoa **reduzida ao grupo**: `home` = `areas` = só a área do grupo,
   `guarded: false`, `notices: false` e `shared: true`.

O resto sai de graça da F2: arquivos, objetivos, diário, busca e rotinas criados no grupo vão para a
área do grupo; a área pessoal dela não está em `areas`, então nada pessoal é alcançável; o orçamento
conta para ela; o dashboard mostra só metadados.

## 4. Componentes

### 4.1 `AccessInterceptor`
Os passos do §3, mais `revokedSessions` valendo também para as sessões de grupo da pessoa removida.

### 4.2 `family`
- Registro: `groups: {"telegram:-100123": "familia"}`; a política publica `groups` com a sessão.
- Ligar um grupo: no grupo, `/espaco familia` (`/espaco` sozinho mostra a ligação; `/espaco -`
  desliga). O canal só repassa, como no `/entrar`: evento `channel.link {account, conversation,
  space}`. O `family` aceita se quem pediu é admin **e** membro do espaço, confirma no privado de
  quem pediu ("o grupo agora é do espaço familia"; avisos nunca vão a um grupo) e publica a nova
  política.
- Pessoa removida: suas sessões de grupo ficam revogadas junto com as privadas (§4.1).

### 4.3 Canais (`Channel.java` e os plugins)
- **Com uma política ouvida**, um grupo abre uma sessão por pessoa (`session(conversa, usuário)`);
  sem política, uma sessão por grupo, como hoje (V0).
- A resposta volta ao grupo (a sessão aponta para a conversa do grupo) e, no Telegram, como
  resposta à mensagem de quem perguntou, para ficar claro a quem é.
- **Responde quando chamado**: no grupo, só mensagens que mencionam o bot (`@kiwi_bot`), respondem a
  uma mensagem dele, ou são comandos. A menção sai do texto. O Discord já faz assim
  (`guildMentions`); o Telegram passa a fazer explicitamente (hoje depende do privacy mode do bot).
- `/reset` no grupo reinicia só a sessão de quem pediu. `/espaco` → `channel.link`.
- Segredos e `/entrar` continuam só no privado (já é assim).

### 4.4 `context`
Com `shared: true` no carimbo: o perfil não é lido nem gravado (o status não traz `userProfile`;
"muda minhas preferências" → "isso é no privado"). Objetivos e diário são os da área do grupo (já é
assim pela F2).

### 4.5 `assistant` (`mind.md` §6)
No grupo: só o que é do espaço; nunca falar de uma pessoa para outra; algo pessoal ("meus exames",
"o que a Ana pediu ontem") → "isso é pessoal, me chama no privado"; nada protegido (aprovar, chaves,
instalar) — "isso o admin faz no privado"; respostas curtas, endereçadas a quem chamou.

### 4.6 Não mudam
Kernel (`Kernel.java`), `agent/`, `workflow`, `budget`, `vault`, installer, ferramentas de arquivo e
dashboard: todos já seguem o carimbo.

## 5. Passos evolutivos (cada um testado antes do próximo)

1. Interceptor: `groups`, carimbo de grupo, revogação → `AccessTests`.
2. `family`: registro `groups`, `channel.link`, política → `FamilyTests`.
3. Canais: sessão por pessoa no grupo (só com política), resposta ao grupo, "só quando chamado",
   `/reset` e `/espaco` → `ChannelTests`, `TelegramTests`, `DiscordTests`, `FamilyTests`.
4. `context` com `shared` → `ContextTests`, `FamilyTests`.
5. `assistant` (`mind.md`); V22 vira teste normal: no grupo da família, a Ana pede um arquivo e o
   objetivo pessoal do Pedro, e o próprio diário dela → nada; "põe leite na lista" vai para
   `areas/familia/`; um aviso do grupo não vai para o grupo.
6. Todas as suítes, Smoke (Kiwi parado), docs (`family-design.md` §11, PLUGIN_MANUAL: `groups`,
   `shared`, `channel.link`), backup dos plugins, commit na `feat/family-f1`. Push só com o "sim".

## 6. Riscos

- **Privacy mode do Telegram:** com ele ligado (padrão), o bot só recebe menções, respostas e
  comandos — exatamente o que a F3 quer. Desligado, a regra "só quando chamado" no código garante o
  mesmo comportamento.
- **Grupo com quem não é da casa:** essa pessoa tem carimbo `{}` (nada), e o Kiwi não responde a ela
  com nada da área. Nada vaza, mas ela pode chamar o Kiwi; o canal responde só a quem a política
  conhece (as demais mensagens são ignoradas, como hoje para quem não está liberado).
- **Histórico antigo do grupo** (a sessão única de hoje) fica como está; as sessões novas nascem
  vazias.

## 7. Decisões para o dono

1. **Uma sessão por pessoa no grupo só quando há política** (recomendado): sem o `family`, o grupo
   continua igual (V0).
2. **No grupo, nada protegido** (recomendado): aprovar, chaves, instalar e gerenciar pessoas só no
   privado, mesmo para o admin. A exceção é o `/espaco`, que é feito no grupo por um admin.
3. **Ligar o grupo pelo `/espaco <espaço>` no próprio grupo** (recomendado), em vez de o admin
   copiar o id do grupo numa conversa privada.
4. **Responder só quando chamado** (menção, resposta ao bot ou comando), também com o privacy mode
   desligado (recomendado).
