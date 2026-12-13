# Workflow — DAGs and routines

Runs multi-task workflows: a DAG of capability calls in parallel layers, with data passed between
tasks (`{{taskId.output}}`) and failure policies, in the background. It keeps every workflow for 7
days, across restarts, and finds repeated work. It also runs **routines**: named DAGs on a schedule
(daily at a time, every N hours, or once — a reminder) with no LLM per run; a routine that fails 3
times in a row is suspended. Each run is checked with `budget.authorize`.

**Core**: part of every Kiwi; it cannot be removed.

| Capability | What it does |
|---|---|
| `system.workflow.submit` | run a DAG in the background |
| `system.workflow.status` | a workflow's state, or all of them |
| `system.workflow.cancel` | cancel a running workflow |
| `system.workflow.patterns` | repeated sequences, candidates for a routine |
| `system.workflow.routine.save` | save a routine |
| `system.workflow.routine.list` | routines with their schedule and last run |
| `system.workflow.routine.run` | run a routine now |
| `system.workflow.routine.delete` | delete a routine |

**Setup**: none.

## Install

Ask Kiwi: *"install the workflow plugin from the registry"*. The `mk8-registry` tool fetches it from
[mk8.tools](https://mk8.tools/plugins/workflow), checks its sha256, and the plugin installer builds it
on an isolated kernel before it goes live.

## Source and tests

The source lives in the [MK8 repository](https://github.com/gazolla/MK8) under
`projects/Kiwi/system/workflow`; it is tested by the `WorkflowTests` suite.
