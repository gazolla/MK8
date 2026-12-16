# Rotas aprendidas: do pedido sem rota à capacidade nova

As rotas do assistant (R0, R1, R1b, R1c, RT, RF) são fixas no `persona.md` dele. Um pedido sem
capacidade feita para ele cai na RF: o troubleshooter procura outro caminho com o que existe. O
objetivo destas fases é que **o caminho achado uma vez não seja procurado de novo**, e que uma
lacuna que se repete vire, com a aprovação do dono, uma capacidade de verdade.

Regras de todas as fases: núcleo e `agent/` intocados; nenhum agente cita outro pelo nome (os papéis
vêm dos cartões do catálogo); nada fixo que dependa de nomes de aplicação, de capacidades ou de
plugins: o que muda de uma instalação para outra vem do catálogo, da configuração ou do texto do
próprio pedido.

| Fase | O quê | Onde |
|---|---|---|
| **L1** | lacuna fechada vira lição `gap`, e a lição volta no briefing do próximo pedido parecido | texto do troubleshooter |
| **L2** | lacunas que se repetem são contadas; ao atingir um limite configurável, o dono recebe a oferta de torná-la permanente | `context` (lições contadas) e texto do troubleshooter |
| L3 | "tornar permanente" pede ao creator uma capacidade a partir da lição (a proposta de sempre, que o dono aplica) | a definir |
| L4 | uma lacuna que pede mais de um componente (um agente, um system, uma tool) vira um plano do planner, cada passo uma proposta | a definir |
| L5 | a capacidade criada aposenta a lição (`gap` resolvida) | a definir |

## L1 — registrar lacunas (2026-12-16)

**O que já existia.** O troubleshooter recebe da RF o pedido sem capacidade (`kind: request`) e já
gravava uma lição (`context.save`, `scope: lessons`) — mas só quando precisava de mais de uma
tentativa. Todo agente com `agent.briefing` = `context.load {scope: lessons}` recebe, antes da
tarefa, as lições "sobre" ela (`relevantLessons`: uma palavra do tema — o trecho antes de `:` — no
pedido, ou duas palavras da lição; no máximo `searchK`).

**A mudança, só no texto do troubleshooter** (`troubleshooter` 1.1.3):

- toda lacuna fechada (`kind: request` + `OUTCOME: resolved`) é gravada, mesmo na primeira
  tentativa, no formato
  `gap <a necessidade, nas palavras-chave do dono>: no capability for it → <capacidade> (<o que o input pede>) → …`;
- o tema é a necessidade (o que faz um pedido parecido achá-la); as capacidades vão como o
  catálogo as lista, na ordem, com o que o input precisa — sem os valores do pedido (nomes, datas,
  valores, endereços): a lição é da casa e todos a leem;
- o marcador `gap` tem menos letras do que a busca considera: não puxa lição nenhuma sozinho, e
  serve para a L2 achar as lacunas;
- uma lição `gap` que bate com o pedido é o primeiro caminho que o troubleshooter tenta, com as
  capacidades que ainda estiverem no catálogo.

Nenhum outro plugin muda: a lição chega a qualquer agente pelo briefing que ele já configura.

**Testes.**
- `AgentPluginsTests` acha pelo contrato, não pelo nome, todo agente que aceita `kind: request`.
  Exige que ele receba lições no briefing, que possa salvar no mesmo plugin do briefing e que o
  seu texto grave a lacuna como `gap`. Uma mutação do texto faz o teste falhar.
- `ContextTests`: uma lição `gap` volta para um pedido parecido (e só ela); o marcador sozinho e um
  pedido sem relação não trazem nada.

**Aceite ao vivo** (uma cópia da `t-kiwi` sem a família, `agent.troubleshoot` chamado como a RF o
chama). Três descobertas viraram texto:
- a regra de salvar, só no passo 4, era pulada: o modelo terminava direto na resposta. Agora a
  seção "My answer" manda salvar antes de escrever;
- o tema saía preso a um valor do pedido ("dólares", depois "euros"), e por isso duas lições quase
  iguais. Agora o tema é a necessidade geral, sem o valor;
- uma lacuna já presente no briefing era gravada de novo. Agora não é.

Resultado com o texto final:
- 1º pedido ("250 dólares em reais"), briefing vazio: ele tentou a cotação de cripto, que não
  serve, depois a pesquisa e o cálculo. Gravou
  `gap converter valor entre moedas fiduciárias pela cotação de hoje: … → agent.research (…) → tool.compute (…)`.
- 2º pedido ("80 euros em reais"): a lição veio no briefing. Foi direto à pesquisa e ao cálculo, sem
  a tentativa inútil, e não gravou lição repetida.

