package qupath.ext.cianalysis;

import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

final class McpDialogs {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private final AnalysisWindow window;
    private final Stage stage = new Stage();
    private final Label status = new Label();
    private final Button toggle = new Button();
    private final Button codex = new Button("Copy Codex Setup");
    private final Button claude = new Button("Copy Claude Code Setup");
    private final TextArea events = new TextArea();

    McpDialogs(Stage owner, AnalysisWindow window) {
        this.window = window;
        stage.initOwner(owner);
        stage.initModality(Modality.NONE);
        stage.setTitle("Local MCP");
        stage.setMinWidth(500);
        stage.setMinHeight(320);
        var description = new Label("Enable local clients to read, edit and run this project's Python scripts and inspect their output.");
        description.setWrapText(true);
        status.setWrapText(true);
        status.setId("analysis-mcp-session-status");
        toggle.setId("analysis-mcp-toggle");
        toggle.setOnAction(event -> {
            try {
                if (window.currentMcp() == null)
                    window.enableMcp();
                else
                    window.disableMcp();
                refresh();
            } catch (IOException | RuntimeException error) {
                status.setText("Could not enable Local MCP. " + PythonJob.describe(error));
                log(status.getText());
            }
        });
        codex.setOnAction(event -> copySetup(false));
        claude.setOnAction(event -> copySetup(true));
        events.setId("analysis-mcp-log");
        events.setEditable(false);
        events.setWrapText(true);
        events.getStyleClass().add("analysis-log");
        VBox.setVgrow(events, Priority.ALWAYS);
        var copy = new Button("Copy Log");
        copy.disableProperty().bind(events.textProperty().isEmpty());
        copy.setOnAction(event -> copy(events.getText()));
        var close = new Button("Close");
        close.setOnAction(event -> stage.hide());
        var root = new VBox(10, description, new HBox(7, toggle, codex, claude), status,
                new Label("MCP Activity"), events, new HBox(7, copy, close));
        root.getStyleClass().add("ci-analysis");
        root.setPadding(new Insets(13));
        var scene = new Scene(root, 640, 410);
        scene.getStylesheets().addAll(owner.getScene().getStylesheets());
        stage.setScene(scene);
    }

    void show() {
        refresh();
        stage.show();
        stage.toFront();
    }

    void refresh() {
        var directory = window.scriptDirectory();
        boolean enabled = window.currentMcp() != null;
        toggle.setText(enabled ? "Disable Local MCP" : "Enable for This Project");
        toggle.setDisable(!enabled && directory == null);
        codex.setDisable(!enabled);
        claude.setDisable(!enabled);
        if (enabled)
            status.setText("Enabled for " + directory.getParent().getFileName()
                    + ". Switching projects or closing CI Analysis ends the session.");
        else
            status.setText(directory == null ? "Open a local QuPath project first." : "Local MCP is off.");
    }

    void log(String message) {
        events.appendText(LocalTime.now().format(TIME) + "  " + message.replace('\n', ' ').replace('\r', ' ') + "\n");
        if (events.getLength() > 32_768)
            events.deleteText(0, events.getLength() - 30_000);
        events.positionCaret(events.getLength());
    }

    void close() {
        stage.close();
    }

    private void copySetup(boolean claudeCode) {
        try {
            var session = window.currentMcp();
            if (session == null)
                throw new IOException("Enable Local MCP to copy its setup command.");
            var bridge = session.bridge();
            var python = window.pythonInterpreter();
            var command = (claudeCode ? "claude mcp add --transport stdio --scope local " : "codex mcp add ")
                    + "qupath-ci-analysis -- " + quote(python) + " -u " + quote(bridge.adapter())
                    + " --session " + quote(bridge.descriptor());
            if (copy(command))
                log((claudeCode ? "Claude Code" : "Codex") + " setup command copied");
        } catch (IOException | RuntimeException error) {
            log(PythonJob.describe(error));
        }
    }

    private static boolean copy(String value) {
        var content = new ClipboardContent();
        content.putString(value);
        return Clipboard.getSystemClipboard().setContent(content);
    }

    private static String quote(Path path) {
        return "'" + path.toString().replace("'", System.getProperty("os.name").startsWith("Windows") ? "''" : "'\\''") + "'";
    }
}
