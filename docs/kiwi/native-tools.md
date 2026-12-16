# Native Tools Published on mk8.tools

Set of native Java 21+ (JBang) tools — zero external CLI dependencies — built and verified on a `kiwi-base` instance and published on [mk8.tools](https://mk8.tools).

All tools follow MK8's architectural rules: `kernel/` and `agent/` remain untouched, `on-demand` lifecycle, all operational parameters configurable via `plugin.json -> config` and `envFrom`, secrets stored in the Vault (`secret.get` / `secret.elicit`), clear split between read (`idempotent: true`) and write (`guarded: true`, `sensitive: true`) capabilities, and external payloads tagged as untrusted data.

## Catalog

| Plugin | Version | Native Integration | Vault Secret | `envFrom` Variables | Capabilities |
|---|---|---|---|---|---|
| `tool-github` | `1.0.0` | REST API v3 ([Net.java](../../launcher/template/helpers/Net.java)) | `GITHUB_TOKEN` (optional for public reads) | `GITHUB_API_URL`, `GITHUB_DEFAULT_OWNER` | Read: `tool.github.search`, `.repo`, `.issues`, `.pulls`, `.actions` · Write (`guarded`): `.issue_write`, `.pull_write` |
| `tool-firecrawl` | `1.0.0` | REST API v1 | `FIRECRAWL_API_KEY` | `FIRECRAWL_API_URL` | Read: `tool.firecrawl.scrape`, `.map`, `.crawl`, `.extract` |
| `tool-postgres` | `1.0.0` | JDBC (`org.postgresql:postgresql:42.7.4`) | `POSTGRES_URL` | `POSTGRES_SSLMODE` | Read: `tool.postgres.schema`, `.query` · Write (`guarded`): `.execute` |
| `tool-obsidian` | `1.0.0` | Local filesystem (`.md`, YAML, `[[wikilinks]]`) | — | `OBSIDIAN_VAULT_PATH` | Read: `tool.obsidian.list`, `.search`, `.read` · Write (`guarded`): `.write` |
| `tool-cloudflare` | `1.0.0` | REST API v4 | `CLOUDFLARE_API_TOKEN` | `CLOUDFLARE_API_URL`, `CLOUDFLARE_ACCOUNT_ID` | Read: `tool.cloudflare.zones`, `.dns`, `.workers` · Write (`guarded`): `.dns_write`, `.cache_purge` |
| `tool-railway` | `1.0.0` | GraphQL API v2 | `RAILWAY_TOKEN` | `RAILWAY_API_URL`, `RAILWAY_PROJECT_ID` | Read: `tool.railway.projects`, `.deployments`, `.variables` · Write (`guarded`): `.deploy_control` |

## Installing on kiwi-base or kiwi

Ask Kiwi in chat to search or install by plugin id (`mk8-registry` downloads and checks SHA-256, and `plugin-installer` runs the isolated smoke gate before activating):

```text
"install tool-github"
"install tool-postgres"
```

## Onboarding & Dynamic Configuration

1. **Vault secrets (`secrets`)**: configured via `jbang mk8 onboard <app>` (stored in `secrets.enc` by `VaultSetup`) or elicited out-of-band in chat via `secret.elicit`.
   - Idempotent read capabilities in plugins with `secrets` declare `cacheScope: "session"` to isolate cached answers per session.
2. **Optional environment overrides (`envFrom`)**: override API base URLs, default owner/account/project, PostgreSQL `sslmode`, or the local Obsidian vault path without modifying code.
3. **Dynamic limits (`plugin.json -> config`)**: timeouts, pagination bounds, `maxRowsLimit`, `maxChars`, `maxDiffChars`, `maskVariableValues` (`true` by default in `tool-railway`), `dailyFolder` / `dailyDateFormat` (`tool-obsidian`), and `allowWriteStatements` (`tool-postgres`).

## Safety

- **SSRF protection**: API endpoints and target URLs in `tool-github`, `tool-firecrawl`, `tool-cloudflare`, and `tool-railway` pass through `Net.requirePublic` (blocking loopback, private networks, and link-local/metadata addresses).
- **SQL safety (`tool-postgres`)**: positional `PreparedStatement` binding; `tool.postgres.query` validates a single read-only statement (`SELECT`, `WITH`, or `EXPLAIN`) and enforces `conn.setReadOnly(true)` plus `SET TRANSACTION READ ONLY`; connection URLs and credentials never appear in logs or errors.
- **Filesystem containment (`tool-obsidian` and `tool-firecrawl`)**: `tool-obsidian` resolves real paths strictly inside `OBSIDIAN_VAULT_PATH` (blocking `..`, external symlinks, `.obsidian`, `.git`, `.trash`) and uses atomic writes; `tool-firecrawl` writes crawled pages strictly inside the caller's `workspace/` area via `Workspace.resolve`.
- **Secret masking (`tool-railway`)**: `tool.railway.variables` masks variable values (`"***"`) by default.

## Tests

Contract checks, self-contained packaging (`RegistryTool.pack`), offline unit tests, and isolated-kernel smoke gates live in [KiwiToolsTests.java](../../tests/KiwiToolsTests.java):

```bash
jbang tests/KiwiToolsTests.java
jbang tests/KiwiToolsTests.java --offline
```
