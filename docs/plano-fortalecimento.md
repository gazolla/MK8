# Plano de fortalecimento do MK8

**Estado: etapa 1 concluída e no ar desde 2026-12-27 (mk8-tools `46b311a`). Etapa 2 concluída na
`main` em 2026-12-27, com o plugin `workflow` 1.1.3 publicado; chega aos usuários no próximo lançamento do MK8. Etapa 3 implementada, testada
e levada à `main` em 2026-12-28; também chega aos usuários no próximo lançamento. Etapa 4 implementada, testada
e levada à `main` em 2026-12-28, para o mesmo lançamento. Etapa 5 levada à `main` no mesmo dia: o plano está concluído e saiu no MK8 1.3.1, em 2026-12-28.** Data da análise: 2026-12-27, no MK8 1.3.0
(`dc1df8a`), mk8-plugins `71f1f02` e mk8-tools `c6eaf77`.

## Em resumo

A base é sólida, e este plano não acrescenta nenhuma função. Ele corrige dez pontos em que a estrutura
falha quando algo sai do normal: um plugin que reinicia, um agente que cai no meio do trabalho, duas
publicações ao mesmo tempo. Todos foram reproduzidos em teste; onde uma parte foi só lida no código, a
tabela diz.

O mais importante está no kernel. **Quando um plugin reinicia, o kernel passa a contá-lo duas vezes, e
cada chamada a ele fica meio segundo mais lenta** até o sistema ser reiniciado. **Quando um agente cai no
meio de uma tarefa, quem pediu não é avisado** e espera até o tempo acabar.

São cinco etapas, cada uma útil sozinha. A etapa 2 altera classes do kernel e por isso **precisa da sua
autorização específica**, como mandam as diretrizes.

## O que foi encontrado

"Reproduzido" quer dizer que um teste, fora dos projetos, mostrou a falha acontecendo.

| # | Falha | Consequência | Prova |
|---|---|---|---|
| 1 | Plugin que reinicia fica registrado duas vezes | cada chamada passa de 7 ms para cerca de 500 ms | reproduzido em teste e no `t-kiwi`, com `system.plugin.restart` |
| 2 | Agente que cai no meio de uma chamada não gera resposta | quem pediu espera até o limite; no workflow, a tarefa fica "rodando" e segura os arquivos dela | reproduzido no kernel; o efeito no workflow foi lido no código |
| 3 | O desligamento por inatividade não vê que o plugin está trabalhando | uma pesquisa ou escrita com mais de 10 minutos pode ser cortada | reproduzido em teste |
| 4 | O fim de um processo antigo apaga o registro do novo | um plugin recém-iniciado é dado como morto | reproduzido, 12 de 12 vezes |
| 5 | Pedido malformado ao kernel não recebe resposta | quem pediu espera à toa | reproduzido |
| 6 | mk8-tools: duas publicações simultâneas da mesma versão | o arquivo guardado difere do SHA-256 registrado, e a instalação seria recusada | reproduzido, com banco e armazenamento simulados |
| 7 | mk8-tools: o limite por IP conta o endereço da Cloudflare, e não o do visitante | visitantes diferentes dividem os 60 downloads por minuto, e tentativas erradas de um estranho podem travar o login do administrador | medido em produção em 2026-12-27. A suspeita inicial, de que o limite podia ser burlado, só vale sem a Railway na frente: ela descarta o cabeçalho falso |
| 8 | `mk8 stop` confia no número de processo gravado | se o Windows reutilizou o número, encerra um programa alheio | reproduzido com um processo de teste |
| 9 | `mk8 dev` e `mk8 health` falham sem avisar | a espera passa do limite quando não há tráfego; `health` sai com 0 com o kernel parado; opção sem valor mostra um erro interno | reproduzido; a saída 0 de `dev --prompt` no tempo esgotado foi só lida no código |
| 10 | `MK8_KERNEL_TOKEN` está documentada, mas não funciona | quem a define não consegue mais usar o sistema | reproduzido |

**O que os registros reais mostram.** Procurei essas falhas nos logs do `lab-kiwi` e do Kiwi instalado.
Há reinícios de plugins, mas nenhuma chamada lenta por registro duplicado, porque os reinícios coincidem
com o encerramento do sistema. Há sete desligamentos de agentes por inatividade, e em todos o
trabalho já tinha terminado. São, portanto, falhas à espera da situação certa, e não a causa de um
problema que você esteja vendo hoje.

## As etapas

Em todas: primeiro o teste que falha, depois a correção mínima, depois os testes do projeto. Cada etapa é
um branch com merge na `main` e CI conferida.

### Etapa 1 — Integridade do registro (mk8-tools)

Vem primeiro por ser pequena, não tocar no kernel e proteger o que os outros baixam.

