///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 26+
//DEPS org.openjfx:javafx-controls:26
//SOURCES ../agent/Agent.java
//SOURCES Onboard.java
//SOURCES BuilderModel.java
//SOURCES Overrides.java
//SOURCES New.java
//SOURCES PluginSwap.java
//FILES i18n/builder_en_US.properties=i18n/builder_en_US.properties
//FILES i18n/builder_pt_BR.properties=i18n/builder_pt_BR.properties
//RUNTIME_OPTIONS --enable-native-access=javafx.graphics

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.*;
import java.util.function.*;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.*;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.CubicCurve;
import javafx.stage.Stage;

/**
 * MK8Builder — an MK8 application in a window: its plugins as boxes and what each one uses, the
 * agents with their models and prompts, the system plugins' options, the tools and the keys.
 *
 *   jbang mk8 builder <app>
 *
 * It reads the application's files (BuilderModel), running or not. What it changes: the keys and
 * variables of the application's .env and, by Overrides, the agents' models and prompt files and the
 * system plugins' options, which count when the application starts again. With the application
 * stopped, it also installs, updates and removes plugins of mk8.tools (PluginSwap). The texts
 * are in i18n/ (en-US and pt-BR); what a plugin says of itself is shown as its author wrote it.
 * A process of its own: the other mk8 commands do not load JavaFX.
 */
public class Builder extends Application {

    static Path app;

    private final TabPane tabs = new TabPane();
    private final Map<String, ListView<BuilderModel.Box>> lists = new HashMap<>();   // by plugin type
    private final Map<String, ScrollPane> scrolls = new HashMap<>();                // the details beside each list
    private TableView<BuilderModel.Variable> variables;                              // the table of the Keys tab
    private Label outcome;                                                          // what the last save or test there said
    private Label changed;                                                          // the same, of the open agent's model or system plugin's options
    private Label fileChanged;                                                      // and of its open file
    private final Map<String, String> openFiles = new HashMap<>(), drafts = new HashMap<>();   // the prompt file open by agent; what was typed and not saved, by agent/file
    private JsonNode catalog;                                                       // of mk8.tools; null until the tab is opened
    private String sought = "";                                                     // the search in it
    private TableView<BuilderModel.Offer> offers;                                   // its table
    private Label swapped;                                                          // and what the last installation or removal said
    private boolean working;                                                        // one is being done
    private BuilderModel model;
    private ResourceBundle texts;
    private String language;

    public static void main(String[] args) {
        Path root = App.mk8Root(Path.of(System.getProperty("user.dir")));
        if (root == null) { System.err.println("mk8 builder: run inside the MK8 folder"); System.exit(2); }
        try { app = App.dir(root, args); }
        catch (IllegalArgumentException e) { System.err.println("mk8 builder: " + e.getMessage()); System.exit(2); }
        try { launch(args); }
        catch (RuntimeException e) {
            for (Throwable t = e; t != null; t = t.getCause())
                if (t instanceof UnsupportedOperationException) {        // JavaFX: no display on this machine
                    System.err.println("mk8 builder: this machine has no screen (" + t.getMessage() + "); use jbang mk8 onboard and jbang mk8 health");
                    System.exit(1);
                }
            throw e;
        }
    }

    @Override public void start(Stage stage) throws Exception {
        model = BuilderModel.load(app);
        stage.setTitle("MK8Builder — " + model.name);
        stage.setScene(new Scene(view(BuilderModel.language(BuilderModel.savedLanguage(BuilderModel.preferences()), Locale.getDefault())), 1100, 700));
        stage.setOnCloseRequest(e -> {
            if (working) { say(swapped, false, t("store.wait")); e.consume(); return; }      // a copy is being tested
            if (!drafts.isEmpty() && !confirm(t("file.close", String.join(", ", drafts.keySet())))) e.consume();
        });
        stage.show();
    }

