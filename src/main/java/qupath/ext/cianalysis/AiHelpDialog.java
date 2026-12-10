package qupath.ext.cianalysis;

import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Screen;
import javafx.stage.Stage;
import qupath.lib.common.GeneralTools;
import qupath.lib.gui.prefs.QuPathStyleManager;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Executor;

/** One place to connect a client, copy a prompt, or download the skill for manual use. */
final class AiHelpDialog {
    private static final PseudoClass DARK = PseudoClass.getPseudoClass("dark");
    private static final PseudoClass RUNNING = PseudoClass.getPseudoClass("running");
    private static final String PROMPT = AnalysisAssets.text("prompt.txt").stripTrailing();
    private final Stage stage = new Stage();
    private final AnalysisWindow window;
    private final boolean windows = GeneralTools.isWindows();
    private final RadioButton claude = new RadioButton("Claude Code");
    private final RadioButton codex = new RadioButton("Codex");
    private final Label status = label("", "analysis-ai-status-text");
    private final Label connectionInstructions = label("", "analysis-muted");
    private final Label requestInstructions = label("", "analysis-muted");
    private final Label feedback = label("", "analysis-ai-feedback");
    private final TextArea command = preview("analysis-ai-command", "MCP setup command", 108);
    private final TextArea prompt = preview("analysis-ai-prompt", "Analysis prompt", 154);
    private final CheckBox include = new CheckBox("Include measurement column names");
    private final Button copyCommand = button("Copy MCP Command", "analysis-ai-setup");
    private final Button copyPrompt = button("Copy Prompt", "analysis-ai-copy-prompt");
    private final Button openMcp = button("Open Local MCP", "analysis-ai-open-mcp");
    private final Region statusDot = new Region();
    private String schema = "";
    private int schemaRequest;

    AiHelpDialog(Stage owner, AnalysisWindow window, Executor worker, AnalysisDialogs.InputSource source, Runnable onClosed) {
        this.window = window;
        stage.initOwner(owner);
        stage.initModality(Modality.NONE);
        stage.setTitle("AI Help");
        stage.setMinWidth(535);
        stage.setMinHeight(395);
        CIAnalysisExtension.Icon.apply(stage);

        var clients = new ToggleGroup();
        claude.setId("analysis-ai-claude");
        codex.setId("analysis-ai-codex");
        claude.setToggleGroup(clients);
        codex.setToggleGroup(clients);
        codex.setSelected(true);
        claude.setMinWidth(Region.USE_PREF_SIZE);
        codex.setMinWidth(Region.USE_PREF_SIZE);
        var clientChoices = new HBox(20, claude, codex);
        clientChoices.setAlignment(Pos.CENTER_LEFT);

        status.setId("analysis-ai-mcp-status");
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, Priority.ALWAYS);
        statusDot.getStyleClass().add("analysis-ai-status-dot");
        var statusName = label("Local MCP", "analysis-ai-status-title");
        statusName.setMinWidth(Region.USE_PREF_SIZE);
        var connection = new HBox(8, statusDot, statusName, status, openMcp);
        connection.setAlignment(Pos.CENTER_LEFT);
        connection.getStyleClass().add("analysis-ai-connection");
        openMcp.managedProperty().bind(openMcp.visibleProperty());
        openMcp.setOnAction(event -> window.showMcpDialog());

        var title = label("Connect your AI assistant", "analysis-title");
        var intro = label("Create and run Python, R, or QuPath Groovy analyses for your QuPath project.", "analysis-muted");
        var hero = new HBox(12, CIAnalysisExtension.Icon.view(36), new VBox(3, title, intro));
        hero.setAlignment(Pos.CENTER_LEFT);
        var header = new VBox(12, hero, connection);
        header.getStyleClass().add("analysis-ai-header");

        include.setId("analysis-ai-schema");
        include.setTooltip(new Tooltip("Adds column names from the current CI Analysis input."));
        var choose = step("1", "Choose your AI client", clientChoices);
        var connect = step("2", "Connect once", copyCommand, connectionInstructions, command);
        var send = step("3", "Send your analysis request", copyPrompt, requestInstructions, include, prompt);
        copyPrompt.getStyleClass().add("analysis-primary");
        var cards = new VBox(10, choose, connect, send);
        cards.getStyleClass().add("analysis-ai-steps");
        var scroll = new ScrollPane(cards);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("analysis-ai-scroll");

