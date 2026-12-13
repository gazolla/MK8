# Console — Kiwi in the terminal

The terminal channel: you type, Kiwi answers, with Vi/Emacs line editing, completion, ghost text, a
status bar (agents working, workflows running, today's budget) and Markdown rendered in color. It
follows the channel contract (`helpers/Channel.java`) like Telegram and Discord: it sends
`chat.prompt` and shows `chat.response`, `owner.notify` and the system's notes.

**Core**: part of every Kiwi; it cannot be removed.

A **channel**: it offers no capability, so it has no `regression.json` — its behavior is tested by
the application's suites. It starts with the application (`jbang mk8 start <app>`).

**Setup**: none.

## Install

Ask Kiwi: *"install the console plugin from the registry"*. The `mk8-registry` tool fetches it from
[mk8.tools](https://mk8.tools/plugins/console), checks its sha256, and the plugin installer builds it
on an isolated kernel before it goes live.

## Source and tests

The source lives in the [MK8 repository](https://github.com/gazolla/MK8) under
`projects/Kiwi/system/console`; it is tested by the `Smoke` test.