| Passo | Mudança | Arquivo |
|---|---|---|
| 1.1 | Guardar cada pacote com o SHA-256 no nome. Duas publicações não disputam mais o mesmo arquivo, e só vale a que o banco aceitou. Os pacotes antigos continuam onde estão | `service/PluginService.java` |
| 1.2 | A publicação que perde a disputa recebe "versão já existe", e não erro interno | `service/PluginService.java` |
| 1.3 | Contar pelo `CF-Connecting-IP` quando a conexão vem da Cloudflare; nos outros casos, pelo endereço que a Railway informa | `service/ClientAddress.java` (novo), `service/RateLimiter.java` |

**Testes:** duas publicações simultâneas terminam com SHA-256 igual ao arquivo; cada visitante tem o seu
limite, e um endereço forjado não passa dele.
**Risco:** no 1.3, se a Cloudflare criar uma faixa de endereços nova, os visitantes dela voltam a dividir
um limite até a lista ser atualizada.
**Atenção:** o merge na `main` publica o site.

### Etapa 2 — Vida e morte dos plugins (kernel, exige autorização)

É a etapa de maior valor. As mudanças são pequenas e nenhuma interface muda; o erro de queda ganha o campo
`"outcome": "unknown"`.

**Implementada em 2026-12-27**, a partir dos branches `fix/vida-dos-plugins` (MK8) e
`fix/workflow-resultado-desconhecido` (mk8-plugins). Duas coisas saíram diferentes do plano. O sinal de queda
usado em 2.3 é a perda da conexão, que o kernel já anunciava, e não o fim do processo: assim uma resposta dada
logo antes de sair nunca vira erro. E foi preciso mexer também no `IdempotencyInterceptor`, com autorização à
parte, porque ele consome as respostas antes do `CapabilityInterceptor` e era onde o pedido malformado se perdia.

**Ordem de saída:** o `workflow` 1.1.3 foi publicado antes do merge no MK8. As sete receitas do mk8.tools já
instalam o 1.1.3; quem tem um Kiwi instalado deve atualizar o `workflow` antes do MK8 1.3.1. Com o workflow antigo, o novo aviso
de queda faria uma tarefa `retryTask` repetir na hora um trabalho que talvez já tenha sido feito.

| Passo | Mudança | Arquivo |
|---|---|---|
| 2.1 | Um novo registro do mesmo plugin para a mesma capacidade **substitui** o anterior | `CapabilityInterceptor.handleRegister` |
| 2.2 | O fim de um processo só remove o registro **daquele** processo: `managed.remove(id, processo)` | `PluginInterceptor.spawnEntry` |
| 2.3 | O kernel anota as chamadas entregues a cada plugin. Se ele cai, quem pediu recebe um erro na hora | `CapabilityInterceptor.handleDisconnected`, `IdempotencyInterceptor` |
| 2.4 | O desligamento por inatividade pula o plugin com chamada em aberto | `PluginInterceptor.checkIdlePlugins` |
| 2.5 | Pedido que o kernel não consegue ler recebe um erro, quando há a quem responder | `CapabilityInterceptor`, `IdempotencyInterceptor` |

**Por que mexer no kernel:** a falha está na contabilidade que só ele faz. Contornar nos plugins
espalharia a mesma correção por todos.
**Testes:** seis novos em `tests/KernelTests.java` e um em `tests/WorkflowTests.java`, mais `SecurityTests`, `WorkflowTests`,
bancada e Smoke.
**Riscos:**

- **2.3 pode repetir uma ação.** Se um plugin envia um e-mail e cai antes de responder, uma nova tentativa
  enviaria outro. O erro precisa dizer "resultado desconhecido". O workflow só repete uma tarefa que o
  plano marcou com `retryTask`; com esse erro, ela só deve repetir se a capacidade for `idempotent`. Isso
  é uma mudança pequena no plugin `workflow` (`WorkflowEngine.java`), com versão nova.
- **2.4 pode manter vivo um plugin travado.** O limite é o tempo máximo de chamada que o kernel já usa
  (2.700 segundos no Boot): passado ele, o desligamento volta a valer.

### Etapa 3 — Comandos em que se pode confiar

| Passo | Mudança | Arquivo |
|---|---|---|
| 3.1 | `stop` grava e confere também a hora de início do processo; se não bate, não encerra | `launcher/Stop.java`, `launcher/Boot.java` |
| 3.2 | Se o Boot já morreu, `stop` procura os processos que sobraram, como a documentação dele promete, limitado à aplicação e ao socket em uso | `launcher/Stop.java` |
| 3.3 | O limite de espera vale mesmo sem tráfego | `launcher/DevClient.java` |
| 3.4 | `dev` sai com 1 no tempo esgotado; `health` sai com 1 com o kernel parado | `launcher/Dev.java`, `launcher/Health.java` |
| 3.5 | Opção sem valor mostra o uso correto | `Dev`, `New`, `TeamReport` |
| 3.6 | Mensagens que ainda mandam rodar `jbang Start.java` passam a dizer `jbang mk8 start <app>` | `launcher/Health.java` |

