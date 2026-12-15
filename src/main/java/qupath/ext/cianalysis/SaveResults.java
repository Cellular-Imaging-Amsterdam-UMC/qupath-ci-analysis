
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

    private record Selection(boolean text, boolean tables, boolean plots, boolean images, boolean pdf,
                             boolean pdfText, boolean pdfTables, boolean pdfPlots, boolean pdfImages) {
        static Selection read(JsonObject config) {
            return new Selection(flag(config, "text", true), flag(config, "tables", true),
                    flag(config, "plots", true), flag(config, "images", true), flag(config, "pdf", false),
                    flag(config, "pdfText", true), flag(config, "pdfTables", true),
                    flag(config, "pdfPlots", true), flag(config, "pdfImages", true));
        }
        private static boolean flag(JsonObject config, String name, boolean legacy) {
            return config.has(name) ? config.get(name).getAsBoolean() : legacy;
        }
        boolean valid() { return (text || tables || plots || images || pdf) && (!pdf || pdfText || pdfTables || pdfPlots || pdfImages); }
        boolean sameAsPdf() { return text == pdfText && tables == pdfTables && plots == pdfPlots && images == pdfImages; }
        Selection forPdf() { return new Selection(pdfText, pdfTables, pdfPlots, pdfImages, false, false, false, false, false); }
        boolean includes(AnalysisResults.Kind kind) {
            return switch (kind) { case TABLE -> tables; case PLOT -> plots; case IMAGE, MOVIE -> images; };
        }
    }

    public static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample, JsonObject previous) {
        var settings = Selection.read(previous);
        var text = option("Console text", settings.text());
        var tables = option("Tables (CSV)", settings.tables());
        var plots = option("Plots (PNG / SVG)", settings.plots());
        var images = option("Images and movies (PNG, GIF)", settings.images());
        var pdf = option("Combined PDF report", settings.pdf());
        var pdfText = option("Text", settings.pdfText());
        var pdfTables = option("Tables", settings.pdfTables());
        var pdfPlots = option("Plots", settings.pdfPlots());
        var pdfImages = option("Images", settings.pdfImages());
        var pdfOptions = new javafx.scene.layout.FlowPane(12, 8, pdfText, pdfTables, pdfPlots, pdfImages);
        pdfOptions.disableProperty().bind(pdf.selectedProperty().not());
        var description = new Label("Choose the loose files and the content of the optional PDF report.");
        var location = new Label("Project → ci-workflows → workflow name → runs → date and time");
        description.setWrapText(true);
        location.setWrapText(true);
        description.setMaxWidth(420);
        location.setMaxWidth(420);
        var dialog = CiUi.<JsonObject>dialog();
        dialog.initOwner(owner);
        dialog.initModality(Modality.NONE);
        dialog.setTitle("Save Results");
        dialog.setHeaderText("Save script output");
        dialog.setGraphic(CIAnalysisExtension.Icon.view(24));
        CIAnalysisExtension.Icon.decorate(dialog);
        var button = new ButtonType("Save step", ButtonBar.ButtonData.OK_DONE);
        var pane = dialog.getDialogPane();
        dialog.setResizable(true);
        pane.setMinWidth(465);
        pane.setPrefWidth(495);
        pane.setContent(new VBox(10, description, new Label("Files"), text, tables, plots, images,
                new Separator(), pdf, pdfOptions, new Separator(), location));
        pane.getButtonTypes().setAll(ButtonType.CANCEL, button);
        var noFiles = text.selectedProperty().or(tables.selectedProperty()).or(plots.selectedProperty())
                .or(images.selectedProperty()).or(pdf.selectedProperty()).not();
        var emptyPdf = pdfText.selectedProperty().or(pdfTables.selectedProperty()).or(pdfPlots.selectedProperty())
                .or(pdfImages.selectedProperty()).not().and(pdf.selectedProperty());
        pane.lookupButton(button).disableProperty().bind(noFiles.or(emptyPdf));
        dialog.setResultConverter(type -> {
            if (type != button) return null;
            return JSON.toJsonTree(new Selection(text.isSelected(), tables.isSelected(), plots.isSelected(),
                    images.isSelected(), pdf.isSelected(), pdfText.isSelected(), pdfTables.isSelected(),
                    pdfPlots.isSelected(), pdfImages.isSelected())).getAsJsonObject();
        });
        return dialog.showAndWait().orElse(null);
    }

    private static CheckBox option(String label, boolean enabled) {
        var box = new CheckBox(label);
        box.setSelected(enabled);
        return box;
    }

    public static void save(Map<String, Path> archives, JsonObject settings, Path output, String workflow,
                            BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        var selection = Selection.read(settings);
        if (!selection.valid()) throw new IllegalArgumentException("Select an output and at least one PDF section when creating a PDF.");
        try (var temporary = selection.pdf() ? RunFiles.create() : null) {
            writeResults(archives, selection, output, workflow, temporary, cancelled, progress);
        }
    }

    private static void writeResults(Map<String, Path> archives, Selection selection, Path output, String workflow,
                                     RunFiles temporary, BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        boolean pdf = selection.pdf();
        var reportSources = new JsonArray();
        var reportRoot = pdf ? Files.createDirectory(temporary.path().resolve("sources")) : null;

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
            sources.add(saveOne(id, source.getValue(), root, selection, cancelled));
            if (pdf) {
                if (selection.sameAsPdf()) reportSources.add(sources.get(sources.size() - 1));
                else reportSources.add(saveOne(id, source.getValue(), reportRoot, selection.forPdf(), cancelled));
            }
        }
        Files.writeString(root.resolve("results.json"), JSON.toJson(manifest));
        if (pdf) {
            progress.accept(.70, "Preparing the PDF report");
            var report = manifest.deepCopy();
            report.add("analyses", reportSources);
            if (!selection.sameAsPdf())
                report.addProperty("base", reportRoot.toString());
            buildPdf(root, report, cancelled, progress);
        }
        check(cancelled);
    }

    private static JsonObject saveOne(String id, Path archive, Path root, Selection selection, BooleanSupplier cancelled) throws IOException {
        var base = Files.createDirectory(root.resolve(id));
        var saved = new JsonObject();
        saved.addProperty("step", id);
        var text = base.resolve("text.txt");
        if (selection.text() && ArchivedResults.saveScriptText(archive, text)) saved.addProperty("text", relative(root, text));
        var loaded = ArchivedResults.load(archive, false);
        var items = new JsonArray();
        saved.add("items", items);
        try (var result = loaded.results()) {
            saved.addProperty("started", result.provenance().started().toString());
            int index = 0;
            for (var item : result.items()) {
                check(cancelled);
                if (!selection.includes(item.kind())) continue;
                var spec = new JsonObject();
                spec.addProperty("title", item.title());
                var type = item.kind().name().toLowerCase(Locale.ROOT);
                spec.addProperty("kind", type);
                if (item.error() != null || item.path() == null) {
                    spec.addProperty("error", Objects.toString(item.error(), "Result file unavailable"));
                } else {
                    var folder = Files.createDirectories(base.resolve(type + "s"));
                    var prefix = String.format(Locale.ROOT, "%02d-", ++index);
                    var path = item.kind() == AnalysisResults.Kind.TABLE
                            ? saveTable(item.path(), folder, prefix, cancelled)
                            : copy(item.path(), folder, prefix);
                    spec.addProperty("path", relative(root, path));
                    if (item.svg() != null) {
                        var svg = item.svgOnly() ? path : copy(item.svg(), folder, prefix);
                        spec.addProperty("svg", relative(root, svg));
                    }
                    if (item.scatter() != null) {
                        var points = saveTable(item.scatter().path(), folder, prefix + "points-", cancelled);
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
            if (!input.has("base")) input.addProperty("base", root.toString());
            var request = temporary.path().resolve("report-request.json");
            var job = new ScriptJob();
            var interpreter = ScriptLanguage.PYTHON.runtime(AnalysisWindow.preferredExecutable(ScriptLanguage.PYTHON));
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
                throw new IOException("Loose files are saved. Could not create the PDF: " + ScriptJob.describe(e), e);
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

    private static Path saveTable(Path source, Path folder, String prefix, BooleanSupplier cancelled) throws IOException {
        var filename = source.getFileName().toString();
        var stem = filename.replaceFirst("(?i)\\.(csv|tsv)$", "");
        if (stem.length() > 100) stem = stem.substring(0, 100);
        var target = folder.resolve(prefix + stem + ".csv");
        OutputPane.writeAtomically(target, path -> TablePreview.save(source, path, () -> check(cancelled)));
        return target;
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
