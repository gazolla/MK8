# Plugin installer — install, check, change and remove plugins

Everything that changes the installed plugins goes through it. An install validates the files,
builds them in a staging folder, checks what the plugin `requires`, and runs a smoke gate and the
plugin's `regression.json` on an isolated kernel; only then it replaces the installed version (with
a backup and rollback) and refreshes the catalog. A change can go through a reviewed proposal
(propose → the owner approves → apply). Core plugins are never removed.

**Core**: part of every Kiwi; it cannot be removed.

| Capability | What it does |
|---|---|
| `tool.plugin.install` | install a plugin from its files, behind the gates |
| `tool.plugin.propose` | build and check a change to an installed plugin, without installing it |
| `tool.plugin.apply` | install a reviewed proposal (the gates run again) |
| `tool.plugin.remove` | stop a plugin and delete its folder (never a core one) |
| `tool.plugin.check` | run the gates only |

**Setup**: none. It writes into the application tree, not only `workspace/`.

## Install

Ask Kiwi: *"install the plugin-installer plugin from the registry"*. The `mk8-registry` tool fetches it from
[mk8.tools](https://mk8.tools/plugins/plugin-installer), checks its sha256, and the plugin installer builds it
on an isolated kernel before it goes live.

## Source and tests

The source lives in the [MK8 repository](https://github.com/gazolla/MK8) under
`projects/Kiwi/system/plugin-installer`; it is tested by the `InstallerTests` suite.
