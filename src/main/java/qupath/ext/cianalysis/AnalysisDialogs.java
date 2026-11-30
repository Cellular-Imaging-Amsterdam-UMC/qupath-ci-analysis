package qupath.ext.cianalysis;

import javafx.application.Platform;
import javafx.beans.property.StringProperty;
import javafx.event.ActionEvent;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.Executor;

final class AnalysisDialogs {
    @FunctionalInterface
    interface BatchSelection {
        void run(java.util.List<qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage>> images,
                 boolean annotations, boolean detections);
    }

    static void batch(Stage stage, java.util.List<qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage>> images,
                      boolean annotations, boolean detections, BatchSelection action) {
        var dialog = new Dialog<ButtonType>();
        dialog.setTitle("Run on Selected Images");
        dialog.initOwner(stage);
        dialog.setResizable(true);
        var entries = new javafx.scene.control.ListView<qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage>>(
                javafx.collections.FXCollections.observableArrayList(images));
        entries.setId("analysis-batch-images");
        entries.getSelectionModel().setSelectionMode(javafx.scene.control.SelectionMode.MULTIPLE);
        entries.setPrefSize(580, 280);
        entries.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage> entry, boolean empty) {
                super.updateItem(entry, empty);
                setText(empty || entry == null ? null : entry.getImageName() + " [" + entry.getID() + "]");
            }
        });
        var useAnnotations = new CheckBox("Annotations");
        useAnnotations.setSelected(annotations);
        var useDetections = new CheckBox("Detections");
        useDetections.setSelected(detections);
        var run = new ButtonType("Run Batch", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(run, ButtonType.CANCEL);
        var runControl = dialog.getDialogPane().lookupButton(run);
        runControl.setId("analysis-batch-confirm");
        runControl.disableProperty().bind(javafx.beans.binding.Bindings.isEmpty(entries.getSelectionModel().getSelectedItems())
                .or(useAnnotations.selectedProperty().not().and(useDetections.selectedProperty().not())));
        dialog.getDialogPane().setContent(new VBox(10,
                new Label("Choose project images. The script runs once per image on its saved measurements."),
                new HBox(10, useAnnotations, useDetections), entries));
        dialog.setResultConverter(choice -> {
            if (choice == run)
                action.run(java.util.List.copyOf(entries.getSelectionModel().getSelectedItems()),
                        useAnnotations.isSelected(), useDetections.isSelected());
            return choice;
        });
        dialog.show();
    }
    static void preview(Stage stage, InputSource capture) {
        var dialog = new Dialog<Void>();
        dialog.setTitle("Input Preview");
        dialog.initOwner(stage);
        dialog.initModality(javafx.stage.Modality.NONE);
        dialog.setResizable(true);
        var text = new TextArea("Reading input…");
        text.setId("analysis-input-preview-text");
        text.setEditable(false);
        text.setPrefSize(680, 390);
        dialog.getDialogPane().setContent(text);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        try {
            var input = capture.capture();
            Thread.ofVirtual().name("ci-analysis-input-preview").start(() -> {
                String description;
                try (input) {
                    var counts = input.objectCounts();
                    var overview = new StringBuilder(input.label);
                    for (var source : input.schema(false).entrySet()) {
                        overview.append("\n\n").append(source.getKey());
                        var count = counts.get(source.getKey());
                        if (count != null)
                            overview.append(" · ").append(count).append(count == 1 ? " object" : " objects");
                        overview.append(" · ").append(source.getValue().size()).append(" columns\n\n");
                        source.getValue().forEach(column -> overview.append(column).append('\n'));
                    }
                    description = overview.toString();
                } catch (IOException | RuntimeException error) {
                    description = PythonJob.describe(error);
                }
                String value = description;
                Platform.runLater(() -> {
                    if (dialog.isShowing())
                        text.setText(value);
                });
            });
        } catch (IOException | RuntimeException error) {
            text.setText(PythonJob.describe(error));
        }
        dialog.show();
    }

    @FunctionalInterface
    interface InputSource {
        AnalysisInput capture() throws IOException;
    }

    static void aiHelp(Stage owner, Executor worker, InputSource source, AnalysisWindow window) {
        var dialog = dialog(owner, "AI Help");
        dialog.initModality(javafx.stage.Modality.NONE);
        var setup = new ButtonType("Copy Setup Command", ButtonBar.ButtonData.OTHER);
        var copy = new ButtonType("Copy Prompt", ButtonBar.ButtonData.OTHER);
        var download = new ButtonType("Download Skill…", ButtonBar.ButtonData.OTHER);
        dialog.getDialogPane().getButtonTypes().addAll(setup, copy, download, ButtonType.CLOSE);

        var clients = new ToggleGroup();
        var claude = new RadioButton("Claude Code");
        claude.setId("analysis-ai-claude");
        claude.setToggleGroup(clients);
        var codex = new RadioButton("Codex");
        codex.setId("analysis-ai-codex");
        codex.setToggleGroup(clients);
        codex.setSelected(true);
        var clientRow = new HBox(12, new Label("AI client"), claude, codex);
        clientRow.setAlignment(Pos.CENTER_LEFT);

        var status = new Label();
        status.textProperty().bind(window.mcpStatusProperty());
        status.setId("analysis-ai-mcp-status");
        status.setWrapText(true);
        var hint = new Label("Run the setup command once in your terminal, then paste the prompt into your AI client.");
        hint.setWrapText(true);

        var prompt = new TextArea();
        prompt.setId("analysis-ai-prompt");
        prompt.setEditable(false);
        prompt.setWrapText(true);
        prompt.setPrefRowCount(12);
        var include = new CheckBox("Include Column Schema");
        include.setId("analysis-ai-schema");
        var baseline = AnalysisAssets.text("prompt.txt");
        var schema = new javafx.beans.property.SimpleStringProperty("");
        Runnable updatePrompt = () -> {
            String client = claude.isSelected() ? "Claude Code" : "Codex";
            prompt.setText(baseline.replace("{client}", client) + schema.get());
        };
        clients.selectedToggleProperty().addListener((value, before, after) -> updatePrompt.run());
        schema.addListener((value, before, after) -> updatePrompt.run());
        updatePrompt.run();

        var generation = new java.util.concurrent.atomic.AtomicInteger();
        include.selectedProperty().addListener((value, before, selected) -> {
            int sequence = generation.incrementAndGet();
            schema.set("");
            if (!selected)
                return;
            try {
                var input = source.capture();
                hint.setText("Reading column names…");
                worker.execute(() -> {
                    try (input) {
                        var overview = new StringBuilder("\n\nColumn schema\n");
                        input.schema(false).forEach((key, fields) -> overview.append(key).append('\n')
                                .append(String.join("\n", fields)).append("\n\n"));
                        Platform.runLater(() -> {
                            if (dialog.isShowing() && sequence == generation.get()) {
                                schema.set(overview.toString());
                                hint.setText("Review the column names before copying.");
                            }
                        });
                    } catch (IOException | RuntimeException error) {
                        Platform.runLater(() -> {
                            if (dialog.isShowing() && sequence == generation.get())
                                hint.setText(PythonJob.describe(error));
                        });
                    }
                });
            } catch (IOException | RuntimeException error) {
                hint.setText(PythonJob.describe(error));
            }
        });

        var setupButton = dialog.getDialogPane().lookupButton(setup);
        setupButton.setId("analysis-ai-setup");
        var setupDisabled = javafx.beans.binding.Bindings.createBooleanBinding(
                () -> window.currentMcp() == null, window.mcpStatusProperty());
        setupButton.disableProperty().bind(setupDisabled);
        setupButton.addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            try {
                var session = window.currentMcp();
                if (session == null)
                    throw new IOException("Start Local MCP in CI Analysis first.");
                var bridge = session.bridge();
                var interpreter = window.pythonInterpreter();
                var client = claude.isSelected() ? "claude mcp add --transport stdio --scope local " : "codex mcp add ";
                var command = client + "qupath-ci-analysis -- " + shellQuote(interpreter) + " -u "
                        + shellQuote(bridge.adapter()) + " --session " + shellQuote(bridge.descriptor());
                hint.setText(copyText(command) ? "Setup command copied. Run it in your terminal." : "Could not copy the command.");
            } catch (IOException | RuntimeException error) {
                hint.setText(PythonJob.describe(error));
            }
        });
        dialog.getDialogPane().lookupButton(copy).addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            hint.setText(copyText(prompt.getText()) ? "Prompt copied." : "Could not copy the prompt.");
        });
        dialog.getDialogPane().lookupButton(download).addEventFilter(ActionEvent.ACTION, event -> {
            event.consume();
            var chooser = new FileChooser();
            chooser.setTitle("Download CI Analysis Skill");
            chooser.setInitialFileName("qupath-ci-analysis-skill.zip");
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Agent Skill ZIP", "*.zip"));
            var target = chooser.showSaveDialog(dialog.getDialogPane().getScene().getWindow());
            if (target == null)
                return;
            worker.execute(() -> {
                try {
                    AnalysisAssets.saveSkill(target.toPath());
                    Platform.runLater(() -> hint.setText("Skill saved to " + target.getName() + "."));
                } catch (IOException error) {
                    Platform.runLater(() -> hint.setText("Could not save the skill. " + PythonJob.describe(error)));
                }
            });
        });
        dialog.setOnHidden(event -> {
            generation.incrementAndGet();
            setupButton.disableProperty().unbind();
            setupDisabled.dispose();
            status.textProperty().unbind();
        });
        dialog.getDialogPane().setContent(new VBox(10, clientRow, status, hint, include, prompt));
        dialog.show();
    }

    private static boolean copyText(String text) {
        var clipboard = new ClipboardContent();
        clipboard.putString(text);
        return Clipboard.getSystemClipboard().setContent(clipboard);
    }

    private static String shellQuote(Path path) {
        return "'" + path.toString().replace("'", System.getProperty("os.name").startsWith("Windows") ? "''" : "'\\''") + "'";
    }

    static void settings(Stage owner, StringProperty preference) {
        var dialog = dialog(owner, "CI Analysis Settings");
        var apply = new ButtonType("Save Settings", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(apply, ButtonType.CANCEL);
        var python = new TextField(preference.get());
        python.setPromptText("Use the Standalone Full interpreter");
        python.setId("analysis-python-path");
        var browse = new Button("Browse…");
        browse.setOnAction(event -> {
            var chooser = new FileChooser();
            chooser.setTitle("Choose a Python Executable");
            var selection = chooser.showOpenDialog(dialog.getDialogPane().getScene().getWindow());
            if (selection != null)
                python.setText(selection.getAbsolutePath());
        });
        HBox.setHgrow(python, Priority.ALWAYS);
        var row = new HBox(8, python, browse);
        row.setAlignment(Pos.CENTER_LEFT);
        var test = new Button("Test Python");
        var info = new Label("Leave the path empty to use the interpreter supplied by the Standalone Full launcher.");
        info.setWrapText(true);
        info.setId("analysis-python-status");
        var runningTest = new java.util.concurrent.atomic.AtomicReference<PythonJob>();
        test.setOnAction(event -> {
            Path executable;
            try {
                executable = PythonJob.interpreter(python.getText().strip());
            } catch (IOException error) {
                info.setText(PythonJob.describe(error));
                return;
            }
            var job = new PythonJob();
            runningTest.set(job);
            test.setDisable(true);
            info.setText("Checking Python, NumPy, pandas, and Matplotlib…");
            Thread.ofVirtual().name("ci-analysis-test-python").start(() -> {
                String detail;
                try {
                    int exit = job.test(executable);
                    detail = (exit == 0 ? "Python is ready.\n" : "Python test failed.\n") + job.updatedLog();
                } catch (IOException | InterruptedException | RuntimeException error) {
                    detail = PythonJob.describe(error);
                }
                String message = detail;
                Platform.runLater(() -> {
                    if (dialog.isShowing()) {
                        info.setText(message);
                        test.setDisable(false);
                    }
                });
                runningTest.compareAndSet(job, null);
            });
        });
        dialog.getDialogPane().lookupButton(apply).addEventFilter(ActionEvent.ACTION, event -> {
            if (!python.getText().isBlank()) {
                try {
                    PythonJob.interpreter(python.getText().strip());
                } catch (IOException error) {
                    event.consume();
                    info.setText(PythonJob.describe(error));
                    return;
                }
            }
            preference.set(python.getText().strip());
        });
        dialog.setOnHidden(event -> {
            var job = runningTest.getAndSet(null);
            if (job != null)
                job.cancel();
        });
        dialog.getDialogPane().setContent(new VBox(10, new Label("Python executable"), row, test, info));
        dialog.show();
    }

    private static Dialog<ButtonType> dialog(Stage owner, String title) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(owner);
        dialog.setTitle(title);
        dialog.setResizable(true);
        dialog.getDialogPane().setPrefWidth(610);
        return dialog;
    }
}
