# Contributing to MK8 MicroKernel

First off, thank you for considering contributing to MK8 MicroKernel! Your contributions help push the boundaries of modular, asynchronous, and event-driven Java microkernel architectures.

As an experimental project utilizing **Java 21+ Virtual Threads**, **Unix Domain Sockets (UDS)**, and **JBang**, we welcome all kinds of contributions—from architectural enhancements and logging interceptors to custom plugin tools and agents.

---

## 🚀 How Can I Contribute?

### 1. Reporting Bugs
- Check the open issues in the repository to ensure the bug has not already been reported.
- If it is new, open a new issue. Clearly describe the problem, including:
  - Your environment (OS, JRE/JDK vendor, and version).
  - Terminal stdout logs from running `jbang projects/<App>/Start.java` (for example, `jbang projects/kiwi/Start.java`, the Kiwi you built with `jbang mk8 new kiwi kiwi`).
  - Content of target files under `projects/<App>/logs/` (e.g., `Kernel.log`, `system.log`, or component logs).
  - Clear steps to reproduce the issue.

### 2. Implementing Plugins (Tools and Agents)
MK8 thrives on its decoupled, dynamic plugin architecture. You can contribute new plugins inside an application folder (for example, `projects/kiwi/tools/` or `projects/kiwi/system/` of a Kiwi built from its recipe) and publish them on [mk8.tools](https://mk8.tools):
- **Tools:** Specialized mathematical or operational computational units running in `"on-demand"` lifecycle mode (e.g., Sentiment Analysis, File System tools).
- **Agents:** Intelligent orchestrators utilizing prompt instructions and structured skill specs.
- Ensure your plugin contains a compliant `plugin.json` declaring its type, launcher parameters, subscribes/publishes namespaces, and capability schemas (following the **Plugin Manual**, [en](docs/en/PLUGIN_MANUAL.md#21-pluginjson-reference) · [pt](docs/pt/PLUGIN_MANUAL.md#21-referência-do-pluginjson)).

### 3. Core Infrastructure Enhancements
You can contribute directly to the core kernel logic inside the `kernel/` folder:
- **Interceptors:** Enhancing or writing new implementations of `EventInterceptor` (like security token validation or compression filters).
- **Performance Optimizations:** Tuning UDS length-prefixed frame parsers or improving the throughput of the per-connection reader (virtual) and writer (platform) threads.
- **Routing Rules:** Optimizing bidding auctions (`CapabilityInterceptor`), route caching, or idle sweepers / supervision (`PluginInterceptor`).

### 4. Code Submission Flow
1. Fork the repository.
2. Create a branch for your feature (`git checkout -b feature/amazing-plugin`).
3. Format your Java code conforming to standard conventions.
4. Verify your changes: `jbang tests/KernelTests.java` (kernel regression tests), `jbang tests/AgentTests.java` (agent runtime), `jbang tests/InstallerTests.java` (Kiwi installer), `jbang tests/DocExamplesTests.java` (the manuals' examples), `jbang tests/ToolsTests.java` (the Kiwi tools), `jbang tests/AgentPluginsTests.java` (the Kiwi agents) and `jbang tests/Smoke.java` (builds every entry point and runs every demo project end-to-end). Kernel and agent changes should come with a test. Respect the [decoupling rules](docs/en/ARCHITECTURE.md#decoupling-rules): never read another plugin's files, include its code, or touch its process — use capabilities and events.
5. Commit your changes (`git commit -m 'feat: add image resizing tool plugin'`).
6. Push to the branch (`git push origin feature/amazing-plugin`).
7. Open a Pull Request.

---

## 🛠 Technical Stack & Requirements

To contribute code, ensure your environment has:
- **JDK 21** or higher (leveraging Virtual Threads and Unix Domain Sockets support).
- **JBang** installed and configured in your terminal PATH.
- **Git** configured locally.

---

## ⚖️ Code of Conduct

By participating in this project, you agree to maintain a respectful, inclusive, and collaborative environment for everyone in the community.

---

## 📝 License

By contributing, you agree that your contributions will be licensed under the **Apache License 2.0**.
