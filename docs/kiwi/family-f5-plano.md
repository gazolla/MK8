# F5 — contas por pessoa e onboarding: plano

Status: **implementado** (15/12/2026, aprovado no mesmo dia com as 5 recomendações). Resultado: `docs/kiwi/family-design.md` §13. Segue na branch `feat/family-f1`.
Escopo do §7: contas e onboarding (antiga Fase 3); Gmail por pessoa; agenda pessoal e da família
(`google-calendar`); escola e vencimentos (só lembra, nunca paga); `SecretClient.get(key, sessão)`
no template; V16, V18–V21.

## 1. Os mesmos princípios

1. **O cofre não sabe o que é família.** Ele lê só o carimbo `principal` da F2 (`id`, `primary`,
   `guarded`, `home`) e os manifestos. Sem o plugin `family` não há carimbo, e o cofre faz o mesmo
   que hoje.
2. **O sufixo é posto pelo cofre, nunca pela LLM nem pela tool** (decisão 6). Um `@` no nome da
   chave é recusado em `get`, `has`, `set` e `request`.
3. **O `primary` guarda a chave sem sufixo**, como o workspace dele continua em `workspace/` (F2).
   Assim, um Kiwi de uma pessoa só não muda (V0), e o `gmail-watch`, que roda sem sessão, continua
   lendo a conta do dono.
4. Kernel e `agent/` ficam intocados. O `AccessInterceptor` também não muda.

## 2. O caminho de uma chave

```
Ana: "manda um e-mail…" ─► assistant ─► tool.email.send (sessão tg-987…)
   EmailSenderTool: SecretClient.get("EMAIL_SMTP_PASSWORD", event.sessionId())
      ─► KernelClient.invoke(secret.get, sessão)  ─► AccessInterceptor carimba principal=ana
      ─► vault: quem declarou a chave? email-sender-tool, account ["pessoal"]
               → EMAIL_SMTP_PASSWORD@ana  (o primary: EMAIL_SMTP_PASSWORD)
               → não existe: erro "conta não conectada" → o assistente pede pelo secret.request
```

## 3. Componentes

### 3.1 Manifesto: `account` por chave
- `secrets[].account`: `["pessoal"]`, `["casa"]` (o padrão, que é o de hoje) ou `["pessoal", "casa"]`
  (a da pessoa; se ela não tiver, a da casa).
  - **Desvio do §2.6:** o desenho punha `account` em `onboarding`, por plugin. Por chave é mais
    simples e mais exato: o calendário tem o cliente OAuth da casa e o token de cada pessoa no
    mesmo plugin.
  - `"espaco"` (conta de um time, `KEY@vendas`) fica para quando um time pedir (YAGNI).
- `secrets[].help`: como conseguir a chave. O cofre acrescenta esse texto ao pedido
  (`secret.request`), sem código no plugin.

### 3.2 Cofre (`vault` 1.3.0)
O cofre lê os `plugin.json` de `system/*` e `tools/*` e recarrega quando um deles muda.

| Capacidade | Muda |
|---|---|
| `secret.get {key}` | resolve a conta pelo carimbo e pela lista `account`. **Só lê quem declarou a chave**: a origem `<plugin>` ou `<plugin>.client-*` precisa ter a chave em `secrets` (V21a) |
| `secret.has {key}` | a mesma resolução |
| `secret.set {key, value}` | sai de `guarded`. Chave pessoal: grava `KEY@<pessoa>` (o primary grava `KEY`). Chave da casa: só quem tem `guarded`, ou quem chama sem sessão, como hoje |
| `secret.request {key, prompt}` | sai de `guarded`, com a mesma regra; junta o `help` ao pedido |
| `secret.connections {}` (nova, para a LLM) | "minhas conexões": cada plugin com chave pessoal e se a pessoa já está conectada nele. Nunca mostra valores (V19) |
| `secret.forget {plugin}` (nova) | "desconectar meu e-mail": apaga as chaves pessoais **dela** nesse plugin. O assistente confirma antes |

Sem carimbo (sem o `family`, ou um plugin chamando sem sessão), tudo funciona como hoje.

### 3.3 `SecretClient` (template da plataforma e cópia na t-kiwi)
- Nova sobrecarga: `get(key, sessionId)` chama `KernelClient.invoke(…, sessionId)`, que existe
  desde a F2. O `get(key)` atual não muda.
- Continua sem cache: o comentário do helper explica por quê, e o TTL do §2.6 cai.

