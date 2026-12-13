# Plugin examples · Exemplos de plugins

The plugins built step by step in the Plugin Manual ([en](../en/PLUGIN_MANUAL.md) ·
[pt](../pt/PLUGIN_MANUAL.md)). Copy a folder into the same kind of folder of a Kiwi project —
`tools/text-stats/` → `projects/kiwi/tools/text-stats/` (your Kiwi, built with `jbang mk8 new kiwi kiwi`) — so its `//SOURCES` paths resolve.
Os plugins construídos passo a passo no Manual de Plugins. Copie uma pasta para o mesmo tipo de
pasta de um projeto Kiwi, para que os caminhos `//SOURCES` resolvam.

| Example · Exemplo | Kind · Tipo | AI · IA | Shows · Mostra |
|---|---|---|---|
| [`tools/text-stats`](tools/text-stats/) | tool | no · não | the basic tool, idempotency, a regression case |
| [`tools/text-report`](tools/text-report/) | tool | no · não | calling other capabilities with `KernelClient` |
| [`system/uptime`](system/uptime/) | system | no · não | a persistent plugin: broadcast events, `onConnected`, a capability |
| [`agents/summarizer`](agents/summarizer/) | agent | yes · sim | an agent made of configuration: `plugin.json` + `persona.md` |
| [`tools/sentiment`](tools/sentiment/) | tool | yes · sim | a tool that calls an LLM and validates its answer |

`jbang tests/DocExamplesTests.java` copies each one into place, builds it, runs its
`regression.json` on an isolated kernel and checks that the manuals show these exact files
(the LLM example is skipped without `OPENROUTER_API_KEY`).