    /** The whole window in one language; the open tab stays open when the language changes. */
    TabPane view(String chosen) {
        language = chosen;
        texts = ResourceBundle.getBundle("i18n.builder", Locale.forLanguageTag(chosen), ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
        int open = Math.max(0, tabs.getSelectionModel().getSelectedIndex());
        Tab store = tab(t("tab.store"), store());
        store.selectedProperty().addListener((o, was, is) -> { if (is && catalog == null) read(offers, swapped); });      // mk8.tools is asked only when it is opened
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getTabs().setAll(tab(t("tab.map"), map()), tab(t("tab.agents"), plugins("agent")), tab(t("tab.system"), plugins("system")),
                tab(t("tab.tools"), plugins("tool")), store, tab(t("tab.keys"), keys()), tab(t("tab.about"), about()));
        tabs.getSelectionModel().select(open);
        return tabs;
    }

    private String t(String key, Object... values) {
        return values.length == 0 ? texts.getString(key) : new MessageFormat(texts.getString(key), Locale.forLanguageTag(language)).format(values);
    }

    // ── Map ──────────────────────────────────────────────────────────────────

    private Node map() {
        Map<String, Button> buttons = new LinkedHashMap<>();
        Pane lines = new Pane();
        VBox side = page();
        side.setPrefWidth(320); side.setMinWidth(320);
        side.getChildren().add(note(t("map.hint")));

        VBox rows = page();
        rows.getChildren().add(note(t("map.count", model.boxes.size(), count("agent"), count("system"), count("tool"))));
        if (!model.problems.isEmpty()) rows.getChildren().add(styled(t("map.problems", String.join("; ", model.problems)), "-fx-text-fill: #e74c3c;"));
        String[] selected = {null};
        Runnable draw = () -> draw(lines, buttons, selected[0]);
        for (String type : List.of("agent", "system", "tool")) {
            FlowPane row = new FlowPane(10, 10);
            for (BuilderModel.Box b : of(type)) {
                Button button = box(b);
                button.setOnAction(e -> {
                    selected[0] = b.id();
                    side.getChildren().setAll(summary(b));
                    draw.run();
                });
                buttons.put(b.id(), button);
                row.getChildren().add(button);
            }
            rows.getChildren().addAll(title(typeName(type)), row);
        }
        rows.setSpacing(12);
        rows.setStyle("");
        StackPane canvas = new StackPane(lines, rows);                                          // the lines pass behind the boxes
        canvas.layoutBoundsProperty().addListener((o, was, is) -> Platform.runLater(draw));      // the boxes moved
        BorderPane pane = new BorderPane(scroll(canvas));
        pane.setRight(scroll(side));
        return pane;
    }

    private Button box(BuilderModel.Box b) {
        boolean ready = b.missing().isEmpty() && !b.lost();
        Label state = styled("● " + (ready ? t("box.ready") : b.lost() ? t("box.lost") : t("box.missing")), "-fx-font-size: 11px; -fx-text-fill: " + (ready ? "#27ae60;" : "#e74c3c;"));
        VBox content = new VBox(2, styled(b.id(), "-fx-font-weight: bold; -fx-text-fill: #2c3e50;"),
                styled(b.plugin().version(), "-fx-font-size: 11px; -fx-text-fill: #555555;"), state);
        content.getChildren().forEach(l -> ((Label) l).setWrapText(false));      // one line each: every box the same height
        Button button = new Button(null, content);
        button.setPrefWidth(132);
        button.setAlignment(Pos.CENTER_LEFT);
        button.setAccessibleText(b.id() + ", " + state.getText());
        button.setStyle(boxStyle(b.type(), false));
        return button;
    }

    private static String boxStyle(String type, boolean selected) {
        String fill = switch (type) { case "agent" -> "#e8f4f8"; case "system" -> "#fef9e7"; default -> "#ffffff"; };
        String border = selected ? "#2980b9" : switch (type) { case "agent" -> "#baddf0"; case "system" -> "#f5e1a4"; default -> "#cfd6da"; };
        return "-fx-background-color: " + fill + "; -fx-border-color: " + border + "; -fx-border-width: " + (selected ? 2 : 1)
                + "; -fx-border-radius: 5; -fx-background-radius: 5; -fx-cursor: hand;";
    }

    /** The lines from the selected box to the ones it uses; the others fade. */
    private void draw(Pane lines, Map<String, Button> buttons, String selected) {
        lines.getChildren().clear();
        if (selected == null) return;
        Set<String> uses = model.uses(model.box(selected));
        buttons.forEach((id, b) -> {
            b.setOpacity(id.equals(selected) || uses.contains(id) ? 1 : 0.35);
            b.setStyle(boxStyle(model.box(id).type(), id.equals(selected)));
        });
        Bounds from = lines.sceneToLocal(buttons.get(selected).localToScene(buttons.get(selected).getBoundsInLocal()));
        for (String id : uses) {
            Bounds to = lines.sceneToLocal(buttons.get(id).localToScene(buttons.get(id).getBoundsInLocal()));
            boolean below = to.getMinY() >= from.getMaxY(), above = to.getMaxY() <= from.getMinY();
            double y1 = below ? from.getMaxY() : from.getMinY(), y2 = above ? to.getMaxY() : to.getMinY();
            double bend = below ? 30 : -30, end = above ? 30 : -30;               // same row: an arc over the boxes
            CubicCurve c = new CubicCurve(from.getCenterX(), y1, from.getCenterX(), y1 + bend, to.getCenterX(), y2 + end, to.getCenterX(), y2);
            c.setFill(null);
            c.setStroke(Color.web("#2980b9", 0.55));
            c.setStrokeWidth(1.5);
            lines.getChildren().add(c);
        }
    }

    private List<Node> summary(BuilderModel.Box b) {
        List<Node> out = new ArrayList<>(List.of(title(b.id() + " " + b.plugin().version())));
        out.addAll(common(b));
        Button open = button(t("detail.open"), "#2980b9");
        open.setOnAction(e -> {
            tabs.getSelectionModel().select(1 + List.of("agent", "system", "tool").indexOf(b.type()));
            lists.get(b.type()).getSelectionModel().select(b);
            lists.get(b.type()).scrollTo(b);
        });
        out.add(open);
        return out;
    }

    // ── Agents, system, tools ────────────────────────────────────────────────

    private Node plugins(String type) {
        ListView<BuilderModel.Box> list = new ListView<>();
        list.getItems().setAll(of(type));
        list.setPrefWidth(220);
        list.setCellFactory(v -> new ListCell<>() {
            @Override protected void updateItem(BuilderModel.Box b, boolean empty) {
                super.updateItem(b, empty);
                setText(empty || b == null ? null : b.id());
            }
        });
        lists.put(type, list);
        VBox detail = page();
        detail.getChildren().add(note(t("detail.choose")));
        ScrollPane scroll = scroll(detail);
        scrolls.put(type, scroll);
        BorderPane pane = new BorderPane(scroll);
        pane.setLeft(list);
        list.getSelectionModel().selectedItemProperty().addListener((o, was, b) -> {
            if (b == null) return;
            detail.getChildren().setAll(detail(b));
            if ("system".equals(type)) pane.setRight(readme(b));          // what each option is, beside it
        });
        return pane;
    }

    private List<Node> detail(BuilderModel.Box b) {
        List<Node> out = new ArrayList<>(List.of(title(b.id() + " " + b.plugin().version())));
        if ("agent".equals(b.type())) out.addAll(agent(b));
        out.addAll(common(b));
        if ("system".equals(b.type())) out.addAll(options(b));
        return out;
    }

    /** What every plugin has: description, what is not set, what it uses, who uses it, its capabilities. */
    private List<Node> common(BuilderModel.Box b) {
        List<Node> out = new ArrayList<>();
        if (!b.missing().isEmpty()) out.add(field(t("detail.missing"), String.join(", ", b.missing()), "-fx-text-fill: #e74c3c;"));
        out.add(field(t("detail.description"), b.plugin().manifest().path("description").asText(""), ""));
        out.add(field(t("detail.uses"), names(model.uses(b)), ""));
        out.add(field(t("detail.usedBy"), names(model.boxes.stream().filter(o -> model.uses(o).contains(b.id())).map(BuilderModel.Box::id).toList()), ""));
        List<String> capabilities = new ArrayList<>();
        b.plugin().manifest().path("capabilities").forEach(c -> capabilities.add(c.path("name").asText("")));
        out.add(field(t("detail.capabilities"), names(capabilities), ""));
        return out;
    }

    private String names(Collection<String> all) { return all.isEmpty() ? t("detail.none") : String.join(", ", all); }

    private List<Node> agent(BuilderModel.Box b) {
        AgentConfig c = BuilderModel.config(b);
        List<Node> out = new ArrayList<>();
        if (c.llm() != null) {
            out.addAll(modelForm(b, c));
        }
        if (c.agent() != null) out.add(field(t("agent.limits"), t("agent.limits.value", c.agent().maxRoundsOrDefault(),
                c.agent().maxToolCallsOrDefault(), c.agent().maxDelegationsOrDefault()), ""));
        out.add(prompt(b));
        return out;
    }

    // ── An agent's prompt ────────────────────────────────────────────────────

    /** The whole prompt to read, or one of its files to edit. */
    private Node prompt(BuilderModel.Box b) {
        ComboBox<String> files = new ComboBox<>();
        VBox editor = new VBox(8);
        files.getItems().add("");                                         // the whole prompt
        try { files.getItems().addAll(BuilderModel.files(b)); }
        catch (Exception e) { return note(t("agent.prompt.error", String.valueOf(e.getMessage()))); }
        files.setCellFactory(v -> fileCell(b));
        files.setButtonCell(fileCell(b));
        files.valueProperty().addListener((o, was, file) -> {
            openFiles.put(b.id(), file);
            try { editor.getChildren().setAll(file.isEmpty() ? whole(b) : editor(b, file)); }
            catch (Exception e) { editor.getChildren().setAll(note(t("agent.prompt.error", String.valueOf(e.getMessage())))); }
        });
        String open = openFiles.getOrDefault(b.id(), "");
        files.setValue(files.getItems().contains(open) ? open : "");
        return new VBox(8, styled(t("agent.prompt"), "-fx-font-weight: bold;"), files, editor);
    }

    private ListCell<String> fileCell(BuilderModel.Box b) {
        return new ListCell<>() {
            @Override protected void updateItem(String file, boolean empty) {
                super.updateItem(file, empty);
                Overrides.Change c = empty || file == null ? null : b.file(file);
                setText(empty || file == null ? null : file.isEmpty() ? t("file.whole")
                        : file + (c == null ? "" : " — " + (c.lost() ? t("box.lost") : t("file.changed"))));
            }
        };
    }

    private List<Node> whole(BuilderModel.Box b) throws Exception {
        TextArea text = area(BuilderModel.prompt(b));
        text.setEditable(false);
        return List.of(note(t("agent.prompt.note")), text);
    }

    /** One file: save, back to the author's, and the comparison; when an update replaced it, the two versions and reapply. */
    private List<Node> editor(BuilderModel.Box b, String file) throws Exception {
        String saved = BuilderModel.text(b, file), key = b.id() + "/" + file;
        Overrides.Change c = b.file(file);
        TextArea text = area(drafts.getOrDefault(key, saved));
        Label result = styled("", "");
        fileChanged = result;
        if (drafts.containsKey(key)) say(result, false, t("file.draft"));
        text.textProperty().addListener((o, was, is) -> {                // kept while the window is open
            if (is.equals(saved)) drafts.remove(key); else drafts.put(key, is);
            if (is.equals(saved)) result.setText(""); else say(result, false, t("file.draft"));
        });
        Button save = button(t("file.save"), "#27ae60");
        save.setOnAction(e -> change(b, () -> { model.saveFile(b, file, text.getText()); drafts.remove(key); }, t("file.saved"), result));
        HBox buttons = new HBox(10, save);
        List<Node> out = new ArrayList<>();
        if (c != null) {
            Button restore = button(t("agent.restore"), "#e74c3c");
            restore.setOnAction(e -> change(b, () -> { model.restore(b, List.of(file)); drafts.remove(key); }, t("agent.restored"), result));
            buttons.getChildren().add(restore);
        }
        if (c != null && c.lost()) {
            Button again = button(t("agent.reapply"), "#2980b9");
            again.setOnAction(e -> change(b, () -> { model.reapply(b, List.of(file)); drafts.remove(key); }, t("file.saved"), result));
            boolean same = Objects.equals(c.original(), c.now());
            out.add(lostBox(same ? t("file.lost.same") : t("file.lost.changed"), again));
        }
        out.addAll(List.of(note(t("file.note")), text, buttons, result));
        if (c != null) {
            JsonNode author = c.lost() ? c.now() : c.original();
            out.add(styled(t("file.compare"), "-fx-font-weight: bold;"));
            out.add(note(t("file.compare.note")));
            out.add(comparison(BuilderModel.compare(author == null ? "" : author.asText(), c.chosen().asText())));
        }
        return out;
    }

    /** The author's lines in red, the owner's in green, the common ones plain. */
    private static Node comparison(List<String> lines) {
        VBox box = new VBox();
        for (String line : lines) {
            String colors = switch (line.charAt(0)) { case '-' -> "-fx-background-color: #fdecea; -fx-text-fill: #c0392b;"; case '+' -> "-fx-background-color: #e9f7ef; -fx-text-fill: #1e8449;"; default -> "-fx-text-fill: #555555;"; };
            Label l = styled(line.equals("…") ? line : line.charAt(0) + " " + line.substring(1), MONOSPACE + colors);
            l.setMaxWidth(Double.MAX_VALUE);
            box.getChildren().add(l);
        }
        box.setStyle("-fx-border-color: #cfd6da; -fx-background-color: white; -fx-padding: 6;");
        return box;
    }

    private static final String MONOSPACE = "-fx-font-family: 'Consolas', 'Menlo', 'monospace'; -fx-font-size: 13px;";

    private static TextArea area(String text) {
        TextArea area = new TextArea(text);
        area.setWrapText(true);
        area.setPrefRowCount(18);
        area.setStyle(MONOSPACE);
        return area;
    }

    /** What an update replaced, and the button that writes it again. */
    private VBox lostBox(String what, Button again) {
        VBox box = new VBox(6, styled(t("agent.lost"), "-fx-font-weight: bold; -fx-text-fill: #e74c3c;"), styled(what, ""), note(t("agent.lost.note")), again);
        box.setStyle("-fx-border-color: #e74c3c; -fx-border-radius: 5; -fx-padding: 10;");
        return box;
    }

    // ── An agent's model ─────────────────────────────────────────────────────

    /** The model, its fallbacks and the token limit: save, back to the author's, and reapply what an update replaced. */
    private List<Node> modelForm(BuilderModel.Box b, AgentConfig c) {
        TextField name = new TextField(c.llm().modelOrDefault()), fallbacks = new TextField(String.join(", ", BuilderModel.fallbacks(b))),
                tokens = new TextField(String.valueOf(c.plugin().llmMaxTokens()));
        tokens.setMaxWidth(120);
        Label result = styled("", "");
        changed = result;
        List<Node> out = new ArrayList<>();
        out.addAll(lostFields(b, result));
        Button save = button(t("agent.save"), "#27ae60");
        save.setOnAction(e -> change(b, () -> model.saveModel(b, name.getText(), fallbacks.getText(), tokens.getText()), t("agent.saved"), result));
        HBox buttons = buttons(b, save, result);
        out.addAll(List.of(input(b, "/llm/model", name), input(b, "/llm/fallbacks", fallbacks), input(b, "/llm/maxTokens", tokens),
                note(t("agent.model.note", BuilderModel.provider(b))), buttons, result));
        return out;
    }

    /** The fields an update replaced, with the button that reapplies them; nothing when there is none. */
    private List<Node> lostFields(BuilderModel.Box b, Label result) {
        List<Overrides.Change> lost = b.fields().stream().filter(Overrides.Change::lost).toList();
        if (lost.isEmpty()) return List.of();
        Button again = button(t("agent.reapply"), "#2980b9");
        again.setOnAction(e -> change(b, () -> model.reapply(b, lost.stream().map(Overrides.Change::field).toList()), t("agent.saved"), result));
        return List.of(lostBox(String.join("\n", lost.stream().map(c -> fieldName(c.field()) + ": " + shown(c.field(), c.chosen())).toList()), again));
    }

    /** Save and, when the owner changed a field, back to the author's values. */
    private HBox buttons(BuilderModel.Box b, Button save, Label result) {
        HBox buttons = new HBox(10, save);
        List<String> fields = b.fields().stream().map(Overrides.Change::field).toList();
        if (fields.isEmpty()) return buttons;
        Button restore = button(t("agent.restore"), "#e74c3c");
        restore.setOnAction(e -> change(b, () -> model.restore(b, fields), t("agent.restored"), result));
        buttons.getChildren().add(restore);
        return buttons;
    }

    /** A field with its name and, when the owner changed it, the author's value. */
    private Node input(BuilderModel.Box b, String field, Node value) {
        VBox box = new VBox(2, styled(fieldName(field), "-fx-font-weight: bold;"), value);
        b.changes().stream().filter(c -> c.field().equals(field) && !c.lost()).forEach(c -> box.getChildren().add(note(t("agent.original", shown(field, c.original())))));
        return box;
    }

    private String fieldName(String field) {
        return switch (field) { case "/llm/model" -> t("agent.model"); case "/llm/fallbacks" -> t("agent.fallbacks"); case "/llm/maxTokens" -> t("agent.tokens");
            default -> field.substring(1).replace('/', '.'); };
    }

    private String shown(String field, JsonNode value) {
        if (value == null) return t("agent.default");
        if (value.isBoolean()) return value.asBoolean() ? t("options.yes") : t("options.no");
        if (!field.equals("/llm/fallbacks")) return BuilderModel.typed(value);
        List<String> names = new ArrayList<>();
        value.forEach(f -> names.add(f.path("model").asText("")));
        return names(names);
    }

    interface Change { void run() throws Exception; }

    /** Changes the plugin, then reads the application again and says how it went, with the same plugin open. */
    private void change(BuilderModel.Box b, Change change, String done, Label result) {
        boolean ofFile = result == fileChanged;
        try {
            change.run();
            model = BuilderModel.load(app);
        } catch (BuilderModel.Refused e) {
            say(result, false, switch (e.code) { case "tokens" -> t("refused.tokens"); case "blank" -> t("refused.blank");
                case "integer" -> t("refused.integer", fieldName(e.field)); case "number" -> t("refused.number", fieldName(e.field));
                case "list" -> t("refused.list", fieldName(e.field)); case "retyped" -> t("refused.retyped", fieldName(e.field)); default -> t("refused.model"); });
            inSight(b.type(), result);
            return;
        } catch (Exception e) { say(result, false, t("agent.error", String.valueOf(e.getMessage()))); inSight(b.type(), result); return; }
        double at = scrolls.get(b.type()).getVvalue();
        view(language);
        lists.get(b.type()).getSelectionModel().select(model.box(b.id()));
        lists.get(b.type()).scrollTo(model.box(b.id()));
        Label now = ofFile ? fileChanged : changed;
        say(now, true, done);
        lists.get(b.type()).requestFocus();                              // else the first field takes it, and the page goes to the top
        Platform.runLater(() -> { scrolls.get(b.type()).setVvalue(at); inSight(b.type(), now); });    // where the button was
    }

    /** Goes to the message when it is out of sight: Reapply is above a long form, its answer below. */
    private void inSight(String type, Label message) {
        ScrollPane page = scrolls.get(type);
        page.applyCss();
        page.layout();
        double seen = page.getViewportBounds().getHeight(), hidden = page.getContent().getBoundsInLocal().getHeight() - seen;
        Bounds at = page.getContent().sceneToLocal(message.localToScene(message.getBoundsInLocal()));
        double top = page.getVvalue() * hidden;
        if (hidden > 0 && (at.getMinY() < top || at.getMaxY() > top + seen)) page.setVvalue(Math.clamp((at.getMaxY() + 20 - seen) / hidden, 0, 1));
    }

    // ── A system plugin's options ────────────────────────────────────────────

    /** A field for each option, by its type: save, back to the author's, and reapply what an update replaced. */
    private List<Node> options(BuilderModel.Box b) {
        Map<String, JsonNode> options = BuilderModel.options(b);
        Label result = styled("", "");
        changed = result;
        List<Node> out = new ArrayList<>(List.of(styled(t("options.title"), "-fx-font-weight: bold; -fx-font-size: 14px; -fx-text-fill: #34495e;")));
        out.addAll(lostFields(b, result));
        if (options.isEmpty() && b.fields().isEmpty()) { out.add(note(t("options.none"))); return out; }
        Map<String, Supplier<String>> typed = new LinkedHashMap<>();
        options.forEach((field, value) -> {
            String kind = BuilderModel.kind(b, field), text = BuilderModel.typed(value);
            if ("boolean".equals(kind)) {
                CheckBox box = new CheckBox(t("options.yes"));
                box.setSelected(value.asBoolean());
                typed.put(field, () -> String.valueOf(box.isSelected()));
                out.add(input(b, field, box));
                return;
            }
            boolean list = "list".equals(kind), line = !list && !text.contains("\n");
            TextInputControl input = line ? new TextField(text) : area(text);
            if (input instanceof TextArea area) area.setPrefRowCount(list ? 2 : 4);
            if (line && !"text".equals(kind)) input.setMaxWidth(120);
            typed.put(field, input::getText);
            out.add(input(b, field, input));
        });
        Button save = button(t("options.save"), "#27ae60");
        save.setOnAction(e -> {
            Map<String, String> now = new LinkedHashMap<>();
            typed.forEach((field, text) -> now.put(field, text.get()));
            change(b, () -> model.saveOptions(b, now), t("agent.saved"), result);
        });
        out.addAll(List.of(note(t("options.note")), buttons(b, save, result), result));
        return out;
    }

    private Node readme(BuilderModel.Box b) {
        String text;
        try { text = BuilderModel.readme(b); }
        catch (Exception e) { text = String.valueOf(e.getMessage()); }
        TextArea area = area(text.isBlank() ? t("options.readme.none") : text);
        area.setEditable(false);
        VBox.setVgrow(area, Priority.ALWAYS);
        VBox page = page();
        page.setPrefWidth(400);
        page.getChildren().addAll(styled("README", "-fx-font-weight: bold;"), area);
        return page;
    }

    // ── Install ──────────────────────────────────────────────────────────────

    /** The plugins of mk8.tools and the ones installed: search, install, update and remove. */
    private Node store() {
        TableView<BuilderModel.Offer> table = table(List.of());
        table.getColumns().add(column(t("keys.name"), 170, BuilderModel.Offer::id));
        table.getColumns().add(column(t("store.type"), 70, BuilderModel.Offer::type));
        table.getColumns().add(column(t("store.state"), 230, this::state));
        table.getColumns().add(column(t("keys.about"), 560, BuilderModel.Offer::about));
        VBox page = page(), form = new VBox(8);
        form.setMinHeight(190);
        TextField search = new TextField(sought);
        search.setPromptText(t("store.search"));
        search.textProperty().addListener((o, was, is) -> { sought = is; listOffers(table); });
        table.getSelectionModel().selectedItemProperty().addListener((o, was, p) -> { if (p != null) form.getChildren().setAll(offer(p)); });
        VBox.setVgrow(table, Priority.ALWAYS);
        Label result = styled("", "");
        form.getChildren().addAll(note(t("store.choose")), result);
        page.getChildren().addAll(note(t("store.note", model.name)), search, table, form);
        offers = table;
        swapped = result;
        listOffers(table);
        return page;
    }

    private void listOffers(TableView<BuilderModel.Offer> table) {
        table.getItems().setAll(model.offers(catalog == null ? KernelEvent.MAPPER.createArrayNode() : catalog, sought));
    }

    private String state(BuilderModel.Offer p) {
        return p.installed() == null ? t("store.available", p.latest()) : p.newer() ? t("store.newer", p.installed(), p.latest()) : t("store.here", p.installed());
    }

    /** Asks mk8.tools for its plugins, off the window's thread; without it, the installed ones can still be removed. */
    private void read(TableView<BuilderModel.Offer> table, Label result) {
        result.setText(t("store.reading"));
        Thread.startVirtualThread(() -> {
            try {
                JsonNode all = PluginSwap.catalog();
                Platform.runLater(() -> { catalog = all; result.setText(""); listOffers(table); });
            } catch (Exception e) { Platform.runLater(() -> say(result, false, t("store.unreachable", String.valueOf(e.getMessage())))); }
        });
    }

    private List<Node> offer(BuilderModel.Offer p) {
        ProgressBar bar = new ProgressBar();
        bar.setMaxWidth(Double.MAX_VALUE);
        bar.setVisible(false);
        Label result = styled("", "");
        HBox buttons = new HBox(10);
        Path root = App.mk8Root(app);
        if (p.latest() != null && (p.installed() == null || p.newer())) {
            boolean update = p.installed() != null;
            Button go = button(update ? t("store.update", p.latest()) : t("store.install"), "#27ae60");
            go.setOnAction(e -> {
                if (update && !confirm(t("store.update.ask", p.id()))) return;
                swap(p, buttons, bar, result, () -> PluginSwap.install(root, app, p.id(), () -> Platform.runLater(() -> result.setText(t("store.testing"))), true));
            });
            buttons.getChildren().add(go);
        }
        if (p.installed() != null && !p.core()) {
            Button remove = button(t("store.remove"), "#e74c3c");
            String users = names(model.boxes.stream().filter(b -> model.uses(b).contains(p.id())).map(BuilderModel.Box::id).toList());
            remove.setOnAction(e -> {
                if (confirm(t("store.remove.ask", p.id(), users))) swap(p, buttons, bar, result, () -> { PluginSwap.remove(app, p.id()); return List.of(); });
            });
            buttons.getChildren().add(remove);
        }
        swapped = result;
        List<Node> out = new ArrayList<>(List.of(styled(p.id(), "-fx-font-weight: bold; -fx-font-size: 14px; -fx-text-fill: #34495e;"),
                note(p.author().isEmpty() ? p.about() : t("store.author", p.author()) + " " + p.about())));
        if (p.core()) out.add(note(t("store.core")));
        out.addAll(List.of(buttons, bar, result));
        return out;
    }

    interface Swap { List<String> run() throws Exception; }

    /** Installs or removes off the window's thread; until it ends, nothing else can be changed. */
    private void swap(BuilderModel.Offer p, HBox buttons, ProgressBar bar, Label result, Swap swap) {
        working(true, buttons, bar);
        result.setStyle("");
        result.setText(t("store.checking"));
        Thread.startVirtualThread(() -> {
            try {
                List<String> done = swap.run();
                BuilderModel now = BuilderModel.load(app);
                Platform.runLater(() -> {
                    working(false, buttons, bar);
                    model = now;
                    if (done.isEmpty()) drafts.keySet().removeIf(d -> d.startsWith(p.id() + "/"));
                    view(language);
                    offers.getItems().stream().filter(o -> o.id().equals(p.id())).findFirst().ifPresent(o -> { offers.getSelectionModel().select(o); offers.scrollTo(o); });
                    say(swapped, true, done.isEmpty() ? t("store.removed", p.id()) : installed(done));
                });
            } catch (Exception e) {
                String why = !(e instanceof BuilderModel.Refused r) ? t("store.failed", String.valueOf(e.getMessage())) : switch (r.code) {
                    case "running" -> t("store.running", model.name); case "needed" -> t("store.needed", r.field);
                    case "account" -> t("store.account", r.field); case "core" -> t("store.core"); default -> t("store.latest", r.field); };
                Platform.runLater(() -> { working(false, buttons, bar); say(result, false, why); });
            }
        });
    }

    /** What was installed, and what is left for the owner: a key, the setup, a choice to reapply. */
    private String installed(List<String> ids) {
        List<String> out = new ArrayList<>(List.of(t("store.installed", String.join(", ", ids))));
        for (String id : ids) {
            BuilderModel.Box b = model.box(id);
            if (!b.missing().isEmpty()) out.add(t("store.missing", id, String.join(", ", b.missing())));
            if (b.plugin().manifest().path("setup").isObject()) out.add(t("store.setup", id, model.name));
            if (b.lost()) out.add(t("store.lost", id));
        }
        return String.join("\n", out);
    }

    private void working(boolean now, HBox buttons, ProgressBar bar) {
        working = now;
        Tab here = tabs.getSelectionModel().getSelectedItem();
        tabs.getTabs().stream().filter(o -> o != here).forEach(o -> o.setDisable(now));
        offers.setDisable(now);
        buttons.setDisable(now);
        bar.setVisible(now);
    }

    // ── Keys, about ──────────────────────────────────────────────────────────

    private Node keys() {
        TableView<BuilderModel.Variable> table = table(model.variables);
        table.getColumns().add(column(t("keys.name"), 230, BuilderModel.Variable::key));
        table.getColumns().add(column(t("keys.state"), 200, v -> v.source() != null ? v.source()
                : v.missing() ? t("keys.missing") : v.vault() ? t("keys.vault") : t("keys.unset")));
        table.getColumns().add(column(t("keys.plugins"), 230, v -> String.join(", ", v.plugins())));
        table.getColumns().add(column(t("keys.about"), 380, BuilderModel.Variable::about));
        VBox page = page(), form = new VBox(8);
        VBox.setVgrow(table, Priority.ALWAYS);
        form.setMinHeight(150);
        form.getChildren().add(note(t("keys.choose")));
        table.getSelectionModel().selectedItemProperty().addListener((o, was, v) -> { if (v != null) form.getChildren().setAll(form(v)); });
        page.getChildren().addAll(note(t("keys.note")), table, form);
        variables = table;
        return page;
    }

    /** One key or variable: its value (a secret's is never shown), test, save and remove. */
    private List<Node> form(BuilderModel.Variable v) {
        List<Node> out = new ArrayList<>(List.of(styled(v.key(), "-fx-font-weight: bold; -fx-font-size: 14px; -fx-text-fill: #34495e;")));
        if (!v.about().isBlank()) out.add(note(v.about()));
        if (!v.editable()) {
            out.add(note(v.personal() ? t("keys.personal", model.name) : t("keys.system")));
            return out;
        }
        TextField field = v.secret() ? new PasswordField() : new TextField(model.value(v));
        field.setPromptText(v.secret() && v.source() != null ? t("keys.stored") : t("keys.type"));
        HBox.setHgrow(field, Priority.ALWAYS);
        Label result = styled("", "");
        HBox row = new HBox(10, field);
        if (v.llmUrl() != null) {
            Button test = button(t("keys.test"), "#2980b9");
            test.setOnAction(e -> test(v, field.getText().isBlank() ? model.value(v) : field.getText().strip(), test, result));
            row.getChildren().add(test);
        }
        Button save = button(t("keys.save"), "#27ae60");
        save.setOnAction(e -> save(v, field.getText(), result));
        row.getChildren().add(save);
        if (v.source() != null) {
            Button remove = button(t("keys.remove"), "#e74c3c");
            remove.setOnAction(e -> {
                if (confirm(t("keys.remove.ask", v.key()))) save(v, null, result);
            });
            row.getChildren().add(remove);
        }
        out.addAll(List.of(row, result));
        outcome = result;
        return out;
    }

    /** Saves (null removes), then reads the application again: what is missing changes on the map too. */
    private void save(BuilderModel.Variable v, String value, Label result) {
        try {
            model.save(v, value);
            model = BuilderModel.load(app);
        } catch (BuilderModel.Refused e) {
            say(result, false, switch (e.code) { case "empty" -> t("refused.empty"); case "characters" -> t("refused.characters"); default -> t("refused.fixed"); });
            return;
        } catch (Exception e) { say(result, false, t("keys.error", String.valueOf(e.getMessage()))); return; }
        view(language);
        variables.getItems().stream().filter(n -> n.key().equals(v.key())).findFirst().ifPresent(n -> {
            variables.getSelectionModel().select(n);
            variables.scrollTo(n);
        });
        say(outcome, true, value == null ? t("keys.removed") : t("keys.saved"));
    }

    /** Asks the provider, off the window's thread. */
    private void test(BuilderModel.Variable v, String key, Button test, Label result) {
        if (key.isBlank()) { say(result, false, t("refused.empty")); return; }
        test.setDisable(true);
        result.setStyle("");
        result.setText(t("keys.testing"));
        Thread.startVirtualThread(() -> {
            int status = 0;
            try { status = Onboard.probeLlmKey(v.llmUrl(), key); } catch (Exception unreachable) { }
            int s = status;
            Platform.runLater(() -> {
                test.setDisable(false);
                if (s >= 200 && s < 300) say(result, true, t("keys.accepted", v.llmUrl()));
                else say(result, false, s == 401 || s == 403 ? t("keys.refused", v.llmUrl()) : s == 0 ? t("keys.unreachable", v.llmUrl()) : t("keys.answer", v.llmUrl(), String.valueOf(s)));
            });
        });
    }

    private boolean confirm(String question) {
        Alert ask = new Alert(Alert.AlertType.CONFIRMATION, question, ButtonType.OK, ButtonType.CANCEL);
        ask.setHeaderText(null);
        ask.initOwner(tabs.getScene().getWindow());
        return ask.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private static void say(Label l, boolean good, String text) {
        l.setStyle("-fx-font-weight: bold; -fx-text-fill: " + (good ? "#27ae60;" : "#e74c3c;"));
        l.setText(text);
    }

    private Node about() {
        VBox page = page();
        ToggleGroup group = new ToggleGroup();
        HBox choice = new HBox(15, styled(t("about.language"), "-fx-font-weight: bold;"));
        Label problem = styled("", "-fx-text-fill: #e74c3c;");
        for (String l : BuilderModel.LANGUAGES) {
            Locale locale = Locale.forLanguageTag(l);
            String name = locale.getDisplayLanguage(locale);
            RadioButton r = new RadioButton(name.substring(0, 1).toUpperCase(locale) + name.substring(1));
            r.setToggleGroup(group);
            r.setSelected(l.equals(language));
            r.setOnAction(e -> {
                if (l.equals(language)) return;
                try { BuilderModel.saveLanguage(BuilderModel.preferences(), l); }
                catch (Exception x) { problem.setText(t("about.language.error", String.valueOf(x.getMessage()))); return; }
                view(l);
            });
            choice.getChildren().add(r);
        }
        page.getChildren().addAll(styled("MK8Builder", "-fx-font-size: 24px; -fx-font-weight: bold; -fx-text-fill: #2c3e50;"),
                styled(t("about.text"), ""), note(t("about.stage")), new Separator(), choice, problem);
        return page;
    }

    // ── Pieces ───────────────────────────────────────────────────────────────

    private List<BuilderModel.Box> of(String type) { return model.boxes.stream().filter(b -> b.type().equals(type)).toList(); }
    private int count(String type) { return of(type).size(); }
    private String typeName(String type) { return switch (type) { case "agent" -> t("tab.agents"); case "system" -> t("tab.system"); default -> t("tab.tools"); }; }

    private static Tab tab(String name, Node content) { return new Tab(name, content); }

    private static VBox page() {
        VBox page = new VBox(10);
        page.setPadding(new Insets(20));
        page.setStyle("-fx-background-color: #f4f4f4;");
        return page;
    }

    private static ScrollPane scroll(Region content) {
        ScrollPane s = new ScrollPane(content);
        s.setFitToWidth(true);
        s.setStyle("-fx-background-color: transparent; -fx-background: #f4f4f4;");
        return s;
    }

    private static Button button(String text, String color) {
        Button b = new Button(text);
        b.setMinWidth(Region.USE_PREF_SIZE);
        b.setStyle("-fx-background-color: " + color + "; -fx-text-fill: white; -fx-font-weight: bold; -fx-cursor: hand;");
        return b;
    }

    private static Label styled(String text, String style) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.setStyle(style);
        return l;
    }
    private static Label title(String text) { return styled(text, "-fx-font-size: 16px; -fx-font-weight: bold; -fx-text-fill: #2c3e50;"); }
    private static Label note(String text)  { return styled(text, "-fx-text-fill: #555555; -fx-font-size: 12px;"); }
    private static Node field(String name, String value, String style) { return new VBox(2, styled(name, "-fx-font-weight: bold;"), styled(value, style)); }

    private static <T> TableView<T> table(List<T> rows) {
        TableView<T> table = new TableView<>();
        table.getItems().setAll(rows);
        return table;
    }
    private static <T> TableColumn<T, String> column(String name, double width, Function<T, String> value) {
        TableColumn<T, String> c = new TableColumn<>(name);
        c.setPrefWidth(width);
        c.setCellValueFactory(row -> new SimpleStringProperty(value.apply(row.getValue())));
        return c;
    }
}
