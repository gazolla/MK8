# App template

What every MK8 application has besides its plugins. The generator (`jbang mk8 new <recipe> <name>`)
copies it into `projects/<name>/`:

| File | |
|---|---|
| `Start.java` | the application's own entry point (`jbang projects/<name>/Start.java`); `__APP__` becomes the name |
| `helpers/KernelClient.java`, `SecretClient.java`, `Net.java`, `Workspace.java` | the helpers every application guarantees: a published plugin may use them without packing a copy |

Until `projects/Kiwi` leaves the repository (M8), Kiwi keeps identical copies; `GeneratorTests`
checks that they match.
