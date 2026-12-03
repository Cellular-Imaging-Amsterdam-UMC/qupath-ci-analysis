
package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.dialogs.Dialogs;
import qupath.lib.gui.tools.MeasurementExporter;
import qupath.lib.images.ImageData;
import qupath.lib.images.writers.ome.OMEPyramidWriter;
import qupath.lib.io.PathIO;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** Exports project data using QuPath's image writer, GeoJSON and measurement tables. */
public final class ProjectExport {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private record Options(boolean images, boolean annotations, boolean annotationMeasurements, boolean detectionMeasurements,
                           boolean detectionLabels) {
        boolean any() { return images || annotations || annotationMeasurements || detectionMeasurements || detectionLabels; }
    }
    private static final Options DEFAULTS = new Options(true, true, true, true, false);
    private record Form(VBox content, List<CheckBox> choices) {
        Options options() {
            return new Options(choices.get(0).isSelected(), choices.get(1).isSelected(), choices.get(2).isSelected(),
                    choices.get(3).isSelected(), choices.get(4).isSelected());
        }
    }

    private static Form form(Options settings, boolean workflow) {
        var checks = List.of(new CheckBox(workflow ? "Images (OME-Zarr)" : "Images (OME-TIFF)"),
                new CheckBox(workflow ? "Annotation instance labels (OME-Zarr)" : "Annotations (GeoJSON)"),
                new CheckBox("Annotation measurements (CSV)"), new CheckBox("Detection measurements (CSV)"),
                new CheckBox("Detection instance labels (OME-Zarr)"));
        var selection = List.of(settings.images(), settings.annotations(), settings.annotationMeasurements(),
                settings.detectionMeasurements(), settings.detectionLabels());
        for (int i = 0; i < checks.size(); i++) checks.get(i).setSelected(selection.get(i));
        var body = new VBox(9, checks.toArray(CheckBox[]::new));
        if (!workflow) body.getChildren().remove(checks.getLast());
        return new Form(body, checks);
    }

