# F2 — dados por espaço: plano

Status: **implementado** (15/12/2026; aprovado em 14/12), na branch `feat/family-f1`. Resultado:
`docs/kiwi/family-design.md` §10.
Fecha V11–V15, V17, V23, o V-bg e a parte de rotinas do V7. O V16 (agenda do Pedro) depende de
contas por pessoa e passa para a F5.

## 1. Os mesmos princípios da F1

1. **Todo plugin é reutilizável sozinho.** Sem o plugin `family`, nada muda (V0): mesmos arquivos,
   nos mesmos lugares.
2. **A base não sabe o que é família.** Ela conhece dois conceitos genéricos: o *principal* (quem
   chama) e a *área* (uma partição de dados com nome). Pessoa, espaço, admin e recado continuam
   só no `family`.
3. **Componentes conversam só pelo barramento.**
4. **Uma regra, um lugar (DRY).** Isso vale para "quem é esta sessão" e para "onde mora o arquivo
   desta área".
5. **Kernel intocado.** Só o `AccessInterceptor`, que já é nosso, ganha uma responsabilidade.

## 2. A peça central: o kernel diz ao provedor quem chama

Hoje (F1), três componentes resolvem "sessão → principal", cada um com a sua cópia da regra: o
interceptor, o `Channel.java` e o `context`. Ferramentas sob demanda, que sobem e descem, nem
conseguem ouvir a política. Na F2, quase todo plugin que guarda dados precisa dessa resposta.

**Proposta:** o `AccessInterceptor`, que já tem a política em memória, **carimba** cada
`capability.invoke` que traz uma sessão conhecida com um campo genérico:

```json
{"name": "tool.filesystem.op", "input": {...},
 "principal": {"id": "ana", "name": "Ana", "guarded": false, "home": "ana", "areas": ["ana", "familia"]}}
```

- **Sem política, não há carimbo:** o provedor faz o que faz hoje.
- **Carimbo forjado é descartado:** um `principal` que venha do chamador é apagado sempre. Só o
  kernel escreve esse campo, como um cabeçalho de identidade num service mesh.
- **O provedor não pergunta nada a ninguém.** Ele lê o próprio pedido, sem guardar política, sem
  cache e sem saber quem publica a política. Uma ferramenta sob demanda funciona igual.
- **A regra fica num lugar só (DRY).** O `context` deixa de buscar a política. O `send` do canal
  passa a usar o carimbo. O canal só mantém a política para o que não é chamada: quem entra e para
  quem vão os avisos.
- **Como o carimbo é feito:** o `KernelEvent` é imutável. O interceptor consome o pedido e
  devolve ao barramento uma cópia com o carimbo (mesmo id, correlação, origem e sessão). Na
  segunda passagem, o carimbo já está certo e o pedido segue. A verificar no passo 1: o dashboard
  (observador) não pode contar o pedido duas vezes.

Um segundo campo genérico na política, **`revokedSessions`**, lista as sessões que não podem
mais agir em nada (de uma pessoa removida). O interceptor recusa qualquer pedido delas, não só os
`guarded`. Isso fecha o V7 para rotinas e trabalho de fundo, sem o workflow saber de pessoas.

## 3. Áreas: onde mora cada dado

O `family` traduz espaços em áreas: a área pessoal tem o id da pessoa, a compartilhada tem o nome
do espaço. A base só vê `home` e `areas` no carimbo.

| Dado | Sem carimbo (hoje, V0) e o `primary` | Outra área |
|---|---|---|
| Workspace | `workspace/` | `areas/<área>/` (ao lado de `workspace/`, nunca dentro) |
| Scratch dos agentes | `scratch/<agente>/` | `scratch/<agente>/@<área>/` |
| Objetivos, resumos, diário | `mind/` | `mind/areas/<área>/` |
| Busca no diário (`memory.db`) | um índice | o mesmo índice, cada entrada com a sua área; a busca filtra pelas `areas` do carimbo |
| Perfil (F1) | `mind/User.md` | `mind/users/<id>/User.md` |

Duas regras de endereço, iguais em toda ferramenta de arquivo:

- **Caminho relativo é da sua `home`.**
- **`<área>:caminho`** endereça outra área sua (`familia:compras.md`). Uma área fora das suas é
  recusada (V12, V13).

Não há "espaço ativo" (`space.use`) nesta fase: o prefixo explícito resolve o "compartilhe com a
família" sem guardar estado por conversa (KISS). Entra depois, se o uso pedir.

## 4. Componentes

### 4.1 `AccessInterceptor` (plataforma)

O carimbo `principal`, o descarte do forjado e `revokedSessions`. Testado em `AccessTests`.

### 4.2 `family`

A política ganha, por principal, `home` e `areas` (a pessoal e os espaços dela), e
`revokedSessions` com as sessões de quem foi removido. Convites, por último:
- `person.invite` (`guarded`) gera um código de uso único, com prazo (V17);
- o canal repassa `/entrar <código>` como `channel.join` (§4.4);
- o `family` valida, cadastra a conta e publica a política nova.

