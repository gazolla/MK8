# F7 — modo criança: plano

Status: **implementado** (15/12/2026), com as 5 recomendações aprovadas; resultado e desvios em
`family-design.md` §15. Segue na branch `feat/family-f1`.
Escopo, pelo §3 (Fase 4) do desenho: perfil infantil; sem gasto, instalação ou envio externo;
horário de silêncio; aprovações para o responsável.

## 1. Os mesmos princípios

1. **O código só conhece contratos genéricos.**
   - "Criança" é um papel do plugin `family`.
   - O kernel, os canais e o `context` só veem campos genéricos do principal: `deny`, `quiet`,
     `guidance` e `denyNote`.
   - Nenhum deles sabe o que é criança, nem lê o papel.
2. **O kernel aplica a regra.**
   - O que a criança não pode fazer é recusado no `AccessInterceptor`, antes de chegar ao plugin.
   - É o mesmo lugar do `guarded`: o modelo não tem como contornar.
3. **Sem o `family`, nada muda.** Sem política, não há principal e nenhum campo novo entra em jogo.
4. `Kernel.java` e `agent/` não mudam.

## 2. O que já vale para uma criança sem mudar nada
- **Ela não é `guarded`.** Instalar, mexer em chaves da casa, aprovar e cuidar das pessoas e dos
  espaços já são recusados no kernel (F1).
- **Os avisos do sistema e as aprovações do orçamento vão para quem tem `notices`.** São os
  admins: os pais, num caso comum.
- **Os dados dela são dela (F2).** O espaço pessoal, o diário e os arquivos; no grupo, nada pessoal
  (F3).
- **O orçamento já é por pessoa (F2).** Ela não esgota o da casa.

## 3. O que muda

### 3.1 `family`: o papel `crianca`
- **Novo papel `crianca`, ao lado de `admin` e `membro`:**
  - `person.add`, `person.invite` e `person.update` aceitam `role: "crianca"`;
  - uma criança nunca é admin.
- **Campos novos da pessoa** (só um admin muda; `person.update` já é `guarded`):
  - **`guardians`:** os ids dos responsáveis. Por padrão, quem a adicionou ou convidou. Precisam
    dividir um espaço com ela.
  - **`quiet`:** o horário de silêncio, por exemplo `"21:00-07:00"`. Por padrão vem da config
    `childQuiet`.
  - **`deny`:** os grupos de capacidades vetados. Por padrão `["external"]`; o responsável pode
    acrescentar `"web"`.
  - **`born`:** opcional, `yyyy-MM-dd`. Dá a idade, que ajusta a linguagem.
- **O que entra no principal da criança na `access.policy`:**
  - `deny`, `quiet`;
  - `guidance`: um texto curto para quem fala com ela (§3.4), tirado da config `childGuidance`, com
    a idade;
  - `denyNote`: "peça para Ana ou Gazolla", com os nomes dos responsáveis.
- **Para um adulto, a política não muda.**

### 3.2 Kernel: `AccessInterceptor` recusa por grupo de capacidades (genérico)
- **Regra nova:** um principal com `deny: [tag…]` não chama, de uma conversa, nenhuma capacidade
  cujas `tags` no manifesto incluam uma dessas.
  - As tags vêm dos manifestos, pelo mesmo scan que já lê o `guarded`.
  - A recusa é um `capability.error` que diz o que foi recusado e acrescenta o `denyNote` do
    principal.
- **Sem conversa** (uma rotina, um plugin), segue como sempre.
- **No grupo:** o carimbo reduzido de quem está no grupo (F3) mantém o `deny`, ou seja, o veto vale
  lá também.
- **O que não muda:** `deny`, `quiet`, `guidance` e `denyNote` não entram no carimbo como regra
  (entram só como campos genéricos, igual a `home` e `areas`), e o kernel não lê o `quiet`.
- **Por que no kernel e não em cada plugin:** é o único ponto por onde todo pedido passa. Um
  plugin novo que envia para fora só precisa se marcar.

### 3.3 Manifestos: as tags `external` e `web`
- **`external`: envia algo para fora da casa, em nome de alguém.**
  - `tool.email.send`;
  - `tool.gmail.send`, `reply`, `forward` e `unsubscribe`;
  - `tool.calendar.create`, `update`, `delete` e `respond` (convidam ou avisam outras pessoas).
  - Os três plugins têm versões ainda não publicadas (1.2.0, 1.1.0 e 1.1.0), que acumulam a
    mudança.
- **`web`: lê a internet aberta.**
  - `tool.browser.fetch`, `tool.search.query` e `tool.rss.fetch`.
  - Esses plugins estão publicados, então sobem de versão menor: `tool-browser`, `tool-search`,
    `rss-news-tool`.
- **Fica fora:** `system.telegram.send` e `system.discord.send`, porque ficam nas conversas de quem
  pede (V4).
- **`PLUGIN_MANUAL`** (en/pt): as duas tags como convenção. Quem envia para fora se marca
  `external`.