**Publicação.** `troubleshooter` 1.1.3, empacotado da `t-kiwi` pelo empacotador do `mk8-registry`
(difere do 1.1.2 só em `persona.md`, `README.md` e `plugin.json`), com o SHA-256 do site igual ao
do pacote; receitas `kiwi` 1.1.4 e `family` 1.0.4 (a `kiwi-base` não tem o troubleshooter). A
`t-kiwi` remontada do site é idêntica à editada. Num clone limpo, sem as cópias das receitas:
`mk8 new kiwi` (37 plugins, 99 capacidades, 47 casos) e `mk8 new family` (33 plugins, 113
capacidades, 41 casos), ambas de `https://mk8.tools` com o `troubleshooter` 1.1.3.

**Limites, para a L2.** Pedidos iguais com palavras diferentes geram lições quase iguais (a
deduplicação é por texto); ninguém conta as repetições ainda; o arquivo de lições cresce, mas o
briefing leva no máximo `searchK` por tarefa.

## L2 — lacunas que se repetem (2026-12-16)

**A restrição que define o desenho.** O runtime dos agentes não injeta valores de configuração no
prompt (o `{{campo}}` só existe nos gatilhos de evento). Então nenhum número fica no texto: quem
conta é o plugin que grava as lições e lê a própria configuração, e o troubleshooter reage ao que a
gravação responde.

**`context` 1.2.0 — lições contadas, genéricas (o plugin não sabe o que é `gap`).**
`context.save {scope: lessons, counted: true}` guarda uma linha por tema (o texto antes de `:`,
comparado sem acento, maiúsculas ou espaços). Gravado de novo, a linha é substituída pela mais nova
e o contador sobe (`(×N)` no fim da linha, que chega ao briefing). A resposta é
`{saved, seen, recurring}`; `recurring` é `true` uma única vez, quando `seen` atinge
`context.lessonsRecurringAfter` do `plugin.json`. Sem `counted`, nada muda.

**`troubleshooter` 1.1.4 — só texto.** A lacuna é gravada sempre com `counted: true` — também
quando já veio no briefing, com o tema exatamente como estava (é assim que a repetição é contada).
Com `recurring: true`, o `resolved` termina oferecendo ao dono uma capacidade própria, com as
palavras para pedi-la; criar continua sendo decisão do dono, pela rota de criação que já existe.

**Testes, sem valores fixos.**
- `ContextTests` lê o limite do `plugin.json` e grava até ele. Cobre: contagem pelo tema (acento,
  maiúsculas e espaços à parte), a linha substituída pelo caminho mais novo, `recurring` uma vez só,
  a contagem copiada do briefing descartada, a gravação sem `counted` inalterada e o tema
  obrigatório.
- `AgentPluginsTests`, pelo contrato e não pelo nome: o agente que aceita `kind: request` grava com
  `counted`. O campo e a resposta que o texto usa existem no esquema de quem fornece a gravação
  (lido do `plugin.json` dele), e o texto não escreve o número de repetições. Uma mutação faz o
  teste falhar.
- O `scripts/Test.java` do `mk8-plugins` monta e empacota os dois plugins.

**Aceite ao vivo na bancada** (`projects/lab`, uma `kiwi-base`, com o limite baixado para 2 **só
na configuração dela**). Três pedidos de conversão de moeda (dólar, euro, libra), contados 1, 2 e 3
num só tema. A oferta veio no 2º ("…diga 'crie uma tool que converte valores entre moedas…'"), e não
no 3º. O aceite também achou um defeito de contrato: a resposta às vezes começava com a conta antes
de `OUTCOME:`. O texto agora proíbe qualquer coisa antes dessa linha, e a repetição veio limpa.

**Bancada e repositório.** Os plugins agora vivem no `gazolla/mk8-plugins` e no mk8.tools. O
`scripts/Lab.java` de lá empacota como a publicação (`Publish --dry-run`) e desempacota na app
indicada (`--app`), a bancada ou a `t-kiwi` das suítes. O `.gitattributes` com LF faz o pacote ser
o mesmo em qualquer sistema: no Windows o `plugin.json` saía com CRLF e o SHA-256 mudava.

**Publicação.** Com o `scripts/Publish.java` do `mk8-plugins`, o token vindo de um arquivo e nunca
exibido: `context` 1.2.0 e `troubleshooter` 1.1.4, ambos com o SHA-256 conferido depois de baixados;
depois as receitas `kiwi` 1.1.5, `family` 1.0.5 e `kiwi-base` 1.0.2. O envio das receitas pelo
script falhava (HTTP 400), porque mandava JSON e o mk8.tools espera multipart com `recipe` e
`readme`; o `StagedPublish` agora envia os dois arquivos como estão. A `t-kiwi` remontada do site é
idêntica à testada. Num clone limpo, sem as cópias das receitas: `mk8 new kiwi` (37 plugins, 99 capacidades, 47 casos), `family` (33, 113, 41) e `kiwi-base` (17, 52, 15), todas de `https://mk8.tools` com o `context` 1.2.0.
