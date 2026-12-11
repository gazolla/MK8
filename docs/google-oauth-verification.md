# Registrar o app "Kiwi" no Google (uma vez, para todos os usuários)

Objetivo: um cliente OAuth único do MK8. Depois de verificado, quem instala o plugin do Google Calendar
só clica no link, entra com a conta e permite: sem projeto, sem Branding, sem o aviso de "app não
verificado".

O escopo `https://www.googleapis.com/auth/calendar` é **sensível** (não restrito): a verificação não
exige auditoria de segurança paga. Prazo típico: de alguns dias a algumas semanas. Enquanto isso o app
já funciona para até 100 usuários, com o aviso.

## Antes: publicar a política de privacidade

A seção 5 de `https://mk8.tools/privacy` (âncora `#kiwi-google`) descreve o que o Kiwi faz com os dados
do Google, inclusive a frase de Uso Limitado que o Google exige. O código está pronto no repositório
`mk8-tools` (`HtmlRenderer.java`); falta commit e deploy.

## Passo a passo (na conta Google que vai "ser dona" do app)

1. **Projeto**: https://console.cloud.google.com/projectcreate, nome `MK8 Kiwi`.
2. **API**: https://console.cloud.google.com/apis/library/calendar-json.googleapis.com, **Ativar**.
3. **Domínio**: no https://search.google.com/search-console, adicione a propriedade de **domínio**
   `mk8.tools` (registro TXT no Cloudflare). Use a mesma conta Google.
4. **Branding** (https://console.cloud.google.com/auth/branding):

   | Campo | Valor |
   |---|---|
   | Nome do app | `Kiwi` |
   | E-mail de suporte | o seu |
   | Logo | 120×120 px, PNG (opcional, mas com logo a verificação também revisa a marca) |
   | Página inicial | `https://mk8.tools` |
   | Política de privacidade | `https://mk8.tools/privacy` |
   | Termos de uso | `https://mk8.tools/terms` |
   | Domínios autorizados | `mk8.tools` |
   | Contato do desenvolvedor | o seu e-mail |

5. **Público-alvo** (https://console.cloud.google.com/auth/audience): **Externo** → **Publicar app**.
6. **Acesso a dados** (https://console.cloud.google.com/auth/scopes): **Adicionar escopos** →
   `.../auth/calendar`. Cole a justificativa abaixo.
7. **Cliente** (https://console.cloud.google.com/auth/clients): **Criar cliente** → tipo **App para
   computador** → nome `Kiwi` (rótulo interno). "App para computador" é só a categoria do Google para um
   programa que roda na máquina do usuário e recebe o login em `127.0.0.1`, como o Kiwi no jbang; não
   precisa existir janela nem instalador. "Aplicativo da Web" exigiria um servidor público recebendo os
   logins. Me passe o **Client ID** e o **Client secret**: em apps de
   computador o Google não os trata como segredos (a proteção vem do PKCE), por isso eles podem ir no
   código do plugin.
8. **Verificação** (https://console.cloud.google.com/auth/verification): **Preparar para verificação**
   → confira os dados, cole o link do vídeo → **Enviar**. Responda os e-mails do Google pelo mesmo
   endereço.

## Justificativa do escopo (cole em inglês)

> Kiwi is an open-source personal assistant that each user runs on a computer or server they control (their PC or their own VPS)
> (https://github.com/gazolla/MK8). Its Google Calendar plugin lets the user manage their own calendar by
> chat: see the agenda, create events with guests and Google Meet links, reschedule or delete events,
> accept or decline invitations, and find free time. Because it creates, updates and deletes events and
> answers invitations, the read-only and events-only scopes are not enough: it also lists the user's
> calendars to merge them into one agenda and to move events between them, and queries free/busy for
> scheduling. All data stays on that machine; nothing is sent to the developer.

## Roteiro do vídeo (2–3 min, YouTube "não listado", em inglês ou com legenda)

O Google confere: o nome do app na tela de permissão, o **Client ID** visível na URL, e cada uso do
escopo.

1. **0:00** — Mostre o Kiwi rodando e diga: "Kiwi, an open-source assistant that runs on my computer."
2. **0:15** — No chat: "connect Google Calendar". Abra o link. **Mostre a barra de endereço** com o
   `client_id=...` e a tela de permissão com o nome **Kiwi** e o escopo da agenda. Clique em Permitir.
3. **0:45** — A página "Connected" e a mensagem do Kiwi com a agenda do dia.
4. **1:00** — "What do I have tomorrow?" → agenda (leitura).
5. **1:15** — "Schedule a 30-minute call with Ana tomorrow at 3pm with Meet" → mostre o evento criado
   no Google Agenda, com o link do Meet (escrita).
6. **1:35** — "Move it to 4pm", depois "delete it" (alteração e exclusão).
7. **1:50** — Aceite um convite pelo chat (resposta a convite) e "when am I free on Monday?"
   (free/busy).
8. **2:10** — "disconnect Google Calendar" → mostre em myaccount.google.com/permissions que o acesso
   sumiu.
9. **2:25** — Mostre a página https://mk8.tools/privacy, seção 5.

## Depois de aprovado (eu faço)

- O plugin passa a trazer o Client ID oficial: o onboarding vira só "clique no link e permita".
- O cliente próprio do dono continua como alternativa (`GOOGLE_OAUTH_CLIENT_ID` no cofre tem
  prioridade).
- README e o passo a passo atualizados.
