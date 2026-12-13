# Context — Kiwi's identity files

The only door to the files that make Kiwi who it is: `mind/Soul.md` (who Kiwi is, its values and
hard rules), `User.md` (the owner's profile), the long-term goals (`mind/goals/<Pasta>.md` and their
summaries), `Journal.md` and `Lessons.md`. Each file has owners (`context` block in `plugin.json`):
only they write it; a save carries the version it read, so a changed file is never overwritten.

**Core**: part of every Kiwi; it cannot be removed.

| Capability | What it does |
|---|---|
| `context.status` | which identity files exist, and whether the Soul is ratified |
| `context.load` | read one file (soul, user, goal, journal, lessons, …) |
| `context.save` | write one file (its owners only) |
| `context.goal.status` | pause, resume or finish a goal (when the owner asks) |
| `context.goal.archive` | move a concluded goal to `mind/arquivo/` |
| `context.search` | full-text search over the whole journal |

**Setup**: none. New files start from `templates/`.

## Install

Ask Kiwi: *"install the context plugin from the registry"*. The `mk8-registry` tool fetches it from
[mk8.tools](https://mk8.tools/plugins/context), checks its sha256, and the plugin installer builds it
on an isolated kernel before it goes live.

## Source and tests

The source lives in the [MK8 repository](https://github.com/gazolla/MK8) under
`projects/Kiwi/system/context`; it is tested by the `AgentTests` and `SecurityTests` suites.