    public static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> image, JsonObject config) {
        var form = form(config.isEmpty() ? new Options(true, true, true, true, true) : JSON.fromJson(config, Options.class), true);
        var explanation = new Label("Exports are saved in this step's workflow run folder, alongside a summary.");
        explanation.setWrapText(true);
        form.content().getChildren().add(explanation);
        var selected = configureDialog(owner, form, "Save step");
        return selected.map(options -> JSON.toJsonTree(options).getAsJsonObject()).orElse(null);
    }

    private static Optional<Options> configureDialog(Window owner, Form form, String label) {
        var dialog = CiUi.<Options>dialog();
        dialog.initOwner(owner);
        dialog.initModality(Modality.NONE);
        dialog.setTitle("CI Analysis · Export");
        CIAnalysisExtension.Icon.decorate(dialog);
        var accept = new ButtonType(label, ButtonBar.ButtonData.OK_DONE);
        var pane = dialog.getDialogPane();
        pane.setPrefWidth(440);
        pane.setContent(form.content());
        pane.getButtonTypes().setAll(ButtonType.CANCEL, accept);
        Runnable validate = () -> pane.lookupButton(accept).setDisable(!form.options().any());
        for (var check : form.choices()) check.selectedProperty().addListener((obs, before, after) -> validate.run());
        validate.run();
        dialog.setResultConverter(button -> button == accept ? form.options() : null);
        return dialog.showAndWait();
    }

    static void show(QuPathGUI gui, Window owner) {
        var project = gui.getProject();
        if (project == null || project.getImageList().isEmpty()) {
            Dialogs.showErrorMessage("CI Analysis · Export", "Open a QuPath project with at least one image.");
            return;
        }
        var current = gui.getImageData() == null ? null : project.getEntry(gui.getImageData());
        var selected = CiUi.chooseImages(gui, owner, project.getImageList(), current == null ? List.of() : List.of(current),
                "Export project images", "Move images to the right-hand list to include them in the export.");
        if (selected.isEmpty() || selected.get().isEmpty() || gui.getProject() != project) return;
        if (gui.getImageData() != null && gui.getImageData().isChanged()
                && selected.get().contains(project.getEntry(gui.getImageData()))) {
            Dialogs.showErrorMessage("CI Analysis · Export", "Save the active image first so the export includes its latest data.");
            return;
        }
        var options = configureDialog(owner, form(DEFAULTS, false), "Continue");
        if (options.isEmpty() || gui.getProject() != project) return;
        var chooser = new DirectoryChooser();
        chooser.setTitle("Choose the parent folder for the export");
        var parent = chooser.showDialog(owner);
        if (parent == null || gui.getProject() != project) return;
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var task = new Task<Path>() {
            @Override protected Path call() throws Exception {
                var folder = Files.createTempDirectory(parent.toPath(), "ci-export-");
                ProjectExport.export(selected.get(), options.get(), folder, false, cancelled::get, (fraction, detail) -> { updateProgress(fraction, 1); updateMessage(detail); });
                return folder;
            }
        };
        var status = new Label();
        status.textProperty().bind(task.messageProperty());
        status.setWrapText(true);
        var progress = new ProgressBar();
        progress.setMaxWidth(Double.MAX_VALUE);
        progress.progressProperty().bind(task.progressProperty());
        var cancel = CiUi.button("Stop");
        var close = CiUi.button("Close");
        close.setDisable(true);
        var buttons = new HBox(8, cancel, close);
        var body = new VBox(10, status, progress, buttons);
        body.setPadding(new Insets(16));
        var stage = new Stage();
        stage.initOwner(owner);
        stage.setTitle("CI Analysis · Export progress");
        CIAnalysisExtension.Icon.apply(stage);
        stage.setScene(new Scene(body, 565, 140));
        stage.setOnCloseRequest(event -> { if (task.isRunning()) event.consume(); });
        stage.setOnHidden(event -> { if (task.isRunning()) cancelled.set(true); });
        cancel.setOnAction(e -> { cancel.setDisable(true); cancelled.set(true); });
        close.setOnAction(e -> stage.close());
        task.setOnSucceeded(e -> {
            status.textProperty().unbind();
            status.setText("Saved to " + task.getValue());
            var open = CiUi.button("Open folder");
            open.setOnAction(event -> qupath.lib.gui.tools.GuiTools.openFile(task.getValue().toFile()));
            buttons.getChildren().addFirst(open);
            close.setDisable(false);
            cancel.setDisable(true);
        });
        task.setOnFailed(e -> {
            status.textProperty().unbind();
            status.setText(cancelled.get() ? "Export stopped." : ScriptJob.describe(task.getException()));
            close.setDisable(false);
            cancel.setDisable(true);
        });
        stage.show();
        Thread.ofVirtual().name("ci-analysis-export").start(task);
    }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> entries, JsonObject config, Path folder,
            BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        return export(entries, JSON.fromJson(config, Options.class), folder, true, cancelled, progress);
    }

    private static List<ProjectImageEntry<BufferedImage>> export(List<ProjectImageEntry<BufferedImage>> entries,
            Options options, Path folder, boolean workflow, BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        if (options == null || !options.any()) throw new IllegalArgumentException("Choose at least one export type.");
        var start = Instant.now();
        var imageReports = new ArrayList<Map<String, Object>>();
        var summary = new LinkedHashMap<String, Object>();
        summary.put("started", start.toString());
        summary.put("requested", entries.size());
        summary.put("options", options);
        summary.put("images", imageReports);
        try {
            for (int i = 0; i < entries.size(); i++) {
                check(cancelled);
                var entry = entries.get(i);
                var name = entry.getImageName().replaceAll("[^\\p{L}\\p{N}_-]+", "-");
                name = name.substring(0, Math.min(name.length(), 64));
                var sub = Files.createDirectory(folder.resolve(String.format(Locale.ROOT, "%04d-%s", i + 1, name)));
                var files = new ArrayList<String>();
                var result = new LinkedHashMap<String, Object>();
                result.put("imageId", entry.getID());
                result.put("image", entry.getImageName());
                result.put("files", files);
                result.put("status", "Running");
                imageReports.add(result);
                progress.accept((double)i / entries.size(), "Exporting " + entry.getImageName());
                try {
                    var data = entry.readImageData();
                    try (var server = data.getServer()) {
                        if (options.images()) {
                            var path = sub.resolve(workflow ? "image.ome.zarr" : "image.ome.tif");
                            if (workflow) NgffExport.image(server, path, cancelled);
                            else write(path, () -> OMEPyramidWriter.writeImage(server, path.toString(),
                                    OMEPyramidWriter.CompressionType.LZW, null, true, true));
                            files.add(relative(folder, path));
                        }
                        check(cancelled);
                        if (workflow) {
                            var source = options.images() ? sub.resolve("image.ome.zarr") : null;
                            if (options.annotations() && !data.getHierarchy().getAnnotationObjects().isEmpty())
                                for (var label : NgffExport.labels(data, sub, source, true, cancelled)) files.add(relative(folder, label));
                            check(cancelled);
                            if (options.detectionLabels() && !data.getHierarchy().getDetectionObjects().isEmpty())
                                for (var label : NgffExport.labels(data, sub, source, false, cancelled)) files.add(relative(folder, label));
                        } else if (options.annotations()) {
                            var path = sub.resolve("annotations.geojson");
                            write(path, () -> PathIO.exportObjectsAsGeoJSON(path, data.getHierarchy().getAnnotationObjects(),
                                    PathIO.GeoJsonExportOptions.FEATURE_COLLECTION));
                            files.add(relative(folder, path));
                        }
                        var calibration = server.getPixelCalibration();
                        if (server.nTimepoints() > 1 && calibration.nTimepoints() == server.nTimepoints()) {
                            var times = java.util.stream.IntStream.range(0, server.nTimepoints())
                                    .mapToDouble(calibration::getTimepoint).toArray();
                            if (Arrays.stream(times).allMatch(Double::isFinite))
                                result.put("timeCalibration", Map.of("unit", calibration.getTimeUnit().name(), "timepoints", times));
                        }
                        result.put("annotationCount", data.getHierarchy().getAnnotationObjects().size());
                        result.put("detectionCount", data.getHierarchy().getDetectionObjects().size());
                    }
                    if (options.annotationMeasurements() && (int)result.get("annotationCount") > 0)
                        files.add(csv(folder, sub.resolve("annotation-measurements.csv"), entry, true, cancelled));
                    if (options.detectionMeasurements() && (int)result.get("detectionCount") > 0)
                        files.add(csv(folder, sub.resolve("detection-measurements.csv"), entry, false, cancelled));
                    check(cancelled);
                    result.put("status", "Finished");
                } catch (Exception e) {
                    result.put("status", cancelled.getAsBoolean() ? "Stopped" : "Failed");
                    result.put("error", ScriptJob.describe(e));
                    throw e;
                }
                progress.accept((i + 1.0) / entries.size(), entry.getImageName() + " · Exported");
            }
            summary.put("state", "Finished");
            return entries;
        } catch (Exception e) {
            summary.put("state", cancelled.getAsBoolean() ? "Stopped" : "Failed");
            summary.put("error", ScriptJob.describe(e));
            throw e;
        } finally {
            summary.put("finished", Instant.now().toString());
            Files.writeString(folder.resolve("summary.json"), JSON.toJson(summary));
        }
    }

    private static String csv(Path folder, Path path, ProjectImageEntry<BufferedImage> entry, boolean annotations,
                              BooleanSupplier cancelled) throws Exception {
        check(cancelled);
        var exporter = new MeasurementExporter().imageList(List.of(entry)).separator(",")
                .progressMonitor((double fraction) -> check(cancelled));
        if (annotations) exporter.annotations(); else exporter.allDetections();
        write(path, () -> exporter.exportMeasurements(path.toFile()));
        return relative(folder, path);
    }

    @FunctionalInterface
    private interface Write { void run() throws Exception; }
    private static void write(Path path, Write writer) throws Exception {
        try { writer.run(); }
        catch (Exception error) {
            try { Files.deleteIfExists(path); }
            catch (Exception cleanup) { error.addSuppressed(cleanup); }
            throw error;
        }
    }

    private static String relative(Path folder, Path path) { return folder.relativize(path).toString().replace('\\', '/'); }
    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException("Export stopped.");
    }

    private ProjectExport() {}
}
