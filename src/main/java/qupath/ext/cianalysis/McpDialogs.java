package qupath.ext.cianalysis;

import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

import java.io.IOException;
import java.nio.file.Path;

final class McpDialogs {
    static void setup(Stage stage, AnalysisWindow window) {
        var dialog = dialog(stage, "Local MCP");
        var description = new Label("Allow local clients to read this project's Python scripts and input column names, "
                + "propose script changes, and request runs. Review changes and confirm each requested run in QuPath.");
        description.setWrapText(true);
        var status = new Label();
        status.setWrapText(true);
        status.setId("analysis-mcp-session-status");
        var toggle = new Button();
        toggle.setId("analysis-mcp-toggle");
        var codex = new Button("Copy Codex Setup");
        var claude = new Button("Copy Claude Code Setup");
        Runnable refresh = () -> {
            boolean enabled = window.currentMcp() != null;
            toggle.setText(enabled ? "Disable Local MCP" : "Enable for This Project");
            toggle.setDisable(!enabled && window.scriptDirectory() == null);
            codex.setDisable(!enabled);
            claude.setDisable(!enabled);
            if (enabled)
                status.setText("Enabled for this project until you disable it, switch projects, or close CI Analysis.");
            else
                status.setText(window.scriptDirectory() == null ? "Open a local QuPath project first." : "Local MCP is off.");
        };
        toggle.setOnAction(event -> {
            try {
                if (window.currentMcp() == null)
                    window.enableMcp();
                else
                    window.disableMcp();
                refresh.run();
            } catch (IOException | RuntimeException error) {
                status.setText("Could not enable Local MCP. " + PythonJob.describe(error));
            }
        });
        codex.setOnAction(event -> copySetup(window, status, false));
        claude.setOnAction(event -> copySetup(window, status, true));
        dialog.setOnShown(event -> refresh.run());
        var project = window.projectProperty();
        javafx.beans.InvalidationListener changed = value -> refresh.run();
        project.addListener(changed);
        dialog.setOnHidden(event -> project.removeListener(changed));
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        dialog.getDialogPane().setContent(new VBox(12, description, toggle, status, new HBox(7, codex, claude)));
        refresh.run();
        dialog.show();
    }

    private static void copySetup(AnalysisWindow window, Label status, boolean claude) {
        try {
            var session = window.currentMcp();
            if (session == null)
                throw new IOException("Enable Local MCP to copy its setup command.");
            var bridge = session.bridge();
            var python = window.pythonInterpreter();
            var command = (claude ? "claude mcp add --transport stdio --scope local " : "codex mcp add ")
                    + "qupath-ci-analysis -- " + quote(python) + " -u " + quote(bridge.adapter())
                    + " --session " + quote(bridge.descriptor());
            var content = new ClipboardContent();
            content.putString(command);
            status.setText(Clipboard.getSystemClipboard().setContent(content)
                    ? "Setup command copied. Run it in your terminal." : "Could not copy the setup command.");
        } catch (IOException | RuntimeException error) {
            status.setText(PythonJob.describe(error));
        }
    }

    private static String quote(Path path) {
        return "'" + path.toString().replace("'", System.getProperty("os.name").startsWith("Windows") ? "''" : "'\\''") + "'";
    }

    static void review(Stage stage, AnalysisWindow window, McpSession session) {
        var original = session.pending();
        if (original == null)
            return;
        var dialog = dialog(stage, "Review MCP Request");
        var scope = window.runScope();
        var request = new javafx.beans.property.SimpleObjectProperty<>(original);
        var title = new Label(original.name());
        title.getStyleClass().add("analysis-section-title");
        var input = new Label("Run input · " + scope.description());
        input.setWrapText(true);
        var details = new Label(original.runRequested()
                ? "Review the script below. Confirm Run executes this exact copy on the displayed input."
                : "Review the proposed Python script and save it to apply the change.");
        details.setWrapText(true);
        var text = code(original.source());
        text.setId("analysis-mcp-review-source");
        var preview = new TabPane(new Tab(original.proposal() ? "Proposed Script" : "Script to Run", text));
        if (original.original() != null)
            preview.getTabs().add(new Tab("Current File", code(original.original())));
        preview.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        var error = new Label();
        error.setId("analysis-mcp-review-status");
        error.setWrapText(true);
        var panel = new VBox(8, title, details, input, preview, error);
        panel.getStyleClass().add("ci-analysis");
        VBox.setVgrow(preview, javafx.scene.layout.Priority.ALWAYS);
        dialog.getDialogPane().setPrefWidth(760);
        dialog.getDialogPane().setContent(panel);
        var save = new ButtonType("Save Script", ButtonBar.ButtonData.OTHER);
        var confirm = new ButtonType("Confirm Run", ButtonBar.ButtonData.OTHER);
        var decline = new ButtonType("Decline", ButtonBar.ButtonData.OTHER);
        var buttons = dialog.getDialogPane().getButtonTypes();
        if (original.proposal())
            buttons.add(save);
        if (original.runRequested())
            buttons.add(confirm);
        buttons.addAll(decline, ButtonType.CLOSE);

        var saveButton = (Button) dialog.getDialogPane().lookupButton(save);
        if (saveButton != null) {
            saveButton.setId("analysis-mcp-save");
            saveButton.addEventFilter(ActionEvent.ACTION, event -> {
                event.consume();
                try {
                    window.saveMcpProposal(session, request.get());
                    request.set(session.pending());
                    if (request.get() == null) {
                        dialog.close();
                    } else {
                        saveButton.setDisable(true);
                        error.setText("Script saved. The run is awaiting your confirmation.");
                    }
                } catch (IOException | RuntimeException failure) {
                    error.setText(PythonJob.describe(failure));
                }
            });
        }
        var confirmButton = (Button) dialog.getDialogPane().lookupButton(confirm);
        if (confirmButton != null) {
            confirmButton.setId("analysis-mcp-confirm");
            confirmButton.setDefaultButton(false);
            confirmButton.addEventFilter(ActionEvent.ACTION, event -> {
                event.consume();
                try {
                    window.confirmMcpRun(session, request.get(), scope);
                    dialog.close();
                } catch (IOException | RuntimeException failure) {
                    error.setText(PythonJob.describe(failure));
                }
            });
        }
        var declineButton = (Button) dialog.getDialogPane().lookupButton(decline);
        declineButton.setId("analysis-mcp-decline");
        declineButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            session.discard(request.get());
            dialog.close();
        });
        dialog.show();
    }

    private static TextArea code(String source) {
        var area = new TextArea(source);
        area.setEditable(false);
        area.setWrapText(false);
        area.setPrefRowCount(19);
        area.getStyleClass().add("analysis-log");
        return area;
    }

    private static Dialog<ButtonType> dialog(Stage stage, String title) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(stage);
        dialog.setTitle(title);
        dialog.setResizable(true);
        dialog.getDialogPane().setPrefWidth(590);
        dialog.getDialogPane().setPadding(new Insets(13));
        dialog.getDialogPane().getStylesheets().addAll(stage.getScene().getStylesheets());
        return dialog;
    }
}
