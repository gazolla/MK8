///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS com.fasterxml.jackson.core:jackson-databind:2.17.2
//DEPS com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.17.2
//DEPS com.sun.mail:jakarta.mail:2.0.1
//SOURCES ../../../../kernel/KernelEvent.java
//SOURCES ../../../../kernel/Log.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginConfig.java
//SOURCES ../../../../kernel/interceptors/plugin/PluginBase.java
//SOURCES ../../helpers/SecretClient.java
//SOURCES ../../helpers/Workspace.java

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.activation.DataHandler;
import jakarta.activation.FileDataSource;
import jakarta.mail.*;
import jakarta.mail.internet.*;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

/**
 * EmailSenderTool — sends one email over SMTP (Gmail by default), with an optional attachment.
 *
 * Capability: tool.email.send {to, subject, body, attachment?}
 *   (the former Portuguese names emaildestino / titulo / msg / anexo are still accepted)
 *
 * Safety: exactly one recipient; the attachment must be a file inside workspace/ (no other file of
 * the machine can be mailed out); the sender address and its app password come from the vault
 * (EMAIL_SMTP_USERNAME, EMAIL_SMTP_PASSWORD), so no personal address lives in plugin.json.
 */
public class EmailSenderTool {

    static final String EVT_TRIGGER = "capability.tool.email.send";
    static final String SOURCE_ID   = "email-sender-tool";
    static final String TIMEOUT_MS  = "20000";
    static PluginConfig config;

    public static void main(String[] args) throws Exception {
        KernelEvent.initLogging();
        config = PluginConfig.load("plugin.json");
        PluginBase.run("plugin.json", KernelEvent.DEFAULT_SOCKET, EmailSenderTool::handle);
    }

    static void handle(String json, OutputStream out) throws Exception {
        KernelEvent event = KernelEvent.MAPPER.readValue(json, KernelEvent.class);
        if (!EVT_TRIGGER.equals(event.type())) return;

        try {
            JsonNode input = KernelEvent.MAPPER.readTree(event.payload()).path("input");
            JsonNode cfg = config.raw().path("config");

            InternetAddress to = recipient(field(input, "to", "emaildestino"));
            String subject = sanitizeHeader(field(input, "subject", "titulo"));
            String body = field(input, "body", "msg");
            String attachment = field(input, "attachment", "anexo");
            Path file = attachment.isBlank() ? null : attachmentPath(attachment);

            String username = SecretClient.get("EMAIL_SMTP_USERNAME");
            String password = SecretClient.get("EMAIL_SMTP_PASSWORD");
            if (username == null || username.isBlank() || password == null || password.isBlank())
                throw new IllegalStateException("secret " + (username == null || username.isBlank()
                        ? "EMAIL_SMTP_USERNAME" : "EMAIL_SMTP_PASSWORD")
                        + " is not set: provide the sender address and its SMTP app password via the vault");

            Properties props = smtpProperties(
                    cfg.path("mail.smtp.host").asText("smtp.gmail.com"),
                    cfg.path("mail.smtp.port").asText("587"));

            Session session = Session.getInstance(props, new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    return new PasswordAuthentication(username, password);
                }
            });

            MimeMessage message = new MimeMessage(session);
            message.setFrom(new InternetAddress(username));
            message.setRecipient(Message.RecipientType.TO, to);
            message.setSubject(subject, "UTF-8");

            if (file == null) {
                message.setText(body, "UTF-8");
            } else {
                MimeMultipart multipart = new MimeMultipart();
                MimeBodyPart text = new MimeBodyPart();
                text.setText(body, "UTF-8");
                multipart.addBodyPart(text);
                MimeBodyPart part = new MimeBodyPart();
                part.setDataHandler(new DataHandler(new FileDataSource(file.toFile())));
                part.setFileName(sanitizeHeader(file.getFileName().toString()));
                multipart.addBodyPart(part);
                message.setContent(multipart);
            }

            Transport.send(message);
            reply(event, "capability.result", Map.of("result", "Email sent to " + to.getAddress()
                    + (file == null ? "" : " with attachment " + file.getFileName())), out);

        } catch (Exception e) {
            reply(event, "capability.error", Map.of("reason", "email not sent: " + e.getMessage()), out);
        }
    }

    /** The value of {@code name}, or of its former Portuguese name. */
    static String field(JsonNode input, String name, String legacy) {
        return input.path(name).asText(input.path(legacy).asText("")).strip();
    }

    /** Exactly one, syntactically valid address. */
    static InternetAddress recipient(String to) throws AddressException {
        if (to.isBlank()) throw new IllegalArgumentException("'to' is required");
        InternetAddress[] all = InternetAddress.parse(to, true);
        if (all.length != 1) throw new IllegalArgumentException("exactly one recipient is allowed, got " + all.length);
        all[0].validate();
        return all[0];
    }

    static Properties smtpProperties(String host, String port) {
        Properties props = new Properties();
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");
        props.put("mail.smtp.starttls.required", "true");
        props.put("mail.smtp.ssl.checkserveridentity", "true");
        props.put("mail.smtp.host", host);
        props.put("mail.smtp.port", port);
        props.put("mail.smtp.connectiontimeout", TIMEOUT_MS);
        props.put("mail.smtp.timeout", TIMEOUT_MS);
        props.put("mail.smtp.writetimeout", TIMEOUT_MS);
        return props;
    }

    static String sanitizeHeader(String value) {
        return SafePath.stripControlChars(value, false);
    }

    /** An existing regular file inside workspace/ ("workspace/" prefix optional). */
    static Path attachmentPath(String attachment) throws java.io.IOException {
        String rel = attachment.replace('\\', '/');
        if (rel.startsWith("workspace/")) rel = rel.substring("workspace/".length());
        Path p = SafePath.resolveWithin(Workspace.ROOT, rel);
        if (!Files.isRegularFile(p)) throw new IllegalArgumentException("attachment not found in workspace/: " + attachment);
        return p;
    }

    static void reply(KernelEvent event, String type, Map<String, ?> body, OutputStream out) throws Exception {
        PluginBase.publish(KernelEvent.withCorrelation(type, KernelEvent.MAPPER.writeValueAsString(body),
                SOURCE_ID, event.correlationId(), event.sessionId()), out);
    }
}
