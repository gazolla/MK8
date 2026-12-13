# Email sender — one email over SMTP

Sends one email to exactly one recipient, with an optional attachment taken from `workspace/` (no
other file can be attached). Gmail's SMTP server by default.

| Capability | Input | Result |
|---|---|---|
| `tool.email.send` | `to` (one address), `subject`, `body` (plain text), `attachment` (optional: a file in `workspace/`, e.g. `workspace/report.pdf`) | that the email was sent |

## Setup

Two secrets, kept in the vault — never in a file, never seen by the LLM:

| Secret | What |
|---|---|
| `EMAIL_SMTP_USERNAME` | the sender's address (the SMTP account) |
| `EMAIL_SMTP_PASSWORD` | an app password for that account |

For Gmail: at **myaccount.google.com/apppasswords** (2-Step Verification must be on), create an app
password named "Kiwi" and copy its 16 letters. Kiwi asks for both secrets in the chat the first time
it sends an email, or the onboarding stores them ahead of time (`jbang mk8 onboard <app>`). The
`gmail` tool uses the same account. To revoke access, delete the app password at the same address.

## Install

Ask Kiwi: *"install the email-sender-tool plugin from the registry"*. The `mk8-registry` tool fetches
it from [mk8.tools](https://mk8.tools/plugins/email-sender-tool), checks its sha256, and the plugin
installer runs its `regression.json` on an isolated kernel before it goes live.

## Tests

`regression.json` runs on an isolated kernel, which has no vault secrets: it checks that a missing
secret is named and that more than one recipient is refused. The source lives in the
[MK8 repository](https://github.com/gazolla/MK8) under `projects/Kiwi/tools/email-sender-tool`.
