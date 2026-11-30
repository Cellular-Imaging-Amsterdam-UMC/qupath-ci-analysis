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

final class McpDialogs {
    private final AnalysisWindow window;
    private final Stage stage = new Stage();
    private final Label status = new Label();
    private final Button toggle = new Button();
    private final TextArea events = new TextArea();

    McpDialogs(Stage owner, AnalysisWindow window) {
        this.window = window;
        stage.initOwner(owner);
        stage.initModality(Modality.NONE);
        stage.setTitle("Local MCP");
        stage.setMinWidth(500);
        stage.setMinHeight(320);
        status.setWrapText(true);
        status.setId("analysis-mcp-session-status");
        status.textProperty().bind(window.mcpStatusProperty());
        toggle.setId("analysis-mcp-toggle");
        toggle.setOnAction(event -> window.toggleMcp());
        events.setId("analysis-mcp-log");
        events.setEditable(false);
        events.setWrapText(true);
        events.getStyleClass().add("analysis-log");
        events.textProperty().bind(window.mcpActivityProperty());
        events.textProperty().addListener((value, before, after) -> events.positionCaret(events.getLength()));
        VBox.setVgrow(events, Priority.ALWAYS);
        var copy = new Button("Copy Log");
        copy.disableProperty().bind(events.textProperty().isEmpty());
        copy.setOnAction(event -> copy(events.getText()));
        var close = new Button("Close");
        close.setOnAction(event -> stage.hide());
        var root = new VBox(10, new HBox(9, toggle, status),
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
        events.positionCaret(events.getLength());
        stage.toFront();
    }

    void refresh() {
        var directory = window.scriptDirectory();
        boolean enabled = window.currentMcp() != null;
        toggle.setText(enabled ? "Pause Local MCP" : "Start Local MCP");
        toggle.setDisable(!enabled && directory == null);
    }

    void close() {
        status.textProperty().unbind();
        events.textProperty().unbind();
        stage.close();
    }

    private static boolean copy(String value) {
        var content = new ClipboardContent();
        content.putString(value);
        return Clipboard.getSystemClipboard().setContent(content);
    }

}
