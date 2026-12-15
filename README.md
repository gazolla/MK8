<p align="center"><img src="https://mk8.tools/img/kiwi-hero.jpg" alt="Kiwi mascot" width="96" height="96"></p>

# MK8 MicroKernel & Kiwi

**Structural Java 21+ microkernel & application ecosystem** · [mk8.tools](https://mk8.tools)

**MK8** is a structural, event-driven Java microkernel over Unix Domain Sockets. **Kiwi** is a
multi-agent application built on top of MK8, connecting OS-level tools and system services to
remote LLM providers.

[Install Kiwi](https://mk8.tools/install) · [Explore plugins →](https://mk8.tools/plugins) ·
[Recipes](https://mk8.tools/recipes) · [Architecture](https://mk8.tools/docs)

Windows, macOS & Linux (JDK 21+ & JBang) · [Install guide](https://mk8.tools/install)

## Install Kiwi

One command installs JDK 21+, git and JBang when missing, the MK8 platform at its latest release
(`~/.mk8/platform`), Kiwi built from its recipe, and the `kiwi` and `mk8` commands:

```powershell
irm https://mk8.tools/install.ps1 | iex             # Windows (PowerShell)
```
```bash
curl -fsSL https://mk8.tools/install.sh | bash      # macOS / Linux
```

Then `kiwi` starts it; running the installer again updates MK8. Details:
[mk8.tools/install](https://mk8.tools/install).

## Step-by-Step Installation

Requires JDK 21+ and JBang. Clone MK8, assemble Kiwi from its recipe, and configure dependencies
via onboarding.

**1. Install MK8** — clone the MK8 microkernel repository (or use the
[one-line installer](https://mk8.tools/install), which installs JDK 21+, JBang, MK8, and the
`kiwi` launcher).

```bash
git clone https://github.com/gazolla/MK8.git
cd MK8
```

**2. Build & Run Kiwi** — assemble `projects/kiwi` from the `kiwi` recipe on
[mk8.tools](https://mk8.tools/recipes) (downloads and SHA-256 verifies all plugins) and start the
runtime.

```bash
jbang mk8 new kiwi kiwi
jbang mk8 start kiwi
```

**3. Configure Dependencies & Onboarding** — set your LLM API key (e.g. `OPENROUTER_API_KEY`),
plugin environment variables, Telegram bot token, encrypted Vault secrets in `~/.kiwi/`, and
browser automation.

```bash
jbang mk8 onboard kiwi
jbang mk8 onboard kiwi --check
```

## Plugins and recipes

Every plugin of Kiwi is published on [mk8.tools](https://mk8.tools/plugins), and a **recipe** names
which plugins, at which versions, make an application: `jbang mk8 recipes` lists them,
`jbang mk8 new <recipe> <name>` builds one. The official ones, each with its manual beside it:
[`kiwi`](recipes/kiwi.md) (the whole team), [`family`](recipes/family.md) (a household) and
[`kiwi-base`](recipes/kiwi-base.md) (the assistant and the researcher, to grow from the chat).
Building your own plugin, and publishing it: the
Plugin Manual ([en](docs/en/PLUGIN_MANUAL.md) · [pt](docs/pt/PLUGIN_MANUAL.md)).

## Documentation

| Document | Contents |
|---|---|
| User Manual ([en](docs/en/USER_MANUAL.md) · [pt](docs/pt/USER_MANUAL.md)) | Install, run and use Kiwi: channels, goals, approvals, budget, MCP, providers, monitoring, troubleshooting |
| Request Examples ([en](docs/en/PROMPTS.md) · [pt](docs/pt/PROMPTS.md)) | Ready-made requests for every part of Kiwi, steward levels D0–D4 included, with what each should do |
| Plugin Manual ([en](docs/en/PLUGIN_MANUAL.md) · [pt](docs/pt/PLUGIN_MANUAL.md)) | Tools, system plugins, channels, agents, AI tools — tutorials, patterns, testing, installing, full `plugin.json` and events reference |
| Concepts ([en](docs/en/CONCEPTS.md) · [pt](docs/pt/CONCEPTS.md)) | Event envelope, UDS framing, pub/sub, capabilities, auctions, idempotency, on-demand lifecycle, virtual threads |
| Architecture ([en](docs/en/ARCHITECTURE.md) · [pt](docs/pt/ARCHITECTURE.md)) | Three-layer design, all class responsibilities, end-to-end invocation flow, decoupling rules |
| Creating an Interceptor ([en](docs/en/CREATE_INTERCEPTOR.md) · [pt](docs/pt/CREATE_INTERCEPTOR.md)) | `EventInterceptor` contract, constructor conventions, thread safety, templates |
| [Examples](docs/examples/README.md) | The Plugin Manual's plugins, ready to copy, tested by `DocExamplesTests` |
| [Kiwi](docs/kiwi/README.md) | The multi-agent system: services, agents, tools, boot behaviour |
| [Steward design](docs/kiwi/steward-design.md) | Roadmap for the autonomous Steward agent (pt-BR) |

Developing MK8 itself — architecture, demos, guarantees, project structure and tests:
[CONTRIBUTING.md](CONTRIBUTING.md#-developing-mk8).
