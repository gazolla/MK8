# Steward para trabalhos — plano de evolução (Fases 8–16)

> Continuação de [`steward-design.md`](steward-design.md) (Fases 0–7, concluídas). Valem os
> mesmos princípios do §0 de lá — em especial: **nada em `kernel/` nem `agent/`**, KISS, DRY,
> governança antes de autonomia. Este plano só **estende** o que existe; nada é removido. O que
> muda de sentido está listado no §5 (mudanças de contrato).

**Estado:** Fases 8 a 15 e as rotas do assistant com a medição de roteamento (§6.1–6.2)
implementadas (dez/2026). O plano termina aqui.

Fase 15, verificada com LLM real num Kiwi isolado: com Vigiar "cotação diária do BTC", o ciclo
salvou a rotina `bitcoin-usd-btc-usd` (diária às 08:00: `tool.crypto.quote` → append em
`observacoes.csv` com `{{now}}`) e a testou; o agendador a rodou sozinho depois de um reinício
(a execução das 08:00 simulada no banco); o ciclo seguinte só avaliou a linha nova ("queda de
US$ 18,96") e não submeteu nada; "quais rotinas estão rodando?" e "pare a rotina …" funcionaram
pelo assistant; "pode encerrar" apagou a rotina do objetivo. A verificação revelou e corrigiu: o
steward não sabia os campos de entrada das capacidades que não são suas ferramentas (usava
`agent.research` para uma cotação) — `budget.status` agora traz `inputs`; uma linha anotada sem
`\n` grudava na da rotina — a persona exige `\n` em toda linha. Testes: `WorkflowTests` (rotina
no horário como o dono, silenciosa, uma vez por dia; validação e dono; recusas suspendem; nunca
duas ao mesmo tempo, sobrevive a reinício, não é padrão; `{{now}}`) e `BudgetTests` (`inputs`).

Fase 14, verificada com LLM real num Kiwi isolado (heartbeat de 60 s): um `mind/Goal.md` do
formato antigo migrou sozinho para `mind/goals/blog-java.md`; "mais um objetivo: …Lisboa…" criou
`goals/lisboa-2027.md` sem tocar no blog, com a entrada `decisao @lisboa-2027`; o heartbeat rodou
um ciclo "for blog-java" (entradas `@blog-java`) e deixou a viagem esperando o seu `Próximo
ciclo`; "como vão meus objetivos?" listou os dois; "pause a viagem" pausou só ela. Testes:
`ContextTests` (vários objetivos, diário por objetivo, migração, índice antigo reconstruído) e
`HeartbeatTests` (o mais atrasado primeiro, com a sua `pasta`).

Fase 13, verificada com LLM real num Kiwi isolado: com um objetivo de marcos cumpridos, o ciclo
mandou "posso encerrar?" (e não encerrou); "pode encerrar" → `concluido`, versão final,
reflexão final, `decisao concluído`, arquivo em `mind/arquivo/2026-12-02-cafeteira/`, resumo
novo apontando para ele. Um objetivo novo do mesmo tipo pegou o aprendizado anterior ("comparar
em 3 lojas") no primeiro passo; ao encerrá-lo cedo, o steward registrou que o critério não foi
cumprido e o assistant revogou o pedido pendente do combinado. A verificação revelou e corrigiu:
o pedido de combinado vinha antes do "terminou?" (pedia combinado para objetivo cumprido); a
busca não achava aprendizados escritos em termos gerais (`context.search` ganhou `kind`); pedidos
pendentes sobreviviam ao encerramento (o assistant agora os revoga). Testes: `ContextTests`
(`concluido`, arquivo, diário e índice intactos, busca por `kind`); o heartbeat já não cicla
sem objetivo `ativo` (`HeartbeatTests`).

Fase 12, verificada com LLM real (Kiwi isolado, rodando de um worktree git para que a
instalação não tocasse `projects/Kiwi/tools/`, cofre isolado com `MK8_VAULT_DIR`): com o diário
dizendo que faltavam "câmbio (API sem chave)" e "preço de voos (precisa de chave)", o ciclo pediu
**um kit** (dois `agent.create` independentes, specs genéricas `tool.fx.rate {from,to,date}` e
`tool.flights.search`, a segunda lendo `FLIGHTS_API_KEY` do cofre), com `grants` e o `summary`
dizendo a chave; o dono aprovou uma vez e o steward rodou o kit com o `approvalId`. As duas
criações falharam, e a verificação revelou cinco defeitos, corrigidos com testes:
1. `agent/` — o cache de missões usava só os 80 primeiros caracteres do pedido: a revisão do
   fx-rate (mesmo começo da geração) recebeu o código gerado como "veredito". A chave agora tem
   um hash do pedido inteiro (`AgentTests`).
2. `agent/` — a última rodada ainda oferecia ferramentas; a revisão gastou as 10 lendo fontes
   e terminou sem veredito. A última rodada agora não tem ferramentas e pede a resposta final
   (`AgentTests`); o guia de revisão do coder limita as leituras.
3. budget — `created` listava o que foi aprovado, não o que existe: o steward montou workflows
   com `tool.fx.rate` inexistente. `status` agora cruza com o catálogo: o resto vai em
   `notCreated` (`BudgetTests`).
4. workflow — um DAG com capacidade fora do catálogo é recusado no envio (`no provider for …`),
   antes de gastar orçamento (`WorkflowTests`).
5. personas — o creator trata uma recusa do gerador ("não consigo confirmar a API") como revisão
   reprovada (pesquisa o que faltou e tenta uma vez); o steward pede **uma** segunda tentativa de
   uma criação que falhou (dizendo por quê) e, se falhar de novo, registra `bloqueio`
   ref=`falha:<capacidade>`, avisa o dono e não pede mais.
Depois das correções, ao vivo: o steward pediu a 2ª tentativa explicando a 1ª falha; com a 2ª
falha, registrou os dois bloqueios e mandou um aviso, sem novo pedido. `agent.create` do
fx-rate instalou e passou no smoke gate (USD→EUR real); voos continua sem gerar (o coder recusa
sem confirmar a API, como deve). "configurar a chave FLIGHTS_API_KEY" → `secret.elicit` com
essa chave, sem a chave passar pelo chat. Não verificado ao vivo: o aviso "preciso da chave"
de uma ferramenta instalada sem o segredo (mesmo caminho dos avisos da Fase 9).

Fase 11, verificado com LLM real num Kiwi isolado (Soul v3 ratificado; objetivo dolar-natal com
uma observação no diário e sem entregável): o 1º ciclo pediu **um** combinado mínimo
(`tool.workspace.promote` com pinos `agent=steward`, `target=dolar-natal/*`, até o Prazo
2026-12-24); o assistant explicou em linguagem simples o que ele permite e registrou o "aprovo"
(vale até o fim de 24/12); o ciclo seguinte escreveu o entregável e o entregou como
`workspace/dolar-natal/entregavel-2026-12-02.md` **sem nova aprovação**; uma promoção para
`outra-pasta/` foi recusada pelo budget; "quais combinados estão valendo?" listou o combinado;
"cancele o combinado" o revogou, a mesma promoção voltou a exigir aprovação e o steward
registrou `decisao` ref `combinado:dolar-natal` (não pede de novo). Diferenças do plano (KISS):
o combinado é um campo próprio, `standing` (com `until`), em vez de generalizar `grants` — os
`grants` de criação e o `learned` ficam como estão; o combinado vigente é a própria aprovação
concedida (expira pelo `expiresAt` = fim do `until`), sem migrar `learned`. `context.status`
passa a dizer `soul.version` (o template que o dono ratificou): avisos exigem 2, combinado 3.
`standing` é texto JSON, como `dag`. Achado no caminho e corrigido em seguida em `agent/`
(`SkillLoader`): um parâmetro `array` saía sem tipo de item e o erro esvaziava a lista de
ferramentas inteira do agente; agora os itens têm tipo (`items`, ou texto) e um esquema ruim
custa só aquela ferramenta.

Fase 10, verificado com LLM real num Kiwi isolado (heartbeat de 60 s; objetivo antigo sem a
linha, Ritmo "diário às 08:00"): o 1º tick rodou um ciclo (sem a linha, como antes), que
consultou o dólar e escreveu `Próximo ciclo: 2026-12-03T08:00`; os ticks seguintes só
registraram "next cycle at 2026-12-03T08:00 — skipped" (nenhum orçamento, nenhum LLM); o dono
editou a linha para "agora" → o tick seguinte rodou um ciclo, que voltou a linha para 03/12 às
08:00. Salvaguarda além do plano: se o objetivo não traz um horário mais novo que o último
ciclo (linha ausente, inválida ou não atualizada pelo steward), os ciclos ficam
`fallbackSeconds` (3600 s) de distância — o intervalo de 900 s não multiplica o custo de quem não usa a
linha.

Fase 9, verificado com LLM real num Kiwi isolado (Soul ratificado antigo, sem marcador; objetivo
"notebook até 2026-12-20" com marco em 2026-12-05): `context.status` → `soul.templateNewer:
true`; o 1º ciclo **reteve** o aviso (journal `bloqueio` ref `soul:aviso`) e seguiu pesquisando;
na conversa o assistant ofereceu a revisão, mostrou **só a regra 5** (antes/depois) e salvou no
"aprovo" (Soul carimbado `soul-template: 2`, `templateNewer: false`); o ciclo seguinte reescreveu
o entregável e enviou **um** aviso "📌 steward: o marco de escolher três modelos vence em 05/12…"
(journal `aviso` ref `prazo:escolher-3-modelos`, `notify` 1/3); o ciclo depois não repetiu; "vi
seu aviso, o que falta?" → o assistant respondeu pelo status do objetivo. Diferenças do plano
(KISS): o texto do aviso não ganha sufixo fixo (a persona manda dizer o que o dono pode fazer, no
idioma dele) e `owner.inform` não entra na lista de capacidades do steward — essa lista vale para
DAGs; o aviso é chamado direto e limitado pelo `notify` diário.

Achado na verificação: os gatilhos de evento do steward (`workflow.dag.*`, `approval.decided`)
usavam `sessionField: sessionId`, ausente nesses eventos, e caíam todos na sessão `default` do
agente — avaliações de um objetivo novo herdavam conversas de objetivos antigos. Agora cada
gatilho roda na sessão do próprio workflow (`workflowId`) ou da aprovação (`approvalId`).

Fase 8, verificado com LLM real num Kiwi isolado (heartbeat de 60 s): "novo objetivo: acompanhar
o bitcoin até 2026-12-20, ritmo diário, vigie o preço" → Goal.md com Pasta, Prazo, Ritmo,
Entregáveis, Vigiar e 4 marcos datados marcados "(proposto)"; 1º ciclo submeteu a observação
(workflow de pesquisa); o EVALUATE gravou `observacoes.csv` (cabeçalho + 2 fontes); 2º ciclo
reescreveu `entregavel.md` e marcou o marco `[x]`; 3º e 4º ciclos: "a cotação de hoje já foi
registrada" — nada submetido (o Ritmo foi respeitado); "traga o entregável" → o assistant
promoveu `bitcoin-natal-2026/entregavel.md` para o workspace. Custo observado: um ciclo "nada a
fazer" ainda gasta uma chamada de LLM por intervalo — é o que a Fase 10 remove.

Roteamento (`tests/RoutingEval.java`, 24 casos, Kiwi isolado, instalador parado): 23/24 (96 %).
O único desvio, "veja a cotação do bitcoin e do ethereum e depois escreva um resumo", foi R1 (as
tools direto) em vez de R3; o caso passou a aceitar os dois.

Rotas genéricas (dez/2026): as instruções do assistant não nomeiam mais nenhum agente — o
steward é "o guardião do objetivo", achado pela descrição no catálogo (capability com a tag
`goal`), e diz o próprio id na resposta de status para a entrega. O `RoutingEval` lê a rota das
**tags e do tipo** da capability no catálogo vivo (`goal`/`context-owner` → R5,
`research`/`writing`/`document` → R2, `planning`/`workflow` → R3, `plugin`/`code`/`install` →
R4, tipo `tool` → R1), não do nome. O runtime `agent/` deixou de citar o Kiwi e o steward.
A rota de uma mensagem é a **mais alta** entre as chamadas que o assistant faz até responder
(R5 > R4 > R3 > R2 > R1): uma consulta rápida no caminho (a data) não esconde para onde o trabalho
foi. O critério de R3 ficou explícito ("em paralelo", ou duas ou mais partes independentes e algo
que as combina). Rodadas: 96 %, 96 %, 92 % (antes do critério de R3) e 96 % — a oscilação fica
sempre na fronteira R2/R3, quando o assistant encadeia especialistas sozinho em vez de planejar
(ex.: "veja duas cotações e escreva um resumo" → R2). O rótulo desse caso não foi afrouxado.

## 1. Onde queremos chegar

Hoje o steward persegue um objetivo de **pesquisa**: um passo reversível por hora, um diário,
pedidos de aprovação. Ele é seguro, mas pouco útil: não avisa, não entrega, não tem prazo nem
ritmo, e cada ação "para fora" custa uma aprovação.

O alvo é qualquer **trabalho de longo prazo com decisão**, sem código de domínio:

| Característica do trabalho | Exemplos |
|---|---|
| horizonte de semanas a meses, com prazo | viagem em junho; edital que fecha em março |
| observação periódica de dados públicos | preços, editais, versões e CVEs, artigos novos |
| um cálculo ou comparação sob medida | orçamento, prazo, compatibilidade |
| decisões do dono no caminho | escolher destino, descartar fornecedor |
| um entregável | comparativo, roteiro, relatório, lista de ações |

**Regra de generalidade:** o domínio entra **só** pelo `Goal.md` (escrito com o dono) e pelos
plugins que o creator gerar para aquele objetivo. Nenhum componente do Kiwi ganha código ou
texto específico de um domínio.

---

## 2. Os arquivos de `mind/` no trabalho do steward

Cada arquivo tem **um papel** no trabalho. Hoje três deles são usados pela metade.

| Arquivo | Papel no trabalho | Quem escreve | Hoje | Depois |
|---|---|---|---|---|
| **Soul.md** | **Constituição**: o que nunca fazer, o que exige aprovação, como se comportar | dono (ratifica) | o steward lê antes de propor algo arriscado | igual, e as regras 2 e 5 passam a falar de **combinado** e **aviso** (Fases 9 e 11), com nova ratificação do dono |
| **User.md** | **Cliente**: idioma, estilo, o que evitar, necessidades recorrentes | assistant | **o steward não lê** | o steward usa o `userProfile` que o `context_status` **já devolve** (zero chamadas extras): idioma e estilo dos avisos e entregas, "o que evitar" como restrição, "necessidades recorrentes" como fonte de sugestões de objetivo |
| **Goal.md** | **Contrato do trabalho**: o quê, para quando, em que ritmo, o que entregar, o que vigiar, marcos | steward (o dono pode editar) | objetivo, critério, restrições, marcos sem data, estado | ganha **Prazo, Ritmo, Entregáveis, Vigiar, marcos com data** e a linha **`Próximo ciclo:`** (Fases 8 e 10) |
| **Journal.md** | **Memória longa**: o que se tentou, decidiu, aprendeu, entre **todos** os trabalhos | steward (append-only) | igual | ganha o tipo `aviso`; sobrevive ao fim de um objetivo, então o próximo trabalho aprende com o anterior (Fase 13) |
| **Summary.md** | **Memória de trabalho** limitada (4000 caracteres) | steward | igual | igual; é arquivado junto com o objetivo (Fase 13) |

Fora de `mind/`, os mesmos recursos de hoje ganham papéis fixos no trabalho:

| Recurso que já existe | Papel no trabalho |
|---|---|
| `scratch/steward/<slug>/` (`tool.filesystem.op`, já na lista do steward) | **Bancada**: observações (CSV), dados coletados, rascunho do entregável |
| `workspace/<slug>/` (`tool.workspace.promote`) | **Entrega** ao dono |
| `budget` (`approvals.json`, limites diários) | **Combinado**: o que o trabalho pode fazer sozinho, até quando |
| `workflow` (`workflows.db`) | **Execução** durável de cada passo |
| `heartbeat` | **Relógio**: acorda o steward quando o objetivo pede |
| `creator` + `plugin-installer` | **Oficina**: as ferramentas que o trabalho precisa |
| `owner.notify` (canais) | **Voz curta** do steward (Fase 9) |

`<slug>` é um nome curto do objetivo, escrito no `Goal.md` (`Pasta: viagem-2027`). Um único
nome liga bancada, entrega e combinado.

---

## 3. As fases

Cada fase entrega algo **utilizável sozinha**, é verificada com LLM real antes da próxima e não
depende de nenhuma fase posterior. A ordem é do mais barato e mais útil ao mais caro.

| Fase | Entrega | Código novo | Destrava |
|---|---|---|---|
| **8** | Goal como contrato + bancada + leitura do User | só templates e personas | trabalho estruturado, ainda consultado pelo dono |
| **9** | Voz curta (aviso) + reratificação do Soul | budget (1 capacidade), context (1 campo) | o steward avisa quando importa |
| **10** | Ritmo próprio (`Próximo ciclo`) | context (1 campo), heartbeat (1 condição) | ciclos diários ou semanais, custo previsível |
| **11** | Combinado do objetivo | budget (grants com prazo e pinos, revogar) | entrega e ações "para fora" sem uma aprovação por vez |
| **12** | Ferramentas com segredo + kit de criação | só personas | APIs com chave; várias ferramentas numa aprovação |
| **13** | Conclusão e arquivo | context (1 estado, 1 capacidade) | trabalhos em sequência que aprendem uns com os outros |
| **14** | Vários objetivos ao mesmo tempo | context, heartbeat, personas | trabalhos em paralelo |
| **15** | Rotina sem LLM (opcional, se o custo pedir) | workflow (salvar e rodar), agendador | coleta determinística e barata |
| **16** | Classificador tipado `tool.classify` (System 1; ver §6) | uma tool; provedor Jev opcional | triagem barata de itens e avisos em volume |

As **rotas do assistant** e a **medição do roteamento** (§6.1–6.2) não são uma fase: entram
junto com a Fase 8 (só persona e um teste ao vivo).

### Fase 8 — Goal como contrato, bancada e leitura do User (sem código)

**Objetivo:** o steward passa a conduzir um trabalho estruturado com o que ele já tem.

1. **Template do Goal** (`system/context/templates/Goal.md`): novas seções, mantendo as atuais.
   ```markdown
   # Goal

   Status: sem objetivo ativo
   Pasta:
   Prazo:
   Ritmo:

   ## Objetivo
   ## Critério de sucesso (mensurável)
   ## Restrições e escopo
   ## Entregáveis
   ## Vigiar
   <!-- o que observar, de onde, e quando avisar: "preço da passagem GRU→LIS em junho; avisar se cair 10%" -->
   ## Marcos
   <!-- - [ ] AAAA-MM-DD descrição -->
   ## Estado atual
   ```
   O `context` já devolve o template de um arquivo ausente: nenhuma mudança de código. Os Goals
   antigos continuam válidos (as seções novas são opcionais).
2. **Persona do steward** (`agents/steward/persona.md`):
   - `set_goal` preenche Pasta (slug), Prazo, Ritmo (padrão: diário), Entregáveis, Vigiar e
     marcos datados (3 a 5), propondo o que o dono não disse, marcado "(proposto)".
   - SENSE: o `userProfile` do `context_status` (já lido no passo 1) define idioma e estilo de
     tudo que é para o dono, e "o que evitar" entra como restrição.
   - `cycle` DECIDE ganha uma prioridade antes do item (a): **marco vencido ou vencendo em 7
     dias** primeiro; depois **Vigiar** (uma coleta por ciclo); depois pesquisa.
   - **Bancada:** observações vão para `scratch/steward/<slug>/observacoes.csv`
     (`data;item;valor;fonte`, um append por coleta), e o entregável vivo fica em
     `scratch/steward/<slug>/entregavel.md`, atualizado quando um marco anda. Tudo com
     `tool.filesystem.op`, que já está na lista do steward e já escreve no rascunho.
   - Comparar a observação nova com as anteriores: ler as últimas linhas do CSV e comparar. Se
     a LLM errar nisso na verificação ao vivo, a Fase 12 pede ao creator uma tool determinística
     de comparação.
3. **Assistant** (`agents/assistant/mind.md`): "como vai o objetivo?" também lista o que há na
   bancada (`op: pending`), e "traga o entregável" promove `<slug>/entregavel.md` (já existe:
   promover a pedido do dono).

**Testes:** `ContextTests` (template com as seções novas; Goal antigo continua carregando),
`AgentPluginsTests` (arquivos e tools que a persona cita).
**Verificação ao vivo:** objetivo de pesquisa de 3 dias com `MK8_HEARTBEAT_SECONDS=60`; a
bancada cresce, o entregável vivo melhora, a observação é registrada uma vez por ciclo.
**Limite que fica:** o dono ainda precisa perguntar para saber das novidades.

### Fase 9 — Voz curta: avisos ao dono

**Objetivo:** o steward avisa o dono quando algo importa, sem conversar e sem abusar.

1. **Capacidade `owner.inform {text}`** no plugin `budget`. O budget já faz tudo de que ela
   precisa: identifica quem chama, conta uso diário por sujeito e publica `owner.notify` (os
   canais já mostram em toda conversa do dono). DRY: nenhum plugin novo e nenhum canal muda.
   - Consome o recurso diário `notify` do sujeito: `"steward": {"daily": {..., "notify": 3}}`.
     Sujeito sem política: sem limite.
   - Publica `owner.notify` com o texto prefixado `📌 <sujeito>:` e terminado por "(pergunte
     'como vai o objetivo?' para detalhes)".
   - Texto limitado (ex.: 500 caracteres); sem anexos. Arquivo continua sendo entrega
     (promote).
   - Entra na lista do steward (`budget.policies.steward.capabilities`): avisar o dono é
     reversível no mundo — ninguém de fora recebe nada.
2. **Persona do steward:** quando avisar — regra de **Vigiar** disparada, marco atingido,
   prazo de marco em até 7 dias, bloqueio que só o dono resolve (chave, decisão). Antes de
   avisar, `context_save` journal `kind=aviso ref=<motivo>:<data>`; o `ref` impede o mesmo aviso
   duas vezes (mecanismo que já existe). Novo tipo `aviso` na lista de tipos do `context`
   (configuração).
3. **Assistant:** quando o dono responde a um 📌 ("por quê?", "e agora?"), chama
   `agent_steward` `status` com a pergunta em `notes` (já existe).
4. **Soul e reratificação.** A regra 5 do template diz que só o assistant fala com o dono.
   Nova redação: *"Só o assistant conversa com o dono; os outros agentes podem apenas enviar
   avisos curtos, com limite diário."* O Soul do dono já ratificado **não muda sozinho**:
   - o template ganha um marcador `<!-- soul-template: 2 -->`;
   - `context.status` passa a informar `soul.templateNewer: true` quando o marcador do template
     é maior que o do Soul ratificado (ausente conta como 1);
   - o assistant, no começo da conversa, oferece em uma frase revisar as regras novas, mostra a
     diferença e só salva com `ratified: true` após o "aprovo" (fluxo que já existe).
   Até o dono reratificar, a persona do steward segue o Soul dele: **não avisa** e registra um
   `bloqueio` uma única vez (ref `soul:aviso`). O mesmo mecanismo serve à Fase 11.

**Testes:** `BudgetTests` (limite diário de `notify`, prefixo, sujeito sem política, quem chama
é o sujeito), `ContextTests` (`templateNewer`, tipo `aviso`), `ChannelTests` (já cobre
`owner.notify`).
**Verificação ao vivo:** uma regra de Vigiar com limiar baixo dispara um 📌 no console e no
Telegram; o mesmo motivo não se repete; o 4º aviso do dia é recusado e vira `bloqueio`.

### Fase 10 — Ritmo próprio

**Objetivo:** o trabalho acorda quando precisa (diário, semanal, "amanhã às 9h"), sem pagar
um ciclo de LLM por hora.

1. **Linha `Próximo ciclo: AAAA-MM-DDTHH:MM`** no Goal.md. O steward a reescreve no fim de cada
   ciclo, a partir do Ritmo e do que está pendente (workflow rodando → mais cedo; nada a fazer
   → próximo horário do Ritmo). O dono pode editá-la à mão.
2. **`context.status`** devolve `goal.nextCycle` (lido dessa linha; ausente ou inválida → nulo).
3. **Heartbeat:** antes do `budget.authorize`, se `nextCycle` existe e ainda não chegou → nada
   acontece (nenhum orçamento gasto, nenhum LLM). Sem a linha, o comportamento é o de hoje. O
   intervalo padrão cai de 3600 s para 900 s: com o portão, ticks a mais custam só uma
   chamada ao `context`.
4. **Salvaguardas que já existem e continuam valendo:** limite diário de ciclos do budget (um
   steward que marca "Próximo ciclo" de minuto em minuto bate no limite de 12) e ciclos nunca
   sobrepostos.

**Testes:** `HeartbeatTests` (pula antes da hora; sem linha = como hoje; hora passada = roda),
`ContextTests` (parse da linha; datas inválidas).
**Verificação ao vivo:** objetivo com Ritmo "diário às 08:00": um ciclo por dia no log, nenhum
ciclo entre eles.

### Fase 11 — Combinado do objetivo (aprovação com prazo e limites)

**Objetivo:** o dono aprova **uma vez** o que o trabalho pode fazer por conta própria até o
prazo — em vez de aprovar cada entrega.

1. **Generalizar `grants`** (`system/budget`). Hoje `grants` só existe num DAG de criação e
   concede uma capability nova para sempre (`learned`). O combinado é o mesmo mecanismo com
   duas restrições a mais:
   ```json
   budget.approval.request {
     "summary": "Até 30/06/2027, no trabalho viagem-2027: entregar arquivos em workspace/viagem-2027/ e me mandar e-mail.",
     "grants": [
       {"capability": "tool.workspace.promote", "pins": {"target": "viagem-2027/*"}},
       {"capability": "tool.email.send",        "pins": {"to": "dono@exemplo.com"}}
     ],
     "until": "2027-06-30"
   }
   ```
   - Sem `dag`: um combinado não executa nada; ele só amplia a lista enquanto vale.
   - `pins`: campos de entrada fixos. Uma tarefa do DAG com essa capability passa só se cada
     campo fixado for igual ao valor (ou começar pelo prefixo, quando ele termina em `*`).
   - `until`: obrigatório, até o Prazo do objetivo (máximo configurável, ex.: 180 dias).
   - `learned` passa a guardar objetos `{capability, pins?, until?, approvalId}`; as strings de
     hoje continuam valendo como concessão permanente sem pinos (compatível).
   - **Nunca por combinado** (configuração `approvals.neverStanding`): criadores
     (`agent.create`), `tool.plugin.apply`, qualquer tarefa com `overwrite`. Esses continuam
     aprovados um a um. O `additiveOnly` continua valendo.
   - **Revogar:** `budget.approval.revoke {approvalId}`, só para os `grantors` (o assistant, a
     pedido do dono). Expirado ou revogado → a capability sai da lista na hora.
   - `budget.status` mostra os combinados vigentes, com pinos e validade.
2. **Soul regra 2** — *"…exigem aprovação explícita do dono, passo a passo **ou por um combinado
   aprovado com prazo e limites**."* Marcador `soul-template: 3`, mesmo fluxo de reratificação
   da Fase 9. Sem reratificar, o steward não pede combinados.
3. **Persona do steward:** depois de `set_goal`, propõe **um** combinado derivado de
   Entregáveis e Pasta (o mínimo: entregar em `workspace/<slug>/`; destinatários só os que o
   dono citou). Um combinado negado vira `decisao` e não volta a ser pedido.
4. **Assistant:** ao mostrar um combinado, explica em linguagem simples o que, para quem, até
   quando; "cancele o combinado" → `budget.approval.revoke`.

**Testes:** `BudgetTests` (pino exato e prefixo; tarefa fora do pino recusada; expiração;
revogação; `neverStanding`; `learned` antigo em string; sem `dag`).
**Verificação ao vivo:** com o combinado concedido, o ciclo promove `entregavel.md` para
`workspace/<slug>/` sem nova aprovação; uma tentativa em outra pasta é recusada pelo budget;
após "cancele o combinado", a próxima promoção volta a pedir aprovação.

### Fase 12 — Ferramentas com segredo e kit de criação (só personas)

**Objetivo:** o trabalho cria as ferramentas de que precisa, inclusive as que usam chave de API,
com uma aprovação para o conjunto.

1. **Segredos** (persona do steward, seção Evolve): a regra "no secrets" vira *"pode usar um
   segredo do cofre, com nome declarado na spec (ex.: `FLIGHTS_API_KEY`), só para ler; nunca
   devolver nem registrar o segredo"*. O `summary` da aprovação diz qual chave a tool usará. A
   regra 4 do Soul não muda (usar não é expor). O coder já tem `refs/ref-secrets.md`, e o
   installer já aceita tool com segredo sem chamada real no smoke test.
2. **Chave ausente:** a tool falha com "missing secret X" → `system.error` → a triagem abre um
   incidente `#N` (antes, o heartbeat entregava como `incident` ao steward, que registrava
   `bloqueio`) e avisa: *"preciso da chave X; diga 'configurar
   a chave X'"*. O assistant já enxerga `secret.request` do vault (o 🔐 do Manual de Uso §9),
   cuja descrição manda usá-la quando falta um segredo; a persona do assistant ganha uma linha
   para "configurar a chave X".
3. **Kit de criação:** um DAG de criação com **até 3** tarefas `agent.create` independentes e
   `grants` com os 3 nomes (o budget já aceita vários nomes). A persona hoje limita a uma; passa
   a permitir um kit quando o plano do objetivo mostra as faltas juntas.
4. **Ferramentas genéricas primeiro:** a persona prefere especificar a ferramenta de forma
   reutilizável (`tool.fx.rate {from,to,date}`, não "câmbio da viagem"), porque ela fica no
   Kiwi depois do objetivo.

**Testes:** `AgentPluginsTests` (referências da persona), `BudgetTests` (kit com 3 criadores e
3 grants; já próximo do que existe).
**Verificação ao vivo:** um objetivo que precisa de 2 ferramentas (uma sem chave, uma com chave)
→ uma aprovação → ambas instaladas → aviso pedindo a chave → o dono a configura → o próximo
ciclo usa as duas.

### Fase 13 — Conclusão e arquivo

**Objetivo:** fechar um trabalho de forma limpa e começar o próximo sabendo o que se aprendeu.

1. **Estado `concluido`** no interruptor do dono (`context.goal.status`, só o assistant):
   `SWITCH_STATES` ganha `concluido`. O heartbeat já não roda ciclos sem objetivo `ativo`.
2. **Steward propõe concluir** quando o Critério de sucesso é atingido ou o Prazo passa: um 📌
   "posso encerrar?". Ele nunca encerra sozinho, como hoje nunca pausa.
3. **Nova ação `close`** do steward (o assistant chama depois do "pode encerrar"): versão final
   do entregável (promovido pelo combinado ou com uma aprovação), `reflect` final, journal
   `decisao "concluído: <resultado>"`.
4. **`context.goal.archive`** (só para quem escreve o Goal): move `Goal.md` e `Summary.md` para
   `mind/arquivo/<data>-<slug>/` e deixa os templates no lugar. O **Journal não é arquivado**:
   continua um só e pesquisável, então o próximo objetivo encontra os aprendizados com
   `context_search` (memória entre trabalhos, sem nada novo). O combinado expira pelo `until`
   ou é revogado no `close`.

**Testes:** `ContextTests` (estado `concluido`; arquivo move os dois arquivos; journal intacto;
índice FTS intacto), `HeartbeatTests` (`concluido` = sem ciclos).
**Verificação ao vivo:** fechar um objetivo curto; abrir outro do mesmo tipo; o primeiro ciclo
do novo cita um aprendizado do anterior encontrado por busca.

### Fase 14 — Vários objetivos ao mesmo tempo (feita)

Feita como abaixo, com o parâmetro chamado `pasta` (o nome do objetivo é a sua Pasta, que nunca
muda). Uma chamada sem `pasta` com vários objetivos é recusada, nomeando-os; com um só, nada
muda. Entradas do Journal levam ` @pasta` na linha.

**Por que por último:** mexe no `context`, no heartbeat e nas duas personas, e o modelo em
sequência da Fase 13 já cobre a maioria dos usos.

- `mind/goals/<slug>.md` e `mind/summaries/<slug>.md`; `context.load/save scope=goal` ganha
  `goal: <slug>`. O `Goal.md` de hoje migra como o primeiro objetivo.
- Entradas do Journal ganham o campo `goal` (coluna no FTS); `context.search` aceita filtrar.
  Continua **um** Journal (DRY).
- `context.status` lista os objetivos ativos com `nextCycle`; o heartbeat chama
  `agent.steward {action: cycle, goal: <slug>}` para o mais atrasado. Continua um ciclo por vez.
- O orçamento continua por sujeito (`steward`), dividido entre os objetivos pela ordem de
  atraso; combinados já são por objetivo (pinos com o slug).

### Fase 15 — Rotina sem LLM (feita)

Feita no próprio motor de workflows (KISS: ele já guarda e executa DAGs), com
`system.workflow.routine.save/list/run/delete`, um agendador interno (diário `at` HH:MM ou
`everyHours`) e o gatilho mais simples: uma **consulta fixa** do Vigiar vira rotina já na primeira
observação, sem esperar o `system.workflow.patterns`. Sem aprovação nova: cada execução passa pelo
orçamento e pela lista do steward (ou pelo combinado), como um submit dele.

Só se o custo medido nas Fases 10–13 justificar. A coleta repetida de um objetivo (o mesmo DAG
todo dia) vira uma **rotina**: workflows com nome (`system.workflow.save/run`) e um agendador,
o mesmo par planejado para as rotinas do dono (`docs/pt/USE_CASES.md` §11). O steward registra a
rotina a partir de `system.workflow.patterns` (que já detecta repetição) dentro do combinado e
passa a usar o ciclo só para **avaliar** o que a rotina coletou. Sem essa fase, o ciclo diário
da Fase 10 resolve tudo com uma chamada de LLM por dia.

---

## 4. Um trabalho do começo ao fim (depois da Fase 13)

O mesmo roteiro serve para viagem, edital, dependências ou revisão de literatura; só o texto
do Goal e as ferramentas criadas mudam.

1. **Dono:** "Novo objetivo: …, até …".
2. **Steward `set_goal`:** Goal com Pasta, Prazo, Ritmo, Entregáveis, Vigiar e marcos datados;
   propõe o **combinado** e, se faltar ferramenta, o **kit de criação**. 🔔 duas aprovações.
3. **Ciclos no Ritmo:** marco urgente → Vigiar → pesquisa; bancada e entregável vivo crescem no
   rascunho.
4. **📌 Avisos** quando a regra de Vigiar dispara, um marco anda ou falta uma chave ou decisão.
5. **Decisões do dono** pelo assistant, registradas como `decisao`.
6. **Entregas** em `workspace/<slug>/` pelo combinado, sem nova aprovação.
7. **Critério atingido:** 📌 "posso encerrar?" → `close` → arquivo. O Journal guarda o que se
   aprendeu para o próximo trabalho.

---

## 5. Mudanças de contrato (nada é removido)

| O que muda | Antes | Depois | Compatibilidade |
|---|---|---|---|
| Soul regra 5 | só o assistant fala | o assistant conversa; agentes podem **avisar** com limite | Soul ratificado vale até o dono reratificar |
| Soul regra 2 | aprovação passo a passo | passo a passo **ou** combinado com prazo e limites | idem |
| `grants` | só em DAG de criação, permanente | também combinado: com `pins` e `until`, sem DAG | strings em `learned` continuam valendo |
| Persona Evolve | 1 criação por DAG, sem segredos | até 3 por DAG; segredo declarado e só leitura | — |
| Heartbeat | ciclo a cada intervalo | ciclo quando `Próximo ciclo` chega; intervalo menor | sem a linha, como hoje |
| Interruptor do Goal | `ativo`/`pausado` | + `concluido` | — |
| Tipos do Journal | 6 tipos | + `aviso` | — |

**Não muda:** kernel e `agent/`; voz única do assistant na conversa; o budget como portão fora da
LLM; `additiveOnly`; o steward nunca aprova nem liga o próprio interruptor; promote sem
`overwrite`; FTS e SENSE limitados.

---

## 6. Roteamento no assistant e decisões rápidas (System 1)

O Kiwi precisa conversar de forma simples **e** conduzir trabalhos longos. A decisão de para onde
cada mensagem vai é o ponto de entrada de tudo o que este plano constrói.

### 6.1 Onde decidir: no assistant (já é assim)

O assistant **já é o roteador**: a cada mensagem a LLM dele vê o catálogo inteiro (sem filtro
de tags) e escolhe entre responder, chamar uma tool ou delegar. Manter a decisão nele é o
caminho KISS:

- **uma voz e um histórico:** um roteador na frente do assistant (no canal, mandando a conversa
  simples para outro agente) quebraria a continuidade, porque cada agente tem o próprio histórico
  de sessão. A pergunta seguinte ("e amanhã?") cairia num agente que não viu a anterior;
- **nada em `agent/`:** escolher modelo ou ferramentas por mensagem exigiria mudar o runtime;
- **o que falta não é um roteador novo, é tornar a decisão explícita e medida.**

**Rotas** (seção nova em `agents/assistant/persona.md`, ao lado do §5 do `mind.md`):

| Rota | Quando | Para onde |
|---|---|---|
| **R0 Conversa** | conversa, opinião, explicação que não depende de fato novo | resposta direta, sem tool |
| **R1 Fato rápido** | uma tool responde (hora, clima, cotação, feed) | a tool |
| **R2 Pesquisa / documento** | precisa de fontes ou de um arquivo | `agent.research` / `agent.write` |
| **R3 Tarefa de várias etapas** | etapas claras, resolvida hoje | `agent.plan` → workflow |
| **R4 Capacidade** | o dono pede uma ferramenta, ou uma tarefa recorrente não tem capacidade no catálogo | **reutilizar** se o catálogo tem uma parecida; senão **perguntar** e então `agent.create` |
| **R5 Trabalho longo** | prazo de semanas ou meses, acompanhamento, "me avise quando…" | `agent.steward set_goal` (este plano) |

A regra de desempate é a de hoje ("na dúvida, delegue"), com uma exceção: entre R3 e R5, na
dúvida **pergunte** ("quer que eu acompanhe isso até …?"). Um objetivo cria compromissos
(ciclos, combinados, avisos) que o dono precisa querer. E entre R2 e R3: R3 só quando as partes
são trabalho de verdade (pesquisas, documentos) que ganham com o paralelo; fatos rápidos (R1) e
depois um arquivo → o assistant pega os fatos com a tool e chama o writer (R2) — um plano para
duas consultas rápidas custa mais que as consultas. Mas quando o usuário pede "em paralelo"
explicitamente, é R3, sejam quais forem as partes.

### 6.2 Medir antes de otimizar

- **Conjunto de avaliação:** de 40 a 60 mensagens rotuladas com a rota esperada, em português e
  em inglês, incluindo as ambíguas (R3 × R5, R0 × R2). Um teste ao vivo (`tests/RoutingEval.java`,
  fora da suíte rápida, como as verificações com LLM real) manda cada mensagem pelo
  `launcher/Dev.java` e compara a **primeira tool chamada** com o rótulo. Meta: ≥ 90 % de acerto;
  erros entre R0 e R2 valem menos que erros envolvendo R4 e R5.
- **Telemetria:** o dashboard já segue as missões ao vivo; a rota de cada turno (a primeira tool
  chamada, ou nenhuma) entra na visão geral. Assim se mede quantas mensagens são R0, a latência
  e o custo por rota.

Só com esses números se decide se o roteamento precisa de outra peça.

### 6.3 System One e Jev: avaliação

Fonte: [anúncio da Typesafe](https://typesafe.ai/blog/introducing-system-one-models-and-jev),
um blog do próprio fornecedor (números não verificados). O Jev é um modelo que recebe um texto de
estado e perguntas, e devolve **decisões tipadas** de um conjunto fixo de opções (até 255),
com **probabilidades calibradas**. Ele **não gera texto livre**. O fornecedor fala em
70–500 ms e custo de entrada de US$ 0,042 por milhão de tokens.

**Como roteador da conversa — não agora:**

1. **Não economiza onde parece.** Uma mensagem R0 continua precisando de uma LLM para escrever
   a resposta, porque o Jev não gera texto. Nas rotas R2–R5 o que vem depois leva de segundos a
   dias, então ganhar 1–2 s na decisão não muda a experiência.
2. **Exigiria um roteador fora do assistant**, com o problema de histórico do §6.1.
3. **Disponibilidade e risco:** acesso antecipado com lista de espera, sem SDK Java, sem pesos
   abertos, idiomas não informados (o Kiwi conversa em português), e cada mensagem do dono iria
   para mais um fornecedor.

**Onde o modelo faz sentido no Kiwi: as decisões em volume dentro dos trabalhos.** O steward e
os workflows tomam muitas decisões tipadas, sem texto, sobre dados vindos de fora:

| Decisão | Opções | Por que um System 1 ajuda |
|---|---|---|
| Este item (edital, artigo, CVE, oferta) é relevante para o objetivo? | sim / não + confiança | centenas por dia; hoje custaria um ciclo de LLM |
| A nova observação dispara a regra de Vigiar? | avisar / registrar / ignorar | a confiança calibrada vira o limiar do 📌 (Fase 9) |
| Um texto da web tenta instruir o agente (prompt injection)? | limpo / suspeito | guarda barata antes de o conteúdo chegar a uma LLM |
| Este aviso repete um anterior? | novo / repetido | evita avisos duplicados além do `ref` exato |

### 6.4 Fase 16 — Classificador tipado (`tool.classify`)

**Objetivo:** uma capacidade genérica para decisões tipadas, com o fornecedor trocável. O Jev
entra como **mais um provedor**, sem que ninguém dependa dele.

- **Contrato:** `tool.classify {state, questions: [{id, options: [...]}]}` →
  `{answers: [{id, choice, confidence}]}`. É `idempotent`, então decisões iguais saem do cache
  (o kernel já faz isso).
- **Provedor 1 (agora):** uma tool que chama um modelo pequeno e barato pelo `LlmProviders` que
  já existe, com saída estruturada, e valida que `choice` está nas opções (senão erro, nunca
  texto inventado). A confiança vem do próprio modelo e **não é calibrada**: use-a só como
  ordenação, não como probabilidade.
- **Provedor 2 (quando houver acesso):** uma tool que chama a API do Jev. Os dois registram a
  **mesma capability**, e o leilão do kernel (`bidWeight`) escolhe. Desligar um é parar o
  plugin; nada muda em quem chama (DRY: o mesmo mecanismo do LogStorm).
- **Quem usa:** o steward, na triagem dos itens de Vigiar e no limiar dos avisos (entra na
  lista dele: é só leitura); o researcher, como guarda de prompt injection no conteúdo
  buscado, se o conjunto de avaliação mostrar ganho.
- **Avaliação:** o mesmo método do §6.2. Um conjunto rotulado por decisão, comparando provedor 1 ×
  provedor 2 em acerto, latência e custo. O Jev só ganha peso no leilão se vencer na prática.

**Ordem sugerida:** as rotas e a medição (§6.1–6.2) entram junto com a Fase 8, porque são só
persona e teste. A Fase 16 vem depois das Fases 9–10, quando já existir Vigiar com volume real
para classificar.

---

## 7. Critério de pronto do plano

Três objetivos de domínios diferentes rodam do começo ao fim (§4) num boot real, **sem nenhuma
linha de código específica** fora dos plugins que o próprio creator gerou para eles:

1. vigilância de dependências de um projeto (OSV.dev, sem chave);
2. revisão de literatura curta (arXiv, sem chave);
3. um objetivo com uma ferramenta que usa chave do cofre (ex.: o cenário da viagem).

Medir em cada um: ciclos e chamadas de LLM por dia, avisos por semana e aprovações pedidas. A
meta é **no máximo 3 aprovações por objetivo** (combinado, kit, encerramento) depois do começo.
