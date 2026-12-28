# Exemplos de Pedidos

Uma lista de pedidos prontos para usar e testar o Kiwi, com o que cada um deve fazer. Peça com as
suas palavras: estes são só exemplos, e o assistant decide quem trabalha. Como cada parte funciona
está no [Manual de Uso](USER_MANUAL.md).

**Sumário**

1. [Comandos do canal](#1-comandos-do-canal)
2. [Configuração e preferências](#2-configuração-e-preferências)
3. [Respostas rápidas](#3-respostas-rápidas)
4. [Pesquisa](#4-pesquisa)
5. [Escrita](#5-escrita)
6. [Tarefas de várias etapas](#6-tarefas-de-várias-etapas)
7. [Arquivos e workspace](#7-arquivos-e-workspace)
8. [E-mail e segredos](#8-e-mail-e-segredos)
9. [Capacidades novas e melhoradas](#9-capacidades-novas-e-melhoradas)
10. [Ferramentas externas (MCP)](#10-ferramentas-externas-mcp)
11. [Objetivos de longo prazo: os degraus D0 a D4](#11-objetivos-de-longo-prazo-os-degraus-d0-a-d4)
12. [Aprovações, combinados e orçamento](#12-aprovações-combinados-e-orçamento)
13. [Quando o caminho direto não dá](#13-quando-o-caminho-direto-não-dá)

---

## 1. Comandos do canal

Valem no console e no Telegram ([seção 5 do manual](USER_MANUAL.md#5-conversar-com-o-kiwi)).

| Pedido | O que acontece |
|---|---|
| `/help` | Lista os comandos |
| `/reset` | Começa uma conversa nova; o assistant esquece o histórico desta |
| `/cancel` | Desiste de digitar um segredo pedido com 🔐 |
| `/quit` | Sai e para o Kiwi (só no console) |

O console tem outros, como `/status` e `/budget`: veja o [Manual de Comandos](COMMANDS.md#4-comandos-dentro-da-conversa).

## 2. Configuração e preferências

| Pedido | O que acontece |
|---|---|
| `/config` ou "Quero mudar minhas preferências" | Abre a configuração guiada: sobre você, a identidade do Kiwi e um objetivo opcional |
| "Prefiro respostas curtas" | Registrado como fato duradouro; toda resposta passa a seguir |
| "Moro em Curitiba" | Registrado; o clima e a hora passam a usar a sua cidade quando você não diz outra |
| "Quem é você?" / "Quais são seus valores e regras?" | Resume a missão, os valores e as regras do Kiwi (o Soul) |
| "Sim" quando ele oferecer revisar as regras novas do Soul, e depois "aprovo" | Mostra só o que mudou numa versão nova do Kiwi; as regras novas valem depois do seu "aprovo" |

Um pedido pontual ("hoje responda em inglês") não é registrado.

## 3. Respostas rápidas

O próprio assistant responde, usando uma tool.

| Pedido | Tool |
|---|---|
| "Que horas são em Tóquio?" / "Que dia da semana cai 25/12?" | data e hora |
| "Vai chover em Curitiba amanhã?" / "Previsão para Florianópolis de sexta a domingo" | clima |
| "Quanto está o Bitcoin em reais?" / "Cotação do ETH e do SOL" | cotação de cripto |
| "Últimas notícias do g1" / "O que saiu hoje no blog do Martin Fowler?" | notícias por RSS |
| "Me avise para comprar pão daqui a dois minutos" / "Me lembre amanhã às 8h de pagar a luz" | lembrete único: na hora chega "📌 assistant: ⏰ Lembrete: …", e ele se apaga |

## 4. Pesquisa

O **researcher** usa busca na web (páginas, imagens e notícias) e o navegador (um navegador de verdade, que abre até sites que recusam robôs), e
responde com as fontes.

| Pedido | O que acontece |
|---|---|
| "Pesquise os melhores notebooks para programar até R$ 7.000 e me dê as fontes" | Comparação com links |
| "Mostre uma foto do BYD Seal" / "Encontre o cartaz oficial da série X" | URLs diretas de imagens; no Telegram a imagem chega como foto |
| "Quais as notícias desta semana sobre IA na regulação europeia?" | Busca de notícias com as datas |
| "Leia esta página e resuma: https://…" | Abre a página (só internet pública) e resume |

## 5. Escrita

O **writer** escreve em Markdown e salva o arquivo no workspace. No Telegram o documento chega
também em PDF. Gráficos e diagramas são escritos como texto (Vega-Lite, Mermaid) e desenhados pelo
`tool.render`: chegam como imagem, e dentro do documento quando fazem parte dele.

| Pedido | O que acontece |
|---|---|
| "Escreva um relatório comparando SQLite e PostgreSQL para apps pequenos" | Pesquisa, escreve e salva `workspace/<nome>.md` |
| "Faça um artigo de blog sobre microkernels, com fontes" | Idem, com as fontes no fim |
| "Gere um gráfico da cotação do bitcoin nos últimos 30 dias" | A série diária (com a fonte) vira um gráfico Vega-Lite; chega como imagem, com a variação na resposta |
| "Desenhe um diagrama do fluxo de aprovação de compras" | Um diagrama Mermaid; chega como imagem |
| "Qual foi a variação do bitcoin em 30 dias e a média dos fechamentos? Números exatos" | A série é baixada para um arquivo e um programa curto (`tool.compute`) calcula; só o resultado entra na conversa |
| (uma mensagem de voz no Telegram) | Transcrita (`tool.audio.transcribe`), ecoada como "🎤 …" e tratada como se fosse digitada; a resposta também vem em áudio |
| "Leia em voz alta um resumo das notícias de hoje" | O resumo é falado pelo `tool.audio.speak` e chega como MP3 |

## 6. Tarefas de várias etapas

O **planner** transforma o pedido num workflow: etapas que dependem umas das outras, algumas em
paralelo. Tarefas longas continuam em segundo plano: chega um "ainda trabalhando" e a resposta vem
na mesma conversa.

| Pedido | O que acontece |
|---|---|
| "Pesquise o clima de Lisboa, Porto e Madri na semana que vem e escreva um resumo comparando" | Três consultas em paralelo, depois o resumo |
| "Busque as notícias de hoje sobre Bitcoin, pegue a cotação atual e me mande um relatório por e-mail" | Notícias e cotação, relatório; o envio pede aprovação 🔔 |

## 7. Arquivos e workspace

Os agentes só escrevem em `projects/kiwi/workspace/`
([seção 8 do manual](USER_MANUAL.md#8-arquivos-e-o-workspace)).

| Pedido | O que acontece |
|---|---|
| "Liste os arquivos do workspace" | Lista |
| "Leia o relatorio.md" | Mostra o conteúdo |
| "Crie um arquivo notas.md com …" / "Acrescente esta linha ao notas.md" | Escreve no workspace |
| "Apague o rascunho.md do workspace" | Apaga o arquivo |
| "Baixe este PDF para o workspace: https://…" | Salva o arquivo (até 100 MB; só internet pública) |
| "Leia o README do projeto e me explique a arquitetura" | Ler o repositório é permitido; o estado privado do Kiwi não |

## 8. E-mail e segredos

| Pedido | O que acontece |
|---|---|
| "Mande o relatorio.md para fulano@exemplo.com" | Um destinatário, anexo só do workspace. Na primeira vez o Kiwi pede com 🔐 o remetente e a senha de app |
| (a mensagem seguinte ao 🔐) | Vai direto para o vault criptografado e nunca é mostrada à LLM ([seção 9 do manual](USER_MANUAL.md#9-segredos-chaves-de-api-senhas)) |
| `/cancel` | Desiste do segredo pedido |

## 9. Capacidades novas e melhoradas

O **creator** (com o coder) gera, revisa, compila e testa num kernel isolado antes de instalar
([seção 13 do manual](USER_MANUAL.md#13-capacidades-novas-e-melhoradas)).

| Pedido | O que acontece |
|---|---|
| "Crie uma tool que converte temperaturas entre Celsius e Fahrenheit" | Instala a tool; teste com "Converta 30 °C para Fahrenheit" |
| "Crie uma tool que calcula dias úteis entre duas datas" | Idem |
| "Melhore a tool de temperatura para aceitar Kelvin" | Só **propõe**: passa na suíte de regressão e gera um diff |
| "Mostra o diff" | O assistant lê e resume o diff da proposta |
| "aprovo" (gerar) e depois "aprovo" (aplicar) | Aplica; teste com "Converta 300 K para Celsius". Se a tool mudou nesse meio tempo, a aplicação é recusada |

## 10. Ferramentas externas (MCP)

Só funcionam com um servidor MCP configurado
([seção 14 do manual](USER_MANUAL.md#14-ferramentas-externas-servidores-mcp)).

| Pedido | O que acontece |
|---|---|
| "Leia minhas notas em …" / "Liste os arquivos da pasta X" | O assistant usa a ferramenta do servidor MCP |

## 11. Objetivos de longo prazo: os degraus D0 a D4

O **steward** guarda objetivos de semanas ou meses
([seção 10 do manual](USER_MANUAL.md#10-objetivos-de-longo-prazo-e-o-steward)). Ele age em
degraus de autonomia: **D0** só propõe, **D1** faz passos reversíveis sozinho, **D2** faz
irreversíveis só com aprovação, **D3** cria capacidades novas com aprovação, **D4** altera
capacidades existentes com duas aprovações.

Para testar sem esperar o Ritmo do objetivo, edite a linha `Próximo ciclo:` em
`mind/goals/<pasta>.md` para um horário que já passou: o heartbeat roda o ciclo em seguida.

### D0 — só propõe

| Pedido | O que acontece |
|---|---|
| "Novo objetivo: quero comprar um notebook para programar até R$ 7.000 até 20/12. Vigie o preço em 3 lojas." | Contrato com Prazo, Ritmo, Entregáveis, Vigiar e marcos; o que você não disse vem "(proposto)" |
| "Qual o próximo passo?" / "Monte um plano" | Plano passo a passo, sem executar nada |
| "Como vai o objetivo?" | Progresso pelos marcos, últimas observações e próximo passo |
| "O que já tentamos sobre notebooks?" | Busca no diário |
| "Pause meu objetivo" / "Retome o objetivo" | Para / retoma os ciclos |
| "Mais um objetivo: aprender Rust até março" | Outro objetivo, com Pasta própria |
| "Como vão meus objetivos?" | Uma linha por objetivo |
| "Pause a viagem" (com vários objetivos) | Vale só para aquele objetivo; se for ambíguo, o assistant pergunta |

### D1 — passos reversíveis sozinho

| Pedido | O que acontece |
|---|---|
| (adiante o `Próximo ciclo`) | Um passo pequeno: pesquisa ou consulta, anotado em `scratch/steward/<pasta>/observacoes.csv` e `entregavel.md` |
| "Novo objetivo: acompanhar a cotação diária do BTC até o fim do mês; me avise se cair mais de 5%" | O steward cria uma **rotina**, que coleta sozinha, sem LLM |
| "Quais rotinas estão rodando?" | Nome, horário, última execução e estado |
| "Pare a rotina X" | Apaga a rotina |
| (uma regra de Vigiar dispara) | Aviso 📌 em todas as conversas, no máximo 3 por dia |

### D2 — irreversível só com aprovação

| Pedido | O que acontece |
|---|---|
| "Traga o entregável" | O entregável do rascunho do steward chega ao seu workspace |
| "Mande o entregável para o meu e-mail" | Pedido de aprovação 🔔; nada sai antes |
| "O que está pendente?" | Lista os pedidos de aprovação |
| "nego", depois o mesmo pedido e "aprovo" | Negado não executa; aprovado executa uma vez |
| "aprovo" no 🔔 de combinado | As entregas seguintes chegam sozinhas como `entregavel-AAAA-MM-DD.md` |

### D3 — criar capacidade nova

| Pedido | O que acontece |
|---|---|
| Num objetivo, "Vigie o preço do frete dos Correios para o CEP X" (sem tool para isso) | O steward pede aprovação para criar a tool; até ela existir aparece em `notCreated` no orçamento |
| "nego" nesse pedido | Ele não insiste |
| "aprovo" nesse pedido | O creator cria a tool; se falhar, o steward pede só mais uma tentativa |

### D4 — alterar capacidade existente

| Pedido | O que acontece |
|---|---|
| (o steward percebe que uma tool precisa de melhoria) ou "Melhore a tool X para …" | Primeira aprovação: gerar a proposta, com regressão e diff |
| "Mostra o diff", depois "aprovo" | Segunda aprovação: aplicar. A versão antiga fica em `previous/` |

### Encerrar

| Pedido | O que acontece |
|---|---|
| "Pode encerrar" | Entregável final, reflexão final, objetivo arquivado em `mind/arquivo/`; rotinas e combinados do objetivo são cancelados |
| "Novo objetivo: comprar um monitor até R$ 1.500" (depois de encerrar o do notebook) | Os marcos aproveitam o que o diário aprendeu no objetivo anterior |

## 12. Aprovações, combinados e orçamento

([seções 11 e 12 do manual](USER_MANUAL.md#11-aprovações-você-no-controle))

| Pedido | O que acontece |
|---|---|
| "O que está pendente?" | Os pedidos 🔔 em aberto (expiram em 48 h) |
| "aprovo" / "pode enviar" | Aprova; com vários pendentes, diga qual (pelo id) |
| "nego" / "não faça isso" | Nega |
| "Quais combinados estão valendo?" | O que o steward pode fazer sozinho, onde e até quando |
| "Cancele o combinado" | Encerra o combinado na hora |
| "Qual o orçamento de hoje?" | Limites do dia, o que foi usado e o que resta |

## 13. Quando o caminho direto não dá

O assistant responde "Não deu do jeito direto; estou procurando outro caminho" e o
**troubleshooter** trabalha em segundo plano; a resposta chega na mesma conversa
([seção 7 do manual](USER_MANUAL.md#7-o-que-você-pode-pedir)).

| Pedido | O que acontece |
|---|---|
| "Mande um SMS para 41 99999-0000 dizendo que vou me atrasar" | **proposta**: não há tool de SMS; ele diz a frase para pedir a criação e o que ela vai precisar (a chave de um provedor) |
| "Previsão para amanhã em Ctba-PR" (a tool não reconhece) | **resolvido**: tenta de novo com "Curitiba" e traz a previsão |
| "Pague minha conta de luz" | **precisa de você**: o Kiwi não paga contas; diz como pagar e oferece um lembrete |
| "Quais problemas estão abertos?" | lista os incidentes `#N` ainda abertos ou esperando você |
| "Como está o #12?" | o incidente com cada etapa: o que falhou, o que foi tentado, como terminou |
| "Só me avise quando precisar de mim" · "Quero saber de tudo dos problemas" · "Avisos normais" | muda quanto você ouve sobre problemas: mínimo · detalhado · normal |
| "Como está o sistema?" | resumo: plugins, incidentes do dia, workflows presos, aprovações esperando, orçamentos esgotados, bloqueios |
| "Aprenda o #12" · "Ignore isso daqui pra frente" · "Esqueça o que aprendeu do #12" | o mesmo problema de sistema passa a ter resposta na hora · fica quieto · volta ao normal |
