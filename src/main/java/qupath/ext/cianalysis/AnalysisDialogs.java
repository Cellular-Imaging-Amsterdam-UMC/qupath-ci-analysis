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
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.io.IOException;

final class AnalysisDialogs {
    @FunctionalInterface
    interface BatchSelection {
        void run(java.util.List<qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage>> images,
                 boolean annotations, boolean detections);
    }

    static void batch(qupath.lib.gui.QuPathGUI gui, Stage stage, java.util.List<qupath.lib.projects.ProjectImageEntry<java.awt.image.BufferedImage>> images,
                      boolean annotations, boolean detections, BatchSelection action) {
        var dialog = CiUi.<ButtonType>dialog();
        dialog.setTitle("Run on Selected Images");
        dialog.initOwner(stage);
        dialog.setResizable(true);
        var entries = qupath.lib.gui.dialogs.ProjectDialogs.createImageChoicePane(gui, images, java.util.List.of(),
                "Move images to the right to include them in the batch.");
        entries.setId("analysis-batch-images");
        entries.setPrefSize(620, 310);
        var useAnnotations = new CheckBox("Annotations");
        useAnnotations.setSelected(annotations);
        var useDetections = new CheckBox("Detections");
        useDetections.setSelected(detections);
        var run = new ButtonType("Run Batch", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(run, ButtonType.CANCEL);
        var runControl = dialog.getDialogPane().lookupButton(run);
        runControl.setId("analysis-batch-confirm");
        runControl.disableProperty().bind(javafx.beans.binding.Bindings.isEmpty(entries.getTargetItems())
                .or(useAnnotations.selectedProperty().not().and(useDetections.selectedProperty().not())));
        dialog.getDialogPane().setContent(new VBox(10,
                new Label("Choose project images. The script runs once per image on its saved measurements."),
                new HBox(10, useAnnotations, useDetections), entries));
        dialog.setResultConverter(choice -> {
            if (choice == run)
                action.run(java.util.List.copyOf(entries.getTargetItems()),
                        useAnnotations.isSelected(), useDetections.isSelected());
            return choice;
        });
        dialog.show();
    }
    static void preview(Stage stage, InputSource capture) {
        var dialog = CiUi.<Void>dialog();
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
                    description = ScriptJob.describe(error);
                }
                String value = description;
                Platform.runLater(() -> {
                    if (dialog.isShowing())
                        text.setText(value);
                });
            });
        } catch (IOException | RuntimeException error) {
            text.setText(ScriptJob.describe(error));
        }
        dialog.show();
    }

    @FunctionalInterface
    interface InputSource {
        AnalysisInput capture() throws IOException;
    }

    static void settings(Stage owner, StringProperty python, StringProperty rscript) {
        var dialog = dialog(owner, "CI Analysis Settings");
        var apply = new ButtonType("Save Settings", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(apply, ButtonType.CANCEL);
        var pythonControls = runtimeControls(dialog, ScriptLanguage.PYTHON, python);
        var rControls = runtimeControls(dialog, ScriptLanguage.R, rscript);
        dialog.getDialogPane().lookupButton(apply).addEventFilter(ActionEvent.ACTION, event -> {
            if (!pythonControls.validatePath() || !rControls.validatePath()) {
                event.consume();
                return;
            }
            python.set(pythonControls.path());
            rscript.set(rControls.path());
        });
        dialog.setOnHidden(event -> {
            pythonControls.stop();
            rControls.stop();
        });
        dialog.getDialogPane().setContent(new VBox(14, pythonControls.panel(), new javafx.scene.control.Separator(), rControls.panel()));
        dialog.show();
    }

    private static RuntimeControls runtimeControls(Dialog<ButtonType> dialog, ScriptLanguage language, StringProperty preference) {
        var executable = new TextField(preference.get());
        executable.setPromptText("Use the Standalone Full runtime");
        executable.setId("analysis-" + language.settingsKey() + "-path");
        var browse = CiUi.button("Browse…");
        browse.setOnAction(event -> {
            var chooser = new FileChooser();
            chooser.setTitle("Choose a " + language.executableLabel() + " Executable");
            var selection = chooser.showOpenDialog(dialog.getDialogPane().getScene().getWindow());
            if (selection != null)
                executable.setText(selection.getAbsolutePath());
        });
        HBox.setHgrow(executable, Priority.ALWAYS);
        var row = new HBox(8, executable, browse);
        row.setAlignment(Pos.CENTER_LEFT);
        var test = CiUi.button("Test " + language);
        var info = new Label(automaticRuntimeHint(language));
        info.setWrapText(true);
        info.setId("analysis-" + language.settingsKey() + "-status");
        var runningTest = new java.util.concurrent.atomic.AtomicReference<ScriptJob>();
        test.setOnAction(event -> {
            ScriptLanguage.Runtime runtime;
            try {
                runtime = language.runtime(executable.getText().strip());
            } catch (IOException error) {
                info.setText(ScriptJob.describe(error));
                return;
            }
            var job = new ScriptJob();
            runningTest.set(job);
            test.setDisable(true);
            info.setText("Checking " + language + " and its libraries…");
            Thread.ofVirtual().name("ci-analysis-test-runtime").start(() -> {
                String detail;
                try {
                    int exit = job.test(runtime);
                    detail = (exit == 0 ? language + " is ready.\n" : language + " test failed.\n") + job.logText();
                } catch (IOException | InterruptedException | RuntimeException error) {
                    detail = ScriptJob.describe(error);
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
        return new RuntimeControls(language, executable, info, runningTest,
                new VBox(7, new Label(language.executableLabel() + " executable"), row, test, info));
    }

    private static String automaticRuntimeHint(ScriptLanguage language) {
        try {
            return "Automatic runtime: " + language.runtime("").executable();
        } catch (IOException error) {
            return "Choose an executable, or leave this empty to use the Standalone Full runtime.";
        }
    }

    private record RuntimeControls(ScriptLanguage language, TextField executable, Label info,
                                   java.util.concurrent.atomic.AtomicReference<ScriptJob> runningTest, VBox panel) {
        String path() { return executable.getText().strip(); }

        boolean validatePath() {
            if (path().isEmpty())
                return true;
            try {
                language.runtime(path());
                return true;
            } catch (IOException error) {
                info.setText(ScriptJob.describe(error));
                return false;
            }
        }

        void stop() {
            var job = runningTest.getAndSet(null);
            if (job != null)
                job.cancel();
        }
    }

    private static Dialog<ButtonType> dialog(Stage owner, String title) {
        var dialog = CiUi.<ButtonType>dialog();
        dialog.initOwner(owner);
        dialog.setTitle(title);
        dialog.setResizable(true);
        dialog.getDialogPane().setPrefWidth(610);
        return dialog;
    }
}
