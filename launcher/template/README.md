# App template

What every MK8 application has besides its plugins. The generator (`jbang mk8 new <recipe> <name>`)
copies it into `projects/<name>/`:

| File | |
|---|---|
| `Start.java` | the application's own entry point (`jbang projects/<name>/Start.java`); `__APP__` becomes the name |
| `helpers/KernelClient.java`, `SecretClient.java`, `Net.java`, `Workspace.java` | the helpers every application guarantees: a published plugin may use them without packing a copy |

Every generated application has them as they are here; `GeneratorTests` checks it on
`projects/t-kiwi`, the one the plugin tests compile against.
