# Filesystem — files for the agents

File operations with fences: writes stay inside `workspace/`; reads cover the MK8 repository too
(read-only, under `mk8/`), except the runtime state (`mind/`, `data/`, `logs/`, scratch folders and
`.env`). An agent with an isolated workspace (the steward) writes in its own scratch, and a file
reaches the owner's workspace only through `tool.workspace.promote`.

**Core**: part of every Kiwi; it cannot be removed.

| Capability | What it does |
|---|---|
| `tool.filesystem.op` | read, write, list, move, delete — a relative path is the workspace |
| `tool.workspace.promote` | move a file from an agent's scratch into the owner's workspace |

**Setup**: none.

## Install

Ask Kiwi: *"install the tool-filesystem plugin from the registry"*. The `mk8-registry` tool fetches it from
[mk8.tools](https://mk8.tools/plugins/tool-filesystem), checks its sha256, and the plugin installer builds it
on an isolated kernel before it goes live.

## Source and tests

The source lives in the [MK8 repository](https://github.com/gazolla/MK8) under
`projects/Kiwi/tools/filesystem`; it is tested by its `regression.json` (on an isolated kernel, at install) and the `ToolsTests` suite.
