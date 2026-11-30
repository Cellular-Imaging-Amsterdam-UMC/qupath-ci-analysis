package qupath.ext.cianalysis;

import com.google.gson.*;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import org.fxmisc.flowless.VirtualizedScrollPane;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;

public final class WorkflowAnalysis {
    public static JsonObject configure(QuPathGUI gui, ImageData<BufferedImage> sample, JsonObject old) throws IOException {
        var dialog = new Dialog<JsonObject>();
        dialog.initOwner(gui.getStage());
        dialog.setTitle("CI Analysis · workflow settings");
        var pane = dialog.getDialogPane();
        pane.getStylesheets().add(WorkflowAnalysis.class.getResource("workspace.css").toExternalForm());
        var editor = new PythonEditor();
        try (var resource = AnalysisAssets.open("measurement-summary.py")) {
            editor.load(AnalysisResults.string(old, "script", new String(resource.readAllBytes(), StandardCharsets.UTF_8)));
        }
        var annotations = new CheckBox("Annotations");
        var detections = new CheckBox("Detections");
        annotations.setSelected(old.has("annotations") && old.get("annotations").getAsBoolean());
        detections.setSelected(!old.has("detections") || old.get("detections").getAsBoolean());
        var python = new TextField(AnalysisResults.string(old, "python", ""));
        python.setPromptText("Standalone Full Python");
        var importScript = new Button("Import Python script…");
        var message = new Label("One analysis runs over the combined tables from all input images.");
        message.setWrapText(true);
        importScript.setOnAction(event -> {
            var chooser = new FileChooser();
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Python script", "*.py"));
            var file = chooser.showOpenDialog(gui.getStage());
            if (file != null) try {
                if (Files.size(file.toPath()) > 512 * 1024) throw new IOException("Use a script up to 512 KiB.");
                editor.load(Files.readString(file.toPath()));
            } catch (IOException e) { message.setText(e.getMessage()); }
        });
        var scroll = new VirtualizedScrollPane<>(editor);
        scroll.setPrefHeight(330);
        var content = new VBox(8, message, new javafx.scene.layout.HBox(12, annotations, detections, importScript),
                new Label("Python executable"), python, new Label("Analysis script"), scroll);
        content.setPrefWidth(720);
        pane.setContent(content);
        var save = new ButtonType("Save step", ButtonBar.ButtonData.OK_DONE);
        pane.getButtonTypes().addAll(save, ButtonType.CANCEL);
        pane.lookupButton(save).disableProperty().bind(annotations.selectedProperty().not()
                .and(detections.selectedProperty().not()).or(javafx.beans.binding.Bindings.createBooleanBinding(() -> editor.getText().isBlank(), editor.textProperty())));
        dialog.setResizable(true);
        dialog.setResultConverter(button -> {
            if (button != save) return null;
            var result = new JsonObject();
            result.addProperty("annotations", annotations.isSelected());
            result.addProperty("detections", detections.isSelected());
            result.addProperty("python", python.getText().strip());
            result.addProperty("script", editor.getText());
            return result;
        });
        return dialog.showAndWait().orElse(null);
    }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
             List<ProjectImageEntry<BufferedImage>> entries, JsonObject settings, Path directory,
             BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        var script = AnalysisResults.string(settings, "script", "");
        if (script.isBlank() || script.getBytes(StandardCharsets.UTF_8).length > 512 * 1024)
            throw new IllegalArgumentException("Configure a Python script of up to 512 KiB in CI Analysis.");
        boolean annotations = settings.get("annotations").getAsBoolean();
        boolean detections = settings.get("detections").getAsBoolean();
        var interpreter = PythonJob.interpreter(AnalysisResults.string(settings, "python", ""));
        var job = new PythonJob();
        var monitor = Thread.ofVirtual().start(() -> {
            try {
                while (!cancelled.getAsBoolean()) Thread.sleep(100);
                job.cancel();
            } catch (InterruptedException ignored) {}
        });
        try {
            if (entries.size() == 1) {
                var entry = entries.getFirst();
                var data = entry.readImageData();
                try (var server = data.getServer()) {
                    save(job, interpreter, script, AnalysisInput.fromProjectEntry(project.getPath(), entry, data,
                            annotations, detections), directory, progress);
                }
            } else {
                var input = AnalysisInput.snapshot("Workflow · " + entries.size() + " images", (root, activeJob) ->
                        aggregate(project, entries, annotations, detections, root, activeJob, progress));
                save(job, interpreter, script, input, directory, progress);
            }
        } finally { monitor.interrupt(); }
        return entries;
    }

    private static void save(PythonJob job, Path interpreter, String script, AnalysisInput input,
                             Path directory, BiConsumer<Double, String> progress) throws Exception {
        progress.accept(0.0, "Collecting measurements");
        try (var result = job.run(interpreter, script, input)) {
            if (result.exitCode() != 0)
                throw new IOException("CI Analysis could not finish: " + job.logText());
            progress.accept(0.98, "Saving results");
            OutputPane.writeAtomically(directory.resolve("analysis.zip"), path ->
                    RunArchive.write(path, result, new RunArchive.Selection(result.items(), true, true), job.logText()));
        }
    }

    private static JsonObject aggregate(Project<BufferedImage> project, List<ProjectImageEntry<BufferedImage>> entries,
            boolean annotations, boolean detections, Path root, PythonJob job,
            BiConsumer<Double, String> progress) throws IOException, InterruptedException {
        var parts = new LinkedHashMap<String, List<BatchAnalysis.TablePart>>();
        if (annotations) parts.put("annotations", new ArrayList<>());
        if (detections) parts.put("detections", new ArrayList<>());
        var snapshots = Files.createDirectory(root.resolve("snapshots"));
        for (int i = 0; i < entries.size(); i++) {
            job.checkCancelled();
            var entry = entries.get(i);
            var data = entry.readImageData();
            try (var server = data.getServer()) {
                boolean a = annotations && !data.getHierarchy().getAnnotationObjects().isEmpty();
                boolean d = detections && !data.getHierarchy().getDetectionObjects().isEmpty();
                if (a || d) {
                    var folder = Files.createDirectory(snapshots.resolve(Integer.toString(i)));
                    try (var source = AnalysisInput.fromProjectEntry(project.getPath(), entry, data, a, d)) {
                        var request = source.write(folder, job);
                        for (var file : request.getAsJsonObject("sources").entrySet()) {
                            var csv = folder.resolve(file.getValue().getAsJsonObject().get("path").getAsString());
                            parts.get(file.getKey()).add(new BatchAnalysis.TablePart(entry.getImageName(), entry.getID(), csv));
                        }
                    }
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException interrupted) throw interrupted;
                throw new IOException("Could not read measurements for " + entry.getImageName(), e);
            }
            progress.accept(0.75 * (i + 1) / entries.size(), "Measurements · " + (i + 1) + " / " + entries.size());
        }
        var output = Files.createDirectory(root.resolve("input"));
        var sources = new JsonObject();
        for (var part : parts.entrySet()) {
            if (part.getValue().isEmpty()) continue;
            var merged = output.resolve(part.getKey() + ".csv");
            BatchAnalysis.combine(job, part.getValue(), merged);
            var reference = AnalysisInput.sourceReference(merged, root, ',', "utf-8");
            try (var reader = new DelimitedText.Reader(merged, ',')) {
                reference.add("columns", new Gson().toJsonTree(reader.header()));
            }
            sources.add(part.getKey(), reference);
        }
        if (sources.isEmpty()) throw new IOException("No measurements match the selected object sources.");
        var request = new JsonObject();
        request.addProperty("version", 1);
        request.addProperty("input_label", "Workflow · " + entries.size() + " images");
        request.addProperty("aggregate", true);
        request.addProperty("image_count", entries.size());
        request.add("sources", sources);
        progress.accept(0.8, "Running Python once over the combined measurements");
        return request;
    }

    private WorkflowAnalysis() {}
}
