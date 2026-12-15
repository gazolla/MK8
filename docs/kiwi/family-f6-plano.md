# F6 — onda 2 da família: plano

Status: **implementado** (15/12/2026), com as 5 recomendações aprovadas; resultado e desvios em
`family-design.md` §14. Segue na branch `feat/family-f1`.
Escopo do §7:
- **`family-care`:** remédios com confirmação e escalonamento, rodízio de tarefas com placar e
  datas importantes.
- **`family-decide`:** amigo secreto no privado, decisão em família por enquete privada com
  síntese e votação rápida.

## 1. Os mesmos princípios

1. **Dois plugins novos, desacoplados do `family`.** Nenhum dos dois sabe o que é família; os dois
   usam só contratos que já existem:
   - o carimbo `principal` (F2), para saber quem pede;
   - `person.list` (F1), para saber quem a pessoa pode alcançar e quais são os espaços dela;
   - `owner.notify {to, ack}` → `notice.ack` (F4), para avisar e receber o 👍 Visto.

   Sem o `family`, o `family-care` serve a quem usa o Kiwi sozinho: os lembretes de remédio, as
   tarefas e as datas vão para o dono. O `family-decide` sem pessoas responde que precisa delas.
2. **Kernel, `agent/`, `AccessInterceptor` e o plugin `family` ficam intocados.**
3. **O plugin guarda e lembra; o assistente conversa.** A síntese de uma enquete é texto do
   assistente sobre respostas anônimas; o plugin não chama LLM.

## 2. O que já existe e é reaproveitado

| Precisa | Já existe |
|---|---|
| Saber quem pede | o carimbo `principal` (o `id`; num grupo, a pessoa reduzida ao espaço) |
| Saber quem a pessoa alcança | `person.list` com a regra `canNotify`: o admin vê todos; um membro vê quem divide um espaço com ele |
| Avisar uma pessoa ou um espaço | `owner.notify {to: <pessoa ou espaço>}`; o canal entrega nas conversas dos membros |
| Receber o "tomei" ou "feito" | `owner.notify {ack: id}`: botão 👍 Visto no Telegram e `/visto <id>` nos outros canais → `notice.ack {id}`. O `family` ignora ids que não são dele |
| Rodar no horário | um relógio de 1 minuto dentro do plugin, como no `google-calendar` (rotinas do workflow não confirmam nem escalonam) |

## 3. `family-care` (novo, `system/family-care`, 1.0.0)

Os dados ficam em `data/family-care.json`, com o lock e a escrita atômica do `Workspace`. Cada
item guarda quem o criou e para quem é. A pessoa lista e mexe só nos itens dela e nos dos espaços
dela.

### 3.1 Remédios
- **`care.med.add {what, times[], days?, to?, escalate?: {to, after}}`**
  - `what`: "Losartana 50 mg (vó)".
  - `times`: `["08:00", "20:00"]`.
  - `days`: todos, por padrão.
  - `to`: ela mesma, por padrão; pode ser uma pessoa ou um espaço que ela alcance.
- **No horário:** 💊 aviso com 👍 *Visto* = "tomei".
- **Escalonamento:** sem confirmação em `after` minutos (30, por padrão), ⚠️ um aviso único para
  `escalate.to`, a pessoa ou o espaço responsável. Exemplo: "a vó não confirmou o remédio das
  08:00".
- **"Tomei" pelo chat:** `care.med.taken {id?}` marca a dose da vez.
- **Outras capacidades:** `care.med.list` e `care.med.remove {id}`.
- **Para quem não usa o Kiwi** (a vó): o aviso vai para um espaço (`familia`) e qualquer um
  confirma.

### 3.2 Rodízio de tarefas
- **`care.chore.add {task, people[], every, time?, space?}`**
  - `every`: `diario`, `dias-uteis` ou `semanal:<dia>`.
  - `people`: ids de quem ela alcança.
  - `space`: onde o placar é anunciado.
- **A cada ocorrência:** a vez passa ao próximo da lista, que recebe 🧹 o aviso com 👍 *Visto* =
  "feito".
- **"Lavei a louça":** `care.chore.done {id?}`; vale o carimbo de quem disse.
- **Placar:** `care.chore.score {id?}` mostra 1 ponto por tarefa feita e as não feitas.
  - Uma tarefa não confirmada até o fim do dia fica como "não feita".
  - Na ocorrência seguinte, a vez passa ao próximo da mesma forma.
- **Outras capacidades:** `care.chore.list`, `care.chore.remove {id}` e `care.chore.reset {id}`
  (zera o placar).

### 3.3 Datas importantes
- **`care.date.add {when, what, to?, before?[]}`**
  - `when`: `MM-dd` ou `yyyy-MM-dd`; com o ano, o aviso diz a idade ou quantos anos faz.
  - `before`: dias de antecedência, por padrão `[7, 1, 0]`.
- **Aviso:** 🎂 às 09:00 (configurável). "Faltam 7 dias para o aniversário da Ana (40 anos)".
- **Outras capacidades:** `care.date.list {days?}` (as próximas) e `care.date.remove {id}`.