### 3.4 Tools com conta pessoal
- **`email-sender-tool` 1.2.0 e `gmail` 1.1.0:** `account ["pessoal"]`, `help` com o caminho da
  senha de app do Google, e passam a sessão ao `SecretClient`.
  - O `gmail-watch` continua vigiando a caixa do `primary`. Vigiar a caixa de cada pessoa
    (uma conexão IDLE por pessoa e aviso só para ela) fica para depois (decisão 2).
- **`google-calendar` 1.1.0:** o plugin vem de `projects/Kiwi/system/google-calendar` para a
  t-kiwi e o `GoogleCalendarTests` passa a apontar para lá.
  - `GOOGLE_OAUTH_CLIENT_ID` e `GOOGLE_OAUTH_CLIENT_SECRET` ficam `["casa"]`: um cliente Google
    da casa.
  - `GOOGLE_CALENDAR_REFRESH_TOKEN` passa a `["pessoal"]`; o login grava o token com a sessão de
    quem entrou.
  - A agenda que cada um vê é a do token dele (V16: a Ana nunca chega à agenda do Pedro).
  - A "agenda da família" é um calendário Google compartilhado entre eles, sem código novo.
  - Lembretes e a agenda da manhã continuam só para o `primary`, como o `gmail-watch` (decisão 2).

### 3.5 Instalador (`plugin-installer` 1.4.0)
- Recusa o pacote que declara uma chave com `account` diferente da declarada por um plugin já
  instalado (V21b).
- O `InstallerTests` passa a conferir isso em todos os `plugin.json` do repositório.

### 3.6 Assistente (`mind.md`)
- **Regra 8:** sem conta conectada, oferecer a conexão, em vez de falhar.
- "Minhas conexões" usa `secret.connections`; "desconectar" usa `secret.forget`, com
  confirmação.
- **Escola e vencimentos:** são rotinas que o assistente salva a pedido, com a sessão de quem
  pediu (F2). Ele só lembra e nunca paga nem abre link de pagamento.

## 4. Testes
- **`FamilyTests`:** V16, V18, V19, V20 e V21 deixam de ser pendentes. A suíte fica sem pendentes.
- **`VaultTests` (novo):**
  - resolução pelo carimbo;
  - o `primary` usa a chave sem sufixo;
  - recusa de `@`;
  - quem não declarou a chave não lê;
  - chave da casa só com `guarded`;
  - `help` no pedido;
  - `connections` e `forget`;
  - sem carimbo, tudo como hoje.
- `InstallerTests` (conflito de `account`) e `GoogleCalendarTests` (o token por pessoa).
- Todas as suítes atuais passam sem alteração, e V0 também.
- Smoke com a receita publicada no lugar e backup completo da t-kiwi antes (regra do incidente da
  F4).

## 5. Versões
- MK8 (template): `SecretClient`.
- Versões ainda não publicadas acumulam (não sobem de novo): `vault` 1.3.0, `email-sender-tool`
  1.2.0, `gmail` 1.1.0, `plugin-installer` 1.4.0, assistant 1.2.0. Sobem: `gmail-watch` 1.1.0 e
  `google-calendar` 1.1.0.
- `recipes/kiwi.json` 1.1.0 e `recipes/family.json` 1.0.0 (também não publicadas) passam a incluir
  `google-calendar@1.1.0` e `gmail-watch@1.1.0`.
- Nada é publicado antes do merge final.

## 6. Decisões para o dono

1. **`account` por chave no manifesto**, em vez de por plugin (§3.1). *Recomendo: sim.*
2. **`gmail-watch` e os lembretes da agenda continuam só para o `primary`**; avisos por pessoa
   ficam para uma fase seguinte. *Recomendo: sim*, porque F5 já é grande e as tools por pessoa
   bastam para "Gmail por pessoa".
3. **`google-calendar` entra agora.** O Google em modo *Testing* exige que você cadastre cada
   pessoa como usuário de teste no seu projeto do Google Cloud, e o login dura 7 dias até a
   verificação do app. O código não depende disso. *Recomendo: sim*, com o limite anotado.
4. **Sem `onboarding.check`** (`tool.email.check`) nesta fase: o erro do primeiro envio já diz se
   a senha está errada. *Recomendo: deixar para depois.*
5. **`connections` não entra no `context.status`.** O assistente chama `secret.connections` quando
   precisa, e o `context` não passa a depender do cofre. *Recomendo: sim.*
