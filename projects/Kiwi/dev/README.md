# Kiwi Dev Tools

JBang scripts for running, testing and debugging Kiwi without the interactive console. They work
from `projects/Kiwi/` or from this folder, and act on the system of the current `MK8_SOCKET`
(default `/tmp/mk8/kernel.sock`). Day-to-day use is in the User Manual
([en](../../../docs/en/USER_MANUAL.md#16-monitoring-dashboard-health-logs) ·
[pt](../../../docs/pt/USER_MANUAL.md#16-monitoramento-dashboard-health-logs)).

| Tool | What it does |
|---|---|
| `Dev.java` | Boots Kiwi headless when no kernel is up (and tears it down when it exits), or connects to the running one; sends prompts and invokes capabilities |
| `Health.java` | Environment variables, kernel socket, live capabilities (`system.capability.list`), workspace contents |
| `Stop.java` | Stops the system on this socket — Boot's recorded pid with its whole process tree; if Boot is gone, every process running a Kiwi entry point (on Windows found through WMI) — and removes the socket |
| `TeamReport.java` | The team's indicators from the logs: per capability (calls, ok, rejected, failure reports, errors, timeouts, average and longest time), per agent (who delegates, in the chat, in the background), and for the team (time the owner's chat was held, share of failed delegations). Flags a capability with half of 3+ calls failed — changing its model or prompt is the owner's decision. `--since YYYY-MM-DD`, `--logs <dir>` |
| `InspectSchemas.java` | Static report of every `plugin.json`: the capability table and the publish/subscribe matrix |
| `DevClient.java` | The small kernel client the tools share (not an entry point) |

## `Dev.java`

```bash
jbang dev/Dev.java                                   # start headless and stay up
jbang dev/Dev.java --clean                           # … clearing the logs first
jbang dev/Dev.java --wait-ready [--timeout 30]       # wait until the kernel accepts connections
jbang dev/Dev.java --prompt "qual a capital do Peru?"                  # full assistant flow
jbang dev/Dev.java --invoke tool.weather.get '{"city":"São Paulo"}'    # one capability, no agent
jbang dev/Dev.java --assert-capability tool.weather.get                # is it registered?
```

`--timeout <s>` overrides the wait of `--prompt` / `--invoke`. `--prompt` first waits (up to 60 s)
for the assistant to register — a chat message sent before it is up reaches no one. `--invoke`
prints the `result`: text as is, objects and arrays as JSON; an error exits with code 1.

## Typical workflows

**A dev session** — `jbang dev/Dev.java --clean` in one terminal; in another, `jbang
dev/Health.java`, then `--prompt` or `--invoke` what you are working on; read
`logs/<Component>.log` or `logs/system.log`; `jbang dev/Stop.java` at the end.

**After changing a persona, a `plugin.json` or `agent/`** — agents and tools that are on-demand
pick up the change the next time they start (after their idle timeout, or a restart:
`system.plugin.restart`); persistent ones need a restart of Kiwi.

**A second, isolated instance** (tests that must not touch your real data):

```bash
export MK8_SOCKET=/tmp/kiwi-test.sock MK8_MIND_DIR=/tmp/kiwi-test/mind \
       MK8_WORKFLOW_DB=/tmp/kiwi-test/workflows.db MK8_BUDGET_FILE=/tmp/kiwi-test/budget.json \
       MK8_WORKSPACE_DIR=/tmp/kiwi-test/workspace MK8_SCRATCH_DIR=/tmp/kiwi-test/scratch \
       MK8_SESSIONS_DIR=/tmp/kiwi-test/sessions MK8_VAULT_DIR=/tmp/kiwi-test/vault \
       MK8_LOGS_DIR=/tmp/kiwi-test/logs MK8_TRIAGE_FILE=/tmp/kiwi-test/triage.json \
       MK8_MCP_CONFIG=/tmp/kiwi-test/mcp.json MK8_DASHBOARD_PORT=18080
jbang Boot.java --dev
```

All or none: an instance on its own `MK8_SOCKET` must set every state variable
(`Boot.INSTANCE_VARS`), and Boot refuses a partial set and names what is missing. Otherwise a
forgotten one (say `MK8_TRIAGE_FILE`) makes the test instance write into your real files, with
no lock between the two instances.

On Windows keep the socket path short (Unix-domain socket paths have a length limit).