**Implementada em 2026-12-28.** Dois pontos saíram diferentes do plano:

- **3.1 não precisou mudar o `Boot`.** O arquivo do pid já tem a hora em que foi gravado: um processo que começou
  depois dela não é o Boot que o gravou. Vale também para um sistema iniciado pela versão anterior.
- **3.2 ficou mais restrita do que o `stop` de antes.** Sem o arquivo, ele encerrava qualquer processo da máquina
  que citasse `Kernel.java`, `Agent.java` ou `Start.java`. Agora encerra o kernel que abriu este socket e os plugins que
  esse kernel informa; em dúvida, nada. Medido com a aplicação de teste: dos 48 processos que sobram quando só o Boot morre,
  não resta nenhum.
- **Limite que fica.** Se o Boot e o kernel morrerem os dois, não há mais a quem perguntar: um plugin que mantém um
  servidor aberto (o painel, na medição) pode continuar rodando, e o `stop` não o encontra. Os outros saem sozinhos.

**Testes:** novos casos em `DevTests` e um teste do `stop` com um processo próprio.
**Risco:** a 3.4 muda o código de saída; um script que hoje ignora a falha passará a notá-la. É o objetivo,
mas deve constar nas notas da versão.

### Etapa 4 — `MK8_KERNEL_TOKEN`: retirar da documentação

A variável promete uma proteção que não se consegue usar: nenhum programa da plataforma envia o token.
**Recomendo retirá-la dos manuais e do kernel.** Completar o recurso exigiria distribuir o segredo a cada
plugin, o que é função nova e está fora deste plano. A retirada toca em `Kernel.java` e precisa da sua
autorização; se preferir não tocar nele, basta a documentação dizer que ela não é usável.

**Implementada em 2026-12-28**, com a autorização para o `Kernel.java`: saíram o bloco que conferia o token e as
menções nos manuais. Provado com um kernel real: com a variável definida, ele recusava até o `mk8 dev`; agora ela é
ignorada. O acesso ao socket continua limitado pelas permissões do arquivo no Linux e no macOS (0600, pasta 0700).

### Etapa 5 — Documentação em dia

- O [Manual de Uso](pt/USER_MANUAL.md) e os [Exemplos de Pedidos](pt/PROMPTS.md) apontam para o
  [Manual de Comandos](pt/COMMANDS.md): hoje listam 4 dos 16 comandos do Console.
- O Manual de Uso diz que a receita `kiwi` traz agenda; o Google Calendar não está nela.
- As duas correções nos dois idiomas, com `DocExamplesTests`.

**Implementada em 2026-12-28.** Entrou também uma correção de teste, autorizada à parte: `McpTests` tomava a primeira
mensagem da conexão como resposta e falhava quando uma linha de log chegava antes. Agora espera a resposta.

## Ordem e versões

| Ordem | Etapa | Toca no kernel? | Sai como |
|---|---|---|---|
| 1 | Registro | não | novo deploy do mk8-tools |
| 2 | Vida dos plugins | **sim** | MK8 1.3.1 e plugin `workflow` |
| 3 | Comandos | não | MK8 1.3.1 |
| 4 | Token | sim, se retirado do código | MK8 1.3.1 |
| 5 | Documentação | não | junto com a 1.3.1 |

Só o plugin `workflow` precisa de versão nova, pelo passo 2.3. Publicá-lo, lançar a 1.3.1 e publicar o site são decisões suas, à parte
da aprovação do plano.

## O que fica de fora, e por quê

| Ponto | Por que não agora |
|---|---|
| Um processo local pode publicar eventos se passando por aviso do kernel | reproduzido, mas exige um programa malicioso já rodando com o seu usuário; corrigir muda o modelo de confiança e merece um estudo próprio |
| Rotação de logs | o maior tem 5,3 MB |
| Dividir as classes grandes (instalador, workflow, painel) | funcionam e são testadas; dividir agora traz risco sem corrigir nada |
| Blocos que ignoram erros em silêncio | há dezenas; vale revisar quando se mexer em cada arquivo |
| `context` reiniciado a cada ciclo do heartbeat | custa pouco; medir antes de mudar |
| Atualizar a LangChain4j | não verifiquei o que mudou; é um trabalho próprio |

## O que não foi verificado

- A publicação simultânea foi testada localmente e no CI, com PostgreSQL, mas não em produção. O limite de
  pedidos foi medido em produção antes e depois da correção.
- A gravidade do item 2 num workflow longo real.