### 3.4 `context`: a orientação junto do perfil
- **O principal pode trazer `guidance`**, um campo genérico.
- **O `context` mostra esse texto no começo do perfil dela,** no `context.status` e no
  `context.load {scope: user}`.
  - É assim que o assistente o recebe hoje, e `agent/` não muda.
  - O texto não fica gravado no `User.md`: sai da política, então muda quando o admin muda a
    pessoa.
- **Texto padrão** (config `childGuidance` do `family`, em pt):
  - linguagem para a idade;
  - nada de conteúdo adulto ou assustador;
  - não pedir nem guardar dados pessoais (endereço, escola, fotos);
  - em assunto sério (saúde, medo, alguém que a incomoda), acolher e sugerir falar com os
    responsáveis, que ela nomeia;
  - nunca segredos com estranhos.

### 3.5 Canais: o horário de silêncio
- **O canal já aplica a política.** Com o `quiet` do principal, uma mensagem dela nesse horário
  recebe uma linha ("🌙 Hora de descansar — eu volto às 07:00") e não vai ao assistente.
  - A conta é só do `Channel.java`, compartilhado por Telegram, Discord e console.
  - O horário é o do relógio da máquina.
- **Os avisos para ela continuam chegando** (remédio, rodízio, recado): quem os agenda é um
  responsável.
- **No grupo:** no horário dela, a mensagem dela também não vai ao assistente. Os outros seguem
  normalmente.

### 3.6 Aprovações para o responsável
- **Quando algo é recusado,** a recusa traz o `denyNote`.
- **O assistente** (`mind.md` §10) oferece mandar um recado (`space.notify`, F4) ao responsável:
  "a Bia quer mandar um e-mail para a professora: …". O recado chega com 👍 *Visto*, e o
  responsável faz o envio se quiser.
- **Executar o pedido dela em nome do responsável** (aprovar e rodar) fica para depois (§7,
  decisão 3).

### 3.7 Assistente (`mind.md` §10)
- Quando há orientação no perfil, seguir a orientação.
- Uma recusa com `denyNote` vira a oferta de recado.
- Nunca ensinar a contornar um veto.

### 3.8 Receitas
- **`family` 1.0.0** (acumula): o próprio plugin, sem item novo.
- **`kiwi` 1.1.0** (acumula): `tool-browser`, `tool-search` e `rss-news-tool` nas versões novas.
- **Plataforma MK8 1.0.3** (acumula): o `AccessInterceptor`.

## 4. Testes

**`FamilyTests` (F7)**, com o kernel, o `family`, o canal e o `context` reais, e a Bia, de 9 anos,
como criança:
- **V24:** a Bia não envia e-mail (`tool.email.send` é recusado no kernel, com "peça para…"); a
  Ana, adulta, envia.
- **V25:** no grupo, o veto dela continua valendo.
- **V26:** com `deny` `["external", "web"]`, `tool.search.query` também é recusado; sem conversa
  (rotina), segue.
- **V27:** no `quiet`, a mensagem dela recebe a linha 🌙 e não vai ao assistente; fora do horário,
  vai; um aviso para ela no `quiet` chega.
- **V28:** o perfil dela vem com a orientação (e a idade); o da Ana não; a orientação muda com o
  `person.update` sem reiniciar.
- **V29:**
  - a criança não vira admin;
  - um responsável precisa dividir um espaço com ela;
  - só um admin muda `deny`, `quiet` e `guardians`;
  - o recado dela ao responsável chega.

**Outros testes:**
- **`AccessTests`:** `deny` por tag, com scan dos manifestos e mensagem.
- **`ChannelTests`:** o `quiet`, cruzando a meia-noite.
- **Validação final:** todas as suítes; o Smoke com a receita publicada no lugar e backup completo
  antes.

## 5. Decisões para o dono

1. **O veto por tag no `AccessInterceptor`** (`deny` no principal + `tags` dos manifestos), em vez
   de cada plugin conferir o papel. *Recomendo: sim*, porque é a única forma de valer para
   qualquer plugin, inclusive os futuros, sem que eles conheçam a família.
   - É a terceira mudança no interceptor (depois de F1 e F2).
   - `Kernel.java` continua intocado.
2. **O padrão da criança é vetar só `external`; `web` é opcional, por criança.** *Recomendo:
   sim*: a busca ajuda na escola, e o responsável decide.
3. **Aprovação = recado ao responsável,** que faz o pedido ele mesmo. Fica para depois "aprovar e
   rodar em nome dela". *Recomendo: sim*, porque cobre o caso com o que já existe (F4) e não abre
   um caminho de execução delegada.
4. **No silêncio, só a conversa dela pausa; os avisos para ela continuam.** *Recomendo: sim*,
   porque remédio e rodízio são marcados por um adulto.
5. **O responsável não lê as conversas nem os arquivos da criança** (decisão 4 do desenho vale
   para ela). *Recomendo: sim* nesta fase. Um resumo só de metadados (quantas conversas, o que foi
   recusado) pode vir depois, se pedirem.
