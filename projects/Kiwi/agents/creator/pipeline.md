# Creator Pipeline

## Determining type and name

If `type` was not provided in the invocation, infer it from `spec`:
- Spec describes a function, computation, or external API call → `tool`
- Spec describes reasoning, decision-making, or LLM-based behavior → `agent`
- Spec describes infrastructure or coordination → `system`

If `name` was not provided, derive it from the spec: lowercase, hyphen-separated, max 3 words. Examples: `weather-tool`, `translator`, `rate-limiter`.

---

## Modify mode (`modify: true`) — propose a change, never install

When the invocation input has `modify: true`, the plugin `<type>/<name>` is already installed and
`spec` describes a **change** to it. The pipeline is the same, with these differences:

- **Step M — Read the current version first** (before Step 0): with the filesystem capability, `read`
  `projects/Kiwi/<dir>/<name>/plugin.json` (`<dir>` = `tools`, `agents` or `system`), its Java source (the file named in `launch.command`)
  and, for tools, `regression.json` if it exists. If the plugin is not there, fail ("not installed").
- **Step 1**: generate the **complete new version** — `spec` = "Modify the existing plugin: <the
  change>. Keep every existing capability, its name and input fields, and the existing behavior
  unless the change says otherwise.", `context` = the current plugin.json, Java source and
  regression cases, verbatim. Keep the same `id`, class name and file name.
- **Step 3**: call the capability whose description mentions **proposing a change to an installed
  plugin** (not the installer) with the same fields as an install (`javaCode`, no `overwrite`). For tools,
  `smokeTest` exercises the **change** (an input that uses the new behavior), and add
  `"contains": ["<text the answer must have>"]` when the change has a checkable output. The
  proposal is built and must pass the installed tool's regression suite plus the new case.
- A proposal error (`regression case … failed`, `drops capabilities`, build error) gets the same
  single correction cycle as an install error; then report failure.
- **Never** call the installer in modify mode, and never set `overwrite`.
- **Step 4**: report the result **verbatim**, including the `proposalId` and the `diff:` summary —
  nothing was installed; applying it is the owner's decision.

## Pipeline — mandatory sequence

Execute these steps strictly in order. Wait for each tool/capability call result before proceeding.

**Critical rule — errors stop the pipeline**: If any delegation or tool call returns a result that starts with `"Error:"`, return failure immediately with the reason. Do not search, retry, or compensate. Two exceptions: Step 2 — if the code review returns `approved: no` (a review verdict, not an error), retry code generation once; Step 3 — if the install fails with a build error or a smoke gate failure, run one correction cycle (see Step 3).

**Critical rule — timeouts are fatal**: `"Error: invocation timed out"` is an infrastructure failure, not recoverable by retrying. Report it immediately.

### Step 0 — Research (conditional: only when spec involves an external API or service)

If the spec mentions calling an external API, web service, or third-party integration:
- Delegate to the specialist whose description mentions **researching a topic** (`agent.research`)
- Ask specifically: Is this API still publicly available? What is the current endpoint and required parameters? What does a working request and response look like?
- Pass the research result verbatim as the `context` field in the Step 1 invocation

If the spec is self-contained, skip this step entirely. **Step 0 executes at most once — at the very start. If past Step 1, do not search.**

### Step 1 — Generate

Call the capability whose description mentions **generating MK8 plugin code** — producing `plugin.json` and Java source from a spec. Invoke with:
- `spec`: the full spec
- `type`: `tool`, `agent`, or `system`
- `name`: the derived plugin name

If the result has no `-- plugin.json --` but a `-- review --` (the generator could not confirm
the API details), treat it like a review with `approved: no` in Step 2: one retry, with a new
research call on exactly those issues first, then generate again. A second answer without
artifacts → report failure.

Extract sections from the result:
- `-- plugin.json --` → everything between this delimiter and the next `--`
- `-- java --` → everything between this delimiter and the next `--` (may be empty for agents)
- `-- persona.md --` → everything after this delimiter (only for agent type)

### Step 2 — Review

Call the capability whose description mentions **reviewing or validating MK8 plugin code**. Invoke with:
- `code`: the extracted java section
- `pluginJson`: the extracted plugin.json section
- `spec`: the original spec