        var download = button("Download Skill", "analysis-ai-download");
        download.setOnAction(event -> saveSkill(worker));
        var close = button("Close", "analysis-ai-close");
        close.setCancelButton(true);
        close.setOnAction(event -> close());
        var footerNote = label("For manual use without MCP, attach the skill with the prompt.", "analysis-muted");
        feedback.visibleProperty().bind(feedback.textProperty().isNotEmpty());
        feedback.managedProperty().bind(feedback.visibleProperty());
        var footerText = new VBox(2, footerNote, feedback);
        footerText.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(footerText, Priority.ALWAYS);
        var footer = new HBox(10, download, footerText, close);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.getStyleClass().add("analysis-ai-footer");

        var root = new BorderPane(scroll, header, null, footer, null);
        root.getStyleClass().addAll("ci-analysis", "analysis-ai-help");
        var screens = Screen.getScreensForRectangle(owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight());
        var display = (screens.isEmpty() ? Screen.getPrimary() : screens.getFirst()).getVisualBounds();
        var scene = new Scene(root, Math.min(740, display.getWidth() - 32), Math.min(720, display.getHeight() - 55));
        scene.getStylesheets().addAll(owner.getScene().getStylesheets());
        stage.setScene(scene);

        ChangeListener<QuPathStyleManager.StyleOption> theme = (value, before, after) ->
                root.pseudoClassStateChanged(DARK, QuPathStyleManager.getStyleColorScheme() == ColorScheme.DARK);
        QuPathStyleManager.selectedStyleProperty().addListener(theme);
        theme.changed(null, null, null);
        ChangeListener<String> connectionChanged = (value, before, after) -> {
            include.setSelected(false);
            refreshConnection();
        };
        window.mcpStatusProperty().addListener(connectionChanged);
        clients.selectedToggleProperty().addListener((value, before, after) -> {
            feedback.setText("");
            refreshConnection();
            refreshPrompt();
        });
        include.selectedProperty().addListener((value, before, after) -> loadSchema(source, worker, after));
        copyCommand.setOnAction(event -> copy(command.getText(), "MCP command copied."));
        copyPrompt.setOnAction(event -> copy(prompt.getText(), "Prompt copied."));
        stage.setOnHidden(event -> {
            schemaRequest++;
            window.mcpStatusProperty().removeListener(connectionChanged);
            QuPathStyleManager.selectedStyleProperty().removeListener(theme);
            onClosed.run();
        });
        refreshConnection();
        refreshPrompt();
    }

    void show() {
        if (!stage.isShowing())
            stage.show();
        stage.toFront();
    }

    void close() {
        stage.close();
    }

    private String clientName() {
        return claude.isSelected() ? "Claude Code" : "Codex";
    }

    private void refreshConnection() {
        var client = clientName();
        var terminal = windows ? "PowerShell" : "a terminal";
        connectionInstructions.setText((claude.isSelected()
                ? "Run this command in " + terminal + " from the folder you use with Claude Code."
                : "Paste the command into " + terminal + " and press Enter.")
                + " Reopen " + client + " after setup. Already set up? Go to step 3.");
        requestInstructions.setText("Paste the prompt into a chat in " + client + ". Add what you want to analyze and send it.");
        status.setText(window.mcpStatusProperty().get());
        var session = window.currentMcp();
        statusDot.pseudoClassStateChanged(RUNNING, session != null);
        openMcp.setVisible(session == null);
        command.clear();
        if (session == null) {
            command.setPromptText("The command appears when Local MCP is running.");
        } else {
            try {
                var bridge = session.bridge();
                var prefix = claude.isSelected() ? "claude mcp add --transport stdio --scope local " : "codex mcp add ";
                command.setText(prefix + "qupath-ci-analysis -- " + shellQuote(window.pythonInterpreter()) + " -u "
                        + shellQuote(bridge.adapter()) + " --session " + shellQuote(bridge.descriptor()));
                command.positionCaret(0);
            } catch (IOException | RuntimeException error) {
                command.setPromptText("Choose a Python executable in CI Analysis Settings, then reopen AI Help. "
                        + ScriptJob.describe(error));
            }
        }
        copyCommand.setDisable(command.getText().isEmpty());
    }

    private void refreshPrompt() {
        prompt.setText(PROMPT.replace("{client}", clientName()) + schema + "\n\nMy analysis request\n");
        prompt.positionCaret(0);
    }

    private void loadSchema(AnalysisDialogs.InputSource source, Executor worker, boolean selected) {
        int request = ++schemaRequest;
        schema = "";
        refreshPrompt();
        feedback.setText("");
        copyPrompt.setDisable(selected);
        if (!selected)
            return;
        try {
            var input = source.capture();
            feedback.setText("Reading measurement column names…");
            worker.execute(() -> {
                try (input) {
                    var overview = new StringBuilder("\n\nColumn schema\n");
                    input.schema(false).forEach((key, fields) -> overview.append(key).append('\n')
                            .append(String.join("\n", fields)).append("\n\n"));
                    Platform.runLater(() -> finishSchema(request, overview.toString().stripTrailing(), "Column names added to the prompt."));
                } catch (IOException | RuntimeException error) {
                    Platform.runLater(() -> finishSchema(request, "", "Could not add column names. " + ScriptJob.describe(error)));
                }
            });
        } catch (IOException | RuntimeException error) {
            finishSchema(request, "", "Could not add column names. " + ScriptJob.describe(error));
        }
    }

    private void finishSchema(int request, String value, String message) {
        if (request != schemaRequest)
            return;
        if (value.isEmpty())
            include.setSelected(false);
        schema = value;
        refreshPrompt();
        copyPrompt.setDisable(false);
        feedback.setText(message);
    }

    private void saveSkill(Executor worker) {
        var chooser = new FileChooser();
        chooser.setTitle("Save CI Analysis Skill");
        chooser.setInitialFileName("qupath-ci-analysis-skill.zip");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Agent Skill ZIP", "*.zip"));
        var target = chooser.showSaveDialog(stage);
        if (target == null)
            return;
        worker.execute(() -> {
            try {
                AnalysisAssets.saveSkill(target.toPath());
                Platform.runLater(() -> feedback.setText("Skill saved to " + target.getName() + "."));
            } catch (IOException error) {
                Platform.runLater(() -> feedback.setText("Could not save the skill. " + ScriptJob.describe(error)));
            }
        });
    }

    private void copy(String text, String success) {
        var content = new ClipboardContent();
        content.putString(text);
        feedback.setText(Clipboard.getSystemClipboard().setContent(content) ? success : "Could not copy to the clipboard.");
    }

    private String shellQuote(Path path) {
        return "'" + path.toString().replace("'", windows ? "''" : "'\\''") + "'";
    }

    private static TextArea preview(String id, String accessibleText, int height) {
        var text = new TextArea();
        text.setId(id);
        text.setAccessibleText(accessibleText);
        text.setEditable(false);
        text.setWrapText(true);
        text.setPrefHeight(height);
        text.getStyleClass().add("analysis-ai-preview");
        return text;
    }

    private static Label label(String text, String style) {
        var label = new Label(text);
        label.setWrapText(true);
        label.getStyleClass().add(style);
        return label;
    }

    private static Button button(String text, String id) {
        var button = CiUi.button(text);
        button.setId(id);
        button.setMinWidth(Region.USE_PREF_SIZE);
        button.getStyleClass().add("analysis-ai-button");
        return button;
    }

    private static VBox step(String number, String title, Node action, Node... details) {
        var badge = label(number, "analysis-ai-step-number");
        var heading = label(title, "analysis-section-title");
        heading.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(heading, Priority.ALWAYS);
        var row = new HBox(9, badge, heading, action);
        row.setAlignment(Pos.CENTER_LEFT);
        var card = new VBox(7, row);
        card.getChildren().addAll(details);
        card.getStyleClass().add("analysis-ai-step");
        return card;
    }
}
