
package qupath.ext.cianalysis;

import com.google.gson.*;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** Saves the declared script results supplied by CI Workflow's Results connections. */
public final class SaveResults {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    public static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample, JsonObject previous) {
        var pdf = new CheckBox("Also create a single PDF report");
        pdf.setSelected(previous.has("pdf") && previous.get("pdf").getAsBoolean());
        var description = new Label("Saves all script text, tables, plots and images. Each connected CI Analysis step gets its own folder.");
        var location = new Label("Project / workflow runs / workflow name / run date and time");
        description.setWrapText(true);
        location.setWrapText(true);
        var dialog = CiUi.<JsonObject>dialog();
        dialog.initOwner(owner);
        dialog.initModality(Modality.NONE);
        dialog.setTitle("Save Results");
        dialog.setHeaderText("Save script output");
        dialog.setGraphic(CIAnalysisExtension.Icon.view(24));
        CIAnalysisExtension.Icon.decorate(dialog);
        var button = new ButtonType("Save step", ButtonBar.ButtonData.OK_DONE);
        var pane = dialog.getDialogPane();
        pane.setPrefWidth(475);
        pane.setContent(new VBox(12, description, pdf, new Separator(), location));
        pane.getButtonTypes().setAll(ButtonType.CANCEL, button);
        dialog.setResultConverter(type -> {
            if (type != button) return null;
            var result = new JsonObject();
            result.addProperty("pdf", pdf.isSelected());
            return result;
        });
        return dialog.showAndWait().orElse(null);
    }

    public static void save(Map<String, Path> archives, JsonObject settings, Path output, String workflow,
                            BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        boolean pdf = settings.has("pdf") && settings.get("pdf").getAsBoolean();
        var sources = new JsonArray();
        var manifest = new JsonObject();
        manifest.addProperty("version", 1);
        manifest.addProperty("workflow", workflow);
        manifest.add("analyses", sources);
        var root = Files.createDirectory(output.resolve("results"));
        int position = 0;
        for (var source : archives.entrySet()) {
            check(cancelled);
            var id = source.getKey();
            if (!id.matches("[A-Za-z0-9_-]{1,60}")) throw new IOException("Invalid analysis step identifier.");
            progress.accept((pdf ? .68 : .95) * position++ / archives.size(), "Saving results from " + id);
            sources.add(saveOne(id, source.getValue(), root, cancelled));
        }
        Files.writeString(root.resolve("results.json"), JSON.toJson(manifest));
        if (pdf) {
            progress.accept(.70, "Preparing the PDF report");
            buildPdf(root, manifest, cancelled, progress);
        }
        check(cancelled);
    }

    private static JsonObject saveOne(String id, Path archive, Path root, BooleanSupplier cancelled) throws IOException {
        var base = Files.createDirectory(root.resolve(id));
        var saved = new JsonObject();
        saved.addProperty("step", id);
        var text = base.resolve("text.txt");
        if (ArchivedResults.saveScriptText(archive, text)) saved.addProperty("text", relative(root, text));
        var loaded = ArchivedResults.load(archive, false);
        var items = new JsonArray();
        saved.add("items", items);
        try (var result = loaded.results()) {
            saved.addProperty("started", result.provenance().started().toString());
            int index = 0;
            for (var item : result.items()) {
                check(cancelled);
                var spec = new JsonObject();
                spec.addProperty("title", item.title());
                var type = item.kind().name().toLowerCase(Locale.ROOT);
                spec.addProperty("kind", type);
                if (item.error() != null || item.path() == null) {
                    spec.addProperty("error", Objects.toString(item.error(), "Result file unavailable"));
                } else {
                    var folder = Files.createDirectories(base.resolve(type + "s"));
                    var prefix = String.format(Locale.ROOT, "%02d-", ++index);
                    var path = copy(item.path(), folder, prefix);
                    spec.addProperty("path", relative(root, path));
                    if (item.svg() != null) {
                        var svg = item.svgOnly() ? path : copy(item.svg(), folder, prefix);
                        spec.addProperty("svg", relative(root, svg));
                    }
                    if (item.scatter() != null) {
                        var points = copy(item.scatter().path(), folder, prefix + "points-");
                        spec.addProperty("scatter", relative(root, points));
                    }
                }
                items.add(spec);
            }
        }
        return saved;
    }

    private static void buildPdf(Path root, JsonObject manifest, BooleanSupplier cancelled,
                                 BiConsumer<Double, String> progress) throws Exception {
        try (var temporary = RunFiles.create()) {
            var script = temporary.path().resolve("results_report.py");
            try (var code = SaveResults.class.getResourceAsStream("results-report.py")) {
                Files.copy(Objects.requireNonNull(code, "PDF renderer missing"), script);
            }
            var input = manifest.deepCopy();
            input.addProperty("base", root.toString());
            var request = temporary.path().resolve("report-request.json");
            var job = new PythonJob();
            var interpreter = PythonJob.interpreter(AnalysisWindow.preferredPython());
            var monitor = Thread.ofVirtual().start(() -> {
                try {
                    while (!cancelled.getAsBoolean()) Thread.sleep(100);
                    job.cancel();
                } catch (InterruptedException ignored) {}
            });
            try {
                progress.accept(.83, "Writing PDF report");
                OutputPane.writeAtomically(root.resolve("report.pdf"), target -> {
                    check(cancelled);
                    input.addProperty("pdf", target.toString());
                    Files.writeString(request, JSON.toJson(input));
                    try {
                        int exit = job.report(interpreter, temporary.path(), script, request);
                        check(cancelled);
                        if (exit != 0) throw new IOException(job.logText().strip());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Report generation was interrupted.", e);
                    }
                });
            } catch (IOException e) {
                throw new IOException("Loose files are saved. Could not create the PDF: " + PythonJob.describe(e), e);
            } finally {
                monitor.interrupt();
            }
        }
    }

    private static Path copy(Path source, Path folder, String prefix) throws IOException {
        var name = source.getFileName().toString();
        if (name.length() > 115) {
            var dot = name.lastIndexOf('.');
            name = name.substring(0, 100) + (dot > 100 ? name.substring(dot) : "");
        }
        return Files.copy(source, folder.resolve(prefix + name));
    }

    private static String relative(Path root, Path path) {
        return root.relativize(path).toString().replace('\\', '/');
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException("Result saving was stopped.");
    }

    private SaveResults() {}
}
