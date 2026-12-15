# F4 — onda 1 da família: plano

Status: **implementado** (15/12/2026, aprovado no mesmo dia; modelo de visão: `openai/gpt-6-luna`, o do assistente, que lê imagem). Resultado: `docs/kiwi/family-design.md` §12. Segue na branch `feat/family-f1`.
Recursos: listas (compras, despensa, "onde está?", ideias de presente, cardápio → lista), despensa
pela foto, recados com confirmação de leitura (também por voz) e memória da família com resumo
semanal. Termina com a receita `family@1.0.0` **escrita**; ela só é publicada depois do merge final,
como tudo.

## 1. Os mesmos princípios

1. **Todo plugin é reutilizável sozinho.** `tool-lists` e `tool-vision` servem a quem usa o Kiwi
   sozinho; sem o `family`, uma lista é do dono (em `workspace/listas/`) e uma foto é descrita do
   mesmo jeito.
2. **A base não sabe o que é família.** Os plugins novos leem só o carimbo `principal` (F2): a área
   de quem pede e `<área>:` para um espaço. Recado continua só no `family`.
3. **Kernel e `agent/` intocados.** Nada aqui precisa deles: a foto chega ao assistente como texto
   (§3.2), como já acontece com a voz.

## 2. O que já existe e é reaproveitado

| Recurso | Já existe | Falta |
|---|---|---|
| Listas | áreas por pessoa e por espaço (F2), `version` no compartilhado | o plugin `tool-lists` |
| Despensa pela foto | o caminho da voz: o canal baixa, chama uma ferramenta e manda o texto | o Telegram receber foto; `tool-vision` |
| Recados | `space.notify` → `owner.notify {to}` | guardar o recado, "visto", lembrete na próxima conversa, voz |
| Memória da família | o diário e a busca por área (`context` com `area: "familia"`, F2) | só o texto da persona e a rotina semanal (sem mecanismo novo) |

## 3. Componentes

### 3.1 `tool-lists` (novo, `tools/tool-lists`)
- Uma lista é um arquivo Markdown na área de quem pede: `listas/<nome>.md` (no `primary`,
  `workspace/listas/`; num espaço, `familia:compras` → `areas/familia/listas/compras.md`). O
  filesystem e o dono leem o mesmo arquivo; nada de banco novo.