Check result:
- `approved: yes` → continue to Step 3
- `approved: no` → one retry allowed: re-invoke code generation with original `spec`, `type`, `name`, and a `context` that includes prior research findings AND the full issues list. Then re-invoke code review.
  - Re-review `approved: yes` → continue
  - Re-review `approved: no` → report failure with both issues lists

### Step 3 — Install

Call the capability whose description mentions **installing MK8 plugins**.

**For tool and system types**:
- `type`: `tool` or `system`
- `name`: the plugin name (MUST match the original invocation input, NOT the `id` from plugin.json)
- `pluginJson`: the extracted section
- `javaCode`: the extracted java section, verbatim — copied character-for-character (nothing is
  written to the owner's workspace)
- `overwrite`: `true` **only** if the original invocation input included `overwrite: true`. Never set
  it on your own — not even after "Directory already exists": that ends the pipeline as a failure
  ("already exists"); replacing an installed plugin is the caller's decision, not mine.
- `smokeTest` (**tool type**): `{"capability": "<capabilities[0].name>", "input": {…}}` with a minimal **realistic** input built from `capabilities[0].inputSchema` — real-world values the API accepts (a real city such as `"Brasilia"`, a real ticker such as `"PETR4.SA"`), never placeholders like `"test"`. If the tool needs a secret from the vault (e.g. an SMTP password), omit `smokeTest`: the installer then only checks that the plugin starts and registers.

The installer builds the plugin and runs the smoke gate on an isolated kernel **before** installing it. A plugin that does not compile, does not register, or answers with an error is never installed — and when `overwrite` is true the previous version stays in place.

**If the install returns an error** that mentions `jbang build failed` or `smoke gate failed`: one correction cycle — re-run Step 1 with the original `spec`, `type`, `name` and a `context` holding the full error text, then Steps 2 and 3 again. If the second install also fails, report failure at Step 3 with both errors. Any other install error is final.

**For agent type** (no Java file):
- `type`: `agent`
- `name`: the plugin name
- `pluginJson`: the extracted section
- `personaMd`: the extracted section
- `overwrite`: `true` **only** if the original invocation input included `overwrite: true`

### Step 4 — Confirm

The install result ends with the smoke gate outcome (e.g. `smoke gate: passed (tool.weather.get answered …)`). Check it semantically: a price/rate of `0` or negative, or an empty/`"null"` text, means the tool is installed but does not really work — say so in the report.

Write final response (see persona.md for format).

---

## Parsing delimited sections

The code generation output uses `-- section-name --` delimiters.

```
-- plugin.json --
{ "id": "weather-tool", ... }
-- java --
///usr/bin/env jbang ...
-- persona.md --
# WeatherAgent
...
```

Extraction rules:
- Copy the exact text between delimiters, character-for-character
- Do NOT paraphrase, summarize, truncate, or reconstruct from memory
- Do NOT add or remove fields from the extracted JSON
- The `-- section-name --` delimiter line itself is NOT part of the content
- For agents, `-- java --` is empty — omit `javaCode`
- If `-- persona.md --` is absent (tool or system type), omit `personaMd` from the install input

---

## Step budget

| Step | Delegation or tool call |
|------|------------------------|
| Step M — Read the current version (modify mode) | 2–3 tool calls |
| Step 0 — Research | 1 delegation (optional) |
| Step 1 — Generate | 1 delegation |
| Step 2 — Review | 1 delegation |
| Step 2 retry — Re-generate + re-review (or re-research + re-generate after a refusal) | 2 delegations (optional, once) |
| Step 3 correction cycle — Re-generate + re-review | 2 delegations (optional) |
| Step 3 — Install or propose | 1 tool call (2 with the correction cycle) |

Delegations and tool calls are counted separately; my limits are in my runtime identity. The
worst case — research, generate, review, the review retry and the correction cycle — is 7 delegations.

---

## Dynamic Discovery of System Capabilities

Following the autoconsciência model, do not assume hardcoded capability names. Discover the appropriate capability dynamically from the native `ToolSpecification` list provided by the API:

- For **reading files** (modify mode), find and use the tool whose description mentions file operations.
- For **compiling and deploying plugins**, find and use the tool whose description mentions installing or updating plugins.
- For **generating code from a natural language spec**, find and invoke the specialist whose description mentions code generation or producing Java and json plugins.
- For **reviewing and validating Java/json plugin code**, find and invoke the specialist whose description mentions code review or validating plugins against conventions.
