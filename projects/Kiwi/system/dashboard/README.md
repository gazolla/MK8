# Dashboard — watch the system in the browser

A real-time view of the bus at http://localhost:8080: Overview (plugins, agents, capabilities),
Traces (each request through the agents and tools), Logs, Blackboard and Diagnostics. It receives a
copy of every event (`"observe": true`) and only reads; it offers no capability.

Not core: it comes with the `kiwi` recipe and can be removed (Kiwi works without it, from the
terminal or a chat app).

An **observer**: no capability, so no `regression.json`.

**Setup**: none. `MK8_DASHBOARD_PORT` changes the port; it listens on loopback only unless
`MK8_DASHBOARD_HOST=0.0.0.0`, which also turns on a token for every request.

## Install

Ask Kiwi: *"install the dashboard plugin from the registry"*. The `mk8-registry` tool fetches it from
[mk8.tools](https://mk8.tools/plugins/dashboard), checks its sha256, and the plugin installer builds it
on an isolated kernel before it goes live.

## Source and tests

The source lives in the [MK8 repository](https://github.com/gazolla/MK8) under
`projects/Kiwi/system/dashboard`; it is tested by the `Smoke` test.
