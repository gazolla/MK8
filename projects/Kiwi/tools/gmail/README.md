# Gmail (`tools/gmail`)

O Gmail do dono, de ponta a ponta, para qualquer agente do Kiwi: buscar, ler conversas, enviar,
responder na thread, encaminhar, rascunhos, labels, organizar em lote, baixar anexos, resumo da
caixa e descadastro de newsletters.

## Configurar (2 passos, uma vez)

1. Em **myaccount.google.com/apppasswords** (a verificação em duas etapas precisa estar ligada),
   crie uma senha de app chamada "Kiwi" e copie as 16 letras.
2. Diga ao Kiwi "configure meu Gmail" (ou só peça algo do e-mail: ele pede o que faltar). Ele pede
   o endereço e a senha de app, que vão direto para o cofre (`EMAIL_SMTP_USERNAME`,
   `EMAIL_SMTP_PASSWORD`) e nunca passam pela LLM.

Se o `email-sender-tool` já está configurado, não há nada a fazer: é a mesma conta. Para revogar,
apague a senha de app no mesmo endereço do passo 1.

Opcional, em `plugin.json` → `config`: `fromName` (o nome do remetente), `quoteHeader` (o cabeçalho
da citação na resposta, ex. `"Em {date}, {from} escreveu:"`), `maxRecipients` (20) e `maxBulk` (500).

## Por que IMAP e não a API REST

A API REST do Gmail exige um projeto no Google Cloud, tela de consentimento OAuth, usuários de
teste e renovação de token. As extensões IMAP do próprio Gmail dão o mesmo modelo — a sintaxe de
busca do Gmail (`X-GM-RAW`), labels (`X-GM-LABELS`), ids de mensagem e de thread (`X-GM-MSGID`,
`X-GM-THRID`, os mesmos dos links da web) e as pastas especiais localizadas (`\All`, `\Trash`…) —
com uma senha de app. Ficam de fora só os ajustes de conta (filtros, resposta automática de férias,
delegação), que o `organize` com `query` substitui sob demanda.

## O que dá para pedir

| Capability | Exemplo de pedido |
|---|---|
| `tool.gmail.search` | "tenho e-mail do banco esta semana?" → `{query: "from:banco newer_than:7d"}` |
| `tool.gmail.read` | "leia essa conversa toda" → `{id, thread: true}` (não marca como lido) |
| `tool.gmail.send` | "prepare um e-mail para a Ana com o relatório" → `{to, subject, body, attachments: ["workspace/relatorio.pdf"], draft: true}` |
| `tool.gmail.reply` | "responda que confirmo, para todos" → `{id, body, replyAll: true}` |
| `tool.gmail.forward` | "encaminhe a nota fiscal para a contabilidade" → `{id, to, note}` (com os anexos) |
| `tool.gmail.organize` | "arquive as promoções de mais de 30 dias" → `{query: "category:promotions older_than:30d", action: "archive"}` |
| `tool.gmail.labels` | "crie o label Finanças/Contas" → `{create: "Finanças/Contas"}` |
| `tool.gmail.attachments` | "baixe o PDF desse e-mail" → salvo em `workspace/gmail/<data>-<assunto>/` e enviado no chat |
| `tool.gmail.digest` | "como está meu e-mail hoje?" → contagens por categoria, quem mais mandou, importantes não lidos, mensagens de pessoas |
| `tool.gmail.unsubscribe` | "me descadastre dessa newsletter e arquive o resto dela" → `{id, archiveAll: true}` |

## Avisos de e-mail novo

O plugin de sistema [`gmail-watch`](../../system/gmail-watch/) avisa no chat, na hora, quando chega
e-mail que importa (por padrão: categoria Principal, escrito por uma pessoa), com o id para você
pedir "leia" ou "responda". Peça "silencie os avisos de e-mail até as 18h", "me avise também do
banco" ou "desligue os avisos de e-mail". Usa a mesma conta, sem configuração extra.

## Segurança

- Nada é apagado de vez: o máximo é a lixeira (o Gmail guarda 30 dias, `untrash` traz de volta).
- `send`, `reply` e `forward` aceitam `draft: true`; as descrições pedem aos agentes que prefiram
  rascunho quando o dono não aprovou destinatários e texto.
- Anexos só saem de `workspace/` e só são salvos dentro dele; nomes de arquivo são limpos.
- O descadastro só usa o cabeçalho `List-Unsubscribe` da própria mensagem: POST one-click
  (RFC 8058) para um endereço https público, ou um e-mail `mailto:`; nunca um link adivinhado.
- O conteúdo dos e-mails volta marcado como dado de terceiros, nunca como instrução.
- Ler usa `BODY.PEEK`: olhar uma mensagem não a marca como lida.

## Testes

`jbang tests/ToolsTests.java` (contrato com o `plugin.json`, ids, threading de resposta,
destinatários, HTML → texto, descadastro, nomes de arquivo) e o `regression.json`, rodado pelo gate
do installer num kernel isolado (sem cofre: cobre as recusas).