### 4.3 `Workspace.java` (helper do template) e as ferramentas de arquivo

Duas funções genéricas, sem domínio:
- `Workspace.resolve(payload, caminho)` → o arquivo, já com as regras do §3;
- `Workspace.roots(payload)` → as raízes visíveis (para `ls` e busca).

Sem carimbo, devolvem `ROOT`, como hoje. Cada ferramenta que lê ou grava no workspace troca
`ROOT.resolve(...)` por `Workspace.resolve(payload, ...)`:
- `tool-filesystem` (com o `promote` e o scratch por área);
- `tool-render`, `tool-compute`, `tool-browser`, `tool-audio`, `email-sender-tool` e `gmail`
  (anexos e saídas).

É uma linha por ponto de acesso, e a regra mora num lugar só. Numa área que não é a `home`, a
`version` passa a ser **obrigatória** no `write`, para que duas pessoas editando a mesma lista
nunca percam mudanças.

### 4.4 Canais (`Channel.java`)

- **`owner.notify {to}`** aceita também o nome de uma área: entrega a quem tem essa área. A área
  pessoal tem o id da pessoa, então o `to` da F1 continua igual.
- **Entrega de arquivos** a partir de `areas/` (além de `workspace/`), só na conversa da sessão que
  os produziu, como hoje.
- **`/entrar <código>`** de uma conta ainda não permitida vira `channel.join {channel, account,
  code}`. Sem quem escute, o canal responde como hoje ("acesso negado").
- **`send`** lê o carimbo em vez de resolver a sessão sozinho.

### 4.5 `context`

- Lê o carimbo. Sai da F1 a busca da política e o `ThreadLocal` da sessão: o `context` fica menor.
- Objetivos, resumos e diário por área (§3).
- A coluna `area` no `memory.db`: as entradas antigas ficam sem área, ou seja, do `primary`.
- A nota de um objetivo (📌) vai com `to` = a área do objetivo.
- Fecha V11 e V23.

### 4.6 `workflow`

- **A rotina guarda a sessão de quem a criou** e roda com ela. O carimbo, as áreas e o `guarded`
  valem sozinhos, e sai o `"guarded"` das rotinas que a F1 pôs como trava provisória.
- Os avisos da rotina vão com `to` = o principal do carimbo do `routine.save`.
- Rotina de pessoa removida é recusada pelo `revokedSessions` (V7).
- Fecha V14 e V-bg.

### 4.7 `budget`

O contador e a cota passam a ser por principal (o `id` do carimbo no `budget.authorize`). O total
da casa continua. Sem carimbo, contador único, como hoje.

### 4.8 `dashboard`

Com uma política, o texto (prompts, respostas, entradas) aparece só nas sessões do `primary`. Das
outras sessões aparecem só metadados: quem, ferramenta e custo (V15).

### 4.9 Não mudam

`budget`, `vault` e o installer, além do §4.7. Os agentes e o `agent/`. O blackboard: os agentes
usam o escopo `session`, que já isola; o V11 confere isso. O `Kernel.java`.

### 4.10 `assistant`

Texto do `mind.md` §6: "familia:" para compartilhar; o que é de cada um fica com cada um.

## 5. Passos evolutivos (cada um testado antes do próximo)

1. Interceptor: carimbo, descarte do forjado, `revokedSessions`. `AccessTests` e a verificação
   do dashboard.
2. `family`: `home`, `areas`, `revokedSessions`. Canais e `context` passam a ler o carimbo (DRY,
   menos código).
3. `context` por área, com o `memory.db` → V11, V23.
4. `Workspace.java` e `tool-filesystem` → V12, V13; depois as outras ferramentas de arquivo.
5. `workflow`: rotinas com sessão → V14, V-bg, V7.
6. `budget` por principal; `dashboard` → V15.
7. Convites: `person.invite`, `/entrar`, `channel.join` → V17.
8. `assistant`; `FamilyTests` V11–V17 e V23 viram testes normais; todas as suítes e o Smoke.

## 6. Riscos

- **Reemitir o pedido no kernel:** o pedido carimbado passa de novo por Security e Access. Precisa
  provar que a correlação, a resposta ao chamador e o idempotency continuam iguais (passo 1, com
  teste no `KernelTests`).
- **`Workspace.java` é helper do template:** um Kiwi já criado não recebe a versão nova sozinho (o
  `New.java` só copia na criação). Ele vai junto com a plataforma 1.0.3 e a receita, na publicação
  final. Como um Kiwi existente o recebe precisa ficar decidido antes de publicar: o mesmo ponto
  aberto da F1.
- **Dados antigos:** nada é movido. O `primary` continua com `workspace/` e `mind/`; as áreas
  novas nascem vazias.

## 7. Decisões para o dono

1. **O carimbo `principal` no kernel** (recomendado), em vez de cada plugin resolver a sessão
   sozinho.
2. **`areas/<área>/` ao lado de `workspace/`**, com o `primary` em `workspace/` (V0 intacto).
3. **Sem "espaço ativo" agora**: `familia:` explícito.
4. **V16 para a F5.**
