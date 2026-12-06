// Shared helper — included via //SOURCES by Kiwi channel plugins whose chat shows images and PDFs
// (Telegram). No JBang header (not an entry point). Depends on Channel, KernelClient and KernelEvent.
//
// A channel's Channel.Renderer backed by tool.render: the rendered file is written to the
// workspace's .chat/ folder (never over an owner's file), with preview=true so it is not announced
// again — the channel sends it itself.

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class ChatRender {

    /** Where rendered copies for the chat go, inside the workspace. */
    public static final String DIR = ".chat";
    /** The first render may start the render plugin and its browser. */
    static final long TIMEOUT_MS = 120_000;

    private ChatRender() {}

    /** Renders files of {@code workspace} with tool.render; null (send the original) when it cannot. */
    public static Channel.Renderer viaTool(Path workspace) {
        return (source, format) -> {
            Path root = workspace.toAbsolutePath().normalize(), src = source.toAbsolutePath().normalize();
            if (!src.startsWith(root)) return null;
            String rel = root.relativize(src).toString().replace('\\', '/');
            String parent = rel.contains("/") ? rel.substring(0, rel.lastIndexOf('/') + 1) : "";
            String output = DIR + "/" + parent + Channel.baseName(src.getFileName().toString()) + "." + format;
            try {
                var reply = KernelClient.invoke("tool.render",
                        Map.of("source", rel, "format", format, "output", output, "preview", true), TIMEOUT_MS);
                if (reply == null || !reply.ok()) {
                    System.err.println("[CHAT-RENDER] " + rel + " → " + format + ": "
                            + (reply == null ? "no answer in " + TIMEOUT_MS / 1000 + " s" : reply.payload()));
                    return null;
                }
            } catch (Exception e) {
                System.err.println("[CHAT-RENDER] " + rel + ": " + e.getMessage());
                return null;
            }
            Path out = root.resolve(output).normalize();
            return out.startsWith(root) && Files.isRegularFile(out) ? out : null;
        };
    }
}
