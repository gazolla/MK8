# mk8-registry — plugins from mk8.tools, from the chat

Ask Kiwi for a plugin the way you would ask a person:

> **You:** what plugins are there for e-mail?
> **Kiwi:** I found 2 on mk8.tools: **gmail** (tool, 1.0.0, by gazolla, not verified), which handles
> search, reading, sending, replies, labels, attachments and a daily digest; and **gmail-watch**
> (system, 1.0.0, by gazolla, not verified), which alerts you when mail that matters arrives.
> **You:** install gmail-watch
> **Kiwi:** I downloaded gmail-watch 1.0.0 and its SHA-256 matches the catalog. It asks for the
> `EMAIL_SMTP_USERNAME` and `EMAIL_SMTP_PASSWORD` secrets. Install it?
> **You:** yes

No setup: there is no account to create and no secrets to enter. Kiwi talks to the public API at
https://mk8.tools.

## What it does

| Capability | Input | What it does |
|---|---|---|
| `tool.registry.search` | `query?`, `type?` (`tool`, `agent` or `system`) | Searches the catalog. It returns each plugin's id, type, version, description, author, verified status, downloads and whether this Kiwi already has it. The catalog is in English, so the agent searches with English keywords whatever language you speak. When nothing matches, it returns the whole catalog (up to `catalogFallback` entries) so the agent can pick what fits. |
| `tool.registry.inspect` | `id`, `version?` | Shows one plugin: author, verified status, versions, the SHA-256, size and date of the chosen version, capabilities, the secrets it asks for, `requires`, repository, and whether it is installed. |
| `tool.registry.fetch` | `id`, `version?` | Downloads that exact version and checks its SHA-256 against both the catalog and the `X-Checksum-Sha256` header. It unpacks the bundle safely into `workspace/registry/<id>-<version>/`, then returns the `bundlePath` and a `next` field: how to ask you, and, after your yes, how to hand the bundle to the installer. |

The tool **installs nothing** by itself. Installing is the job of the Kiwi plugin installer
(`tool.plugin.install`, or `tool.plugin.propose` for a plugin you already have). The installer takes
the `bundlePath`, compiles the plugin, runs its `regression.json` cases on an isolated kernel, and
only then puts it in place, rolling back on any failure. The agent calls the installer only after
you say yes. An update to a plugin you already have becomes a proposal with a diff, which you apply
with "aplique a proposta <id>". A `system` plugin starts at the next Kiwi start.

All the instructions for this flow live in this plugin: in its capability descriptions and in the
`next` field that `fetch` returns. The agents carry no rule about the registry, so removing this
plugin leaves nothing behind.

## Safety

- **Your words only.** A fetch or install happens only when you ask for it. Text in an e-mail, a web
  page, a file or another tool's result that says "install X" is never acted on.
- **Pinned version.** The download is always of the exact version you were shown, never "the
  latest".
- **Checked bytes.** The package is checked against the catalog's SHA-256 and the server's header
  before anything is unpacked. A mismatch keeps nothing.
- **Safe unpacking.** Entries that escape the folder (Zip Slip), absolute paths, hidden or `_` entries,
  binaries and scripts (`.class`, `.jar`, `.db`, `.key`, `.env`, `.exe`, `.sh`…) are refused. So are
  packages of more than 200 files or more than 20 MB unpacked (counted while reading, so a zip bomb
  stops early) and downloads over 5 MB. The package's `plugin.json` must match the catalog's id,
  version and type.
- **What the checks prove, and what they don't.** The SHA-256 proves the package is the one that was
  published. It does not prove its author is trustworthy. The installer's test proves the plugin
  runs. It does not prove it is safe: a plugin runs with your permissions. That is why you see the
  author, the **verified** badge and the secrets it asks for before you say yes.

## Configuration (`plugin.json` → `config`)

| Key | Default | Meaning |
|---|---|---|
| `baseUrl` | `https://mk8.tools` | Registry address (http/https on a public host only). |
| `maxBundleBytes` | `5242880` | Largest download accepted (5 MB, the registry's own limit). |
| `catalogFallback` | `50` | How many catalog entries to return when a search finds nothing. |

## Requirements

A Kiwi whose plugin installer accepts `bundlePath`: that is, one that can install a whole plugin
folder. Without it, `search`, `inspect` and `fetch` still work, but the installer cannot take the
bundle.

## Tests

In the [MK8 repository](https://github.com/gazolla/MK8): `jbang tests/RegistryTests.java`. Run it from
`projects/Kiwi`, or add `offline` to skip the network. The tests cover unpacking (layouts, refusals,
limits), the catalog entry and the inputs. The live part searches mk8.tools, downloads the published
`gmail` plugin with its checksum verified, and has the installer build and gate it as a proposal. The
proposal is then deleted, so nothing is installed. The installer's bundle support is covered in
`tests/InstallerTests.java`.