## 4. `family-decide` (novo, `system/family-decide`, 1.0.0)

Os dados ficam em `data/family-decide.json`. Os participantes vêm de `person.list` na conversa de
quem cria: os membros de um espaço, ou ids que ela alcança.

### 4.1 Amigo secreto
- **`decide.santa.draw {name, space | people[], exclude?[[a,b]], budget?, date?}`**
  - O sorteio é sem auto-tirada e respeita as exclusões (um casal, por exemplo).
  - Cada um recebe **só o seu** par, no privado (`owner.notify {to: <pessoa>}`).
  - Quem organizou recebe "sorteio feito; ninguém além de cada um sabe".
- **`decide.santa.mine {name?}`:** "quem eu tirei?" devolve só o par de quem pergunta, pelo
  carimbo.
- **Privacidade:** nenhuma capacidade mostra o sorteio inteiro. O arquivo fica no disco, e o admin
  da máquina pode lê-lo (decisão 4 do desenho, dita na entrada).

### 4.2 Enquete privada e votação rápida (uma peça, dois modos)
- **`decide.poll.create {question, options?[], mode, space | people[], closes?}`**
  - **`mode: "privada"`:** cada participante recebe a pergunta no privado. As respostas são
    secretas: o resultado mostra contagens e, sem nomes, as respostas abertas.
  - **`mode: "rapida"`:** anunciada no espaço (no grupo, se houver). Fecha em 60 min por padrão.
    Mostra a contagem a cada voto pedido.
  - Sem `options`, a resposta é aberta.
- **`decide.answer {poll?, answer}`:** vale um voto por pessoa, pelo carimbo, e ela pode mudar o
  voto enquanto a enquete está aberta. Sem `poll`, vale a única enquete aberta para ela.
- **`decide.result {poll}`:** contagem, quem ainda não respondeu (só os nomes, nunca o voto) e as
  respostas abertas embaralhadas.
- **`decide.close {poll}`:** só quem criou fecha.
- **Fechamento automático:** quando todos respondem ou `closes` chega, o espaço recebe o resultado.
- **A síntese:** o assistente escreve, a partir do `decide.result`, quando pedirem ("e aí, o que a
  família decidiu?").

## 5. Canais, assistente, receitas
- **Canais:** nada muda.
  - O 👍 *Visto* já serve como "tomei" e "feito".
  - O texto de cada aviso diz o que o botão confirma.
- **Assistente (`mind.md` §9):** quando usar cada capacidade.
  - Confirmar remédio e tarefa pelo chat.
  - Montar a síntese da enquete sem nomes.
  - Nunca revelar um par do amigo secreto.
  - Votar no grupo com `decide.answer`.
- **Receitas:**
  - A `family` 1.0.0 (ainda não publicada: acumula) ganha `family-care@1.0.0` e
    `family-decide@1.0.0`.
  - A `kiwi` não muda (pela decisão 15, plugins de família são curadoria da receita `family`).

## 6. Testes (`CareTests`, `DecideTests`, novos; `FamilyTests` F6)
- **`CareTests`:**
  - doses no horário;
  - ack e "tomei";
  - escalonamento único;
  - `to` fora do alcance recusado;
  - rodízio que passa a vez e conta o placar;
  - "não feita";
  - datas com antecedência e idade;
  - sem carimbo, tudo do dono.
- **`DecideTests`:**
  - sorteio sem auto-tirada e com exclusões;
  - cada um recebe só o seu;
  - `santa.mine` só o dela;
  - um voto por pessoa, que pode mudar;
  - modo privado sem nomes no resultado;
  - fechamento por todos ou por prazo;
  - só quem criou fecha.
- **`FamilyTests` (F6), com o `person.list` real do `family` e o carimbo real:**
  - a Ana não cria lembrete para o Pedro (não dividem espaço);
  - o par do amigo secreto nunca vaza para outra pessoa nem para o grupo.
- **Validação final:** todas as suítes; o Smoke com a receita publicada no lugar e backup completo
  antes.

## 7. Decisões para o dono

1. **Dois plugins separados que só usam contratos** (`person.list`, `owner.notify {to, ack}`,
   carimbo), em vez de pôr tudo dentro do `family`. *Recomendo: sim*, porque é a decisão 16 do
   desenho (componentes intercambiáveis).
2. **Enquete privada e votação rápida são uma peça com dois modos.** *Recomendo: sim*, porque são o
   mesmo dado e o mesmo voto.
3. **A síntese é do assistente**, a partir das respostas anônimas; o plugin não chama LLM.
   *Recomendo: sim.*
4. **Quem não usa o Kiwi** (a vó) recebe o lembrete por meio de um espaço, e qualquer um confirma;
   não há contato externo (SMS, ligação). *Recomendo: sim.*
5. **O placar do rodízio** dá 1 ponto por tarefa confirmada, acumula até alguém zerar
   (`care.chore.reset`) e não tem troca de vez nesta fase. *Recomendo: sim.*