- Cada item: `- [ ] leite — Ana, 15/12` (autoria e data, regra 7 da persona); feito: `- [x]`.
- Capacidades: `lists.add {list, items[], note?}` · `lists.done {list, items[]}` ·
  `lists.remove {list, items[]}` · `lists.show {list?}` (sem nome: as listas da área) ·
  `lists.find {query}` (procura em todas as listas das áreas de quem pede — "onde está o
  passaporte?" acha `- passaporte — gaveta do escritório` na lista `onde-esta`).
- Gravação com o lock e a escrita atômica do `Workspace` (sem perder o item de outra pessoa ao
  mesmo tempo). Itens repetidos não duplicam.
- Despensa, presentes e cardápio são **listas com nome** (`despensa`, `presentes-ana`,
  `cardapio`), sem código próprio; "cardápio → lista" é o assistente montando o cardápio e
  chamando `lists.add` em `compras` com o que não está na `despensa` (`lists.show despensa`).

### 3.2 Foto → texto (`tool-vision` novo + canais)
- `tool-vision` (novo): `tool.vision.describe {file, question?}` — descreve a imagem (e, para a
  despensa, lista os itens que vê). Mesmo padrão do `tool-audio`: OpenRouter, chave
  `OPENROUTER_API_KEY` (ambiente ou vault), modelo configurável (`MK8_VISION_MODEL`).
- Telegram: passa a receber fotos (hoje ignora). Como na voz: baixa a maior resolução para
  `.chat/photos/`, chama `tool.vision.describe`, apaga o arquivo e manda ao assistente
  `📷 (foto) <descrição>` + a legenda. No grupo, só como resposta ao Kiwi ou com menção na legenda
  (F3). O Discord recebe o mesmo pelo `Channel.java` (anexo de imagem), se for simples; senão fica
  para depois.
- O assistente não recebe imagem: `agent/` não muda.

### 3.3 Recados (`family` + canais)
- `space.notify` guarda o recado (`data/family/recados.json`: id curto, de, para, texto, quando,
  visto) e o entrega como hoje, com um "visto" a confirmar.
- **Confirmação de leitura**: `owner.notify` ganha um campo genérico opcional `ack` (um id). O
  canal mostra o aviso com um botão **👍 Visto** (Telegram, botão inline) ou a dica
  `/visto <id>` (console, Discord). Tocar/mandar publica `notice.ack {id, account}`; o `family`
  marca o recado como visto e avisa quem mandou: "✓ Ana viu seu recado".
- **Na próxima conversa**: o `family` passa a ouvir `chat.prompt`; quando a pessoa volta a falar e
  tem recado não visto com mais de 1 hora, recebe uma vez "📬 Você tem um recado de … ".
- **Por voz**: `space.notify {voice: true}` ("manda por voz pra Ana") → `owner.notify {voice}` → o
  canal fala o aviso com o seu `speaker` (o mesmo da resposta por voz). Sem `speaker`, vai em texto.
- `recado.list` (dela, pelo carimbo): "tenho recado?".

### 3.4 Memória da família e resumo semanal (persona; sem código novo)
- "Lembra que a vacina do Rex é em março" no grupo ou com "da família" → diário da área `familia`
  (`context.save` com `area`). "Quando é a vacina do Rex?" → `context.search` na área.
- "Quero um resumo da semana da família" → o assistente salva uma rotina semanal (`everyHours:
  168` ou um dia fixo) que busca o diário da semana na área, pede o texto ao `writer` e manda por
  `space.notify` ao espaço. Roda como quem criou (F2).

### 3.5 `assistant` (`mind.md`)
Listas (nomes padrão, autoria, "o que falta?"), foto da despensa ("📷 (foto)" → `lists.add despensa`
após confirmar), recados com voz e "visto", memória da família e o resumo.

### 3.6 Receitas
- `recipes/family.json` (novo): a curadoria da decisão 15 — sem `coder`, `creator`,
  `crypto-quote-tool`, `mcp`, `rss-news-tool`, `tool-compute`, `discord`; com `family`,
  `tool-lists`, `tool-vision`.
- `recipes/kiwi.json`: ganha `tool-lists` e `tool-vision` (úteis para quem usa sozinho); o `family`
  continua fora (decisão da F1: instala-se pelo installer).
- Versões dos plugins e das receitas acertadas aqui; **publicação só depois do merge**.

## 4. Passos evolutivos (cada um testado antes do próximo)

1. `tool-lists` + `ListsTests` (sozinho, sem carimbo; com carimbo, por área; concorrência; busca).
2. `tool-vision` + Telegram recebendo foto → `VisionTests` (com cliente HTTP falso) e
   `TelegramTests`.
3. Recados: `ack` no `owner.notify` (canais), `notice.ack`, lembrete no `chat.prompt`, voz →
   `FamilyTests` (F4: visto, próxima conversa, voz), `ChannelTests`.
4. `assistant` (`mind.md`) e as receitas; `RecipeTests`.
5. Todas as suítes, Smoke (Kiwi parado), docs (`family-design.md` §12, PLUGIN_MANUAL: `ack`,
   `notice.ack`), backup dos plugins, commit na `feat/family-f1`. Push só com o "sim".

## 5. Riscos

- **Custo da foto:** cada foto é uma chamada a um modelo de visão. Conta no orçamento como
  qualquer ferramenta; o tamanho é limitado (20 MB do Telegram, reduzida antes se preciso).
- **Botões do Telegram:** o plugin ainda não trata `callback_query`; entra só para o "Visto".
- **Listas grandes:** um arquivo por lista; acima de ~500 itens o `lists.show` resume (mostra os
  abertos primeiro).
- **Plugins novos fora do git** até a publicação, como os demais (backup na pasta de notas).

## 6. Decisões para o dono

1. **Foto vira texto no canal** (recomendado), como a voz: sem guardar a foto e sem mudar `agent/`.
2. **Listas como Markdown na área** (`listas/<nome>.md`) (recomendado), em vez de um banco.
3. **"Visto" por botão / `/visto`, e um lembrete único na próxima conversa** (recomendado).
4. **Resumo semanal = rotina salva a pedido**, sem mecanismo novo (recomendado).
5. **`tool-lists` e `tool-vision` também na receita `kiwi`**; o `family` continua fora dela
   (recomendado).
6. **Modelo de visão padrão**: qual modelo do OpenRouter usar (configurável depois por
   `MK8_VISION_MODEL`). Sugestão: o mesmo modelo principal do assistente, se ele aceitar imagem.
