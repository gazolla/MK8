# Vault — secrets out of the code and out of the LLM

API keys, passwords and tokens live here, encrypted (AES-256-GCM) in `~/.kiwi/secrets.enc`
(`MK8_VAULT_DIR` moves it), never in a `plugin.json` and never in a prompt. A plugin reads its own
secret at run time; a missing one is asked of the owner in the chat, and the value goes from the
channel straight to the vault without passing through an agent.

**Core**: part of every Kiwi; it cannot be removed.

| Capability | What it does |
|---|---|
| `secret.set` | store a secret (from a channel, never from an agent) |
| `secret.get` | read a secret (a plugin, its own) |
| `secret.has` | whether a secret exists |
| `secret.request` | ask the owner for a missing secret |

**Setup**: `KIWI_VAULT_KEY`, the encryption key, is generated on the first start. The onboarding
(`jbang mk8 onboard <app>`) can also store the plugins' secrets ahead of time: its step
`VaultSetup.java` lists what each installed plugin declares and asks for what is missing
(`--all` asks without the per-plugin question).

## Install

Ask Kiwi: *"install the vault plugin from the registry"*. The `mk8-registry` tool fetches it from
[mk8.tools](https://mk8.tools/plugins/vault), checks its sha256, and the plugin installer builds it
on an isolated kernel before it goes live.

## Source and tests

The source lives in the [MK8 repository](https://github.com/gazolla/MK8) under
`projects/Kiwi/system/vault`; it is tested by the `VaultSetupTests` and `SecurityTests` suites.
