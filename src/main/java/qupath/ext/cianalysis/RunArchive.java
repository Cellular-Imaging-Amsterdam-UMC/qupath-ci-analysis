package qupath.ext.cianalysis;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class RunArchive {
    private static final com.google.gson.Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    record Selection(List<AnalysisResults.Item> items, boolean text, boolean measurements) {}

    static void write(Path target, AnalysisResults run, Selection selection, String log) throws IOException {
        write(target, run, selection, log, !log.isBlank(), null);
    }

    static void write(Path target, AnalysisResults run, Selection selection, String log, boolean scriptOutput,
                      Path capturedText) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(target), StandardCharsets.UTF_8)) {
            var provenance = run.provenance();
            text(zip, provenance.language().archiveScript(), provenance.script());
            text(zip, "request.json", GSON.toJson(run.provenance().request()));
            if (selection.text())
                text(zip, "text.txt", log);
            var manifest = new JsonObject();
            manifest.addProperty("version", 1);
            if (capturedText != null) {
                manifest.addProperty("script_output", scriptOutput);
                if (scriptOutput) file(zip, "script-text.txt", capturedText);
            }
            manifest.addProperty("started_at", run.provenance().started().toString());
            manifest.addProperty("language", provenance.language().name());
            manifest.addProperty("runtime_version", provenance.runtimeVersion());
            if (provenance.language() == ScriptLanguage.PYTHON)
                manifest.addProperty("python_version", provenance.runtimeVersion());
            manifest.addProperty("exit_code", run.exitCode());
            manifest.addProperty("measurement_snapshots", selection.measurements());
            manifest.addProperty("has_results", selection.text() && scriptOutput
                    || selection.items().stream().anyMatch(item -> item.error() == null && item.path() != null));
            if (selection.measurements())
                measurements(zip, "", run);

            var batch = new JsonArray();
            int childNumber = 0;
            for (var child : run.children()) {
                String folder = "images/" + (++childNumber) + "/";
                text(zip, folder + "request.json", GSON.toJson(child.provenance().request()));
                if (selection.measurements())
                    measurements(zip, folder, child);
                var entry = new JsonObject();
                entry.addProperty("request", folder + "request.json");
                entry.addProperty("exit_code", child.exitCode());
                batch.add(entry);
            }
            if (!batch.isEmpty())
                manifest.add("image_runs", batch);

            int number = 0;
            var artifacts = new JsonArray();
            for (var item : selection.items()) {
                var spec = new JsonObject();
                spec.addProperty("title", item.title());
                spec.addProperty("kind", item.kind().name().toLowerCase(Locale.ROOT));
                if (item.error() != null || item.path() == null) {
                    if (item.error() != null) {
                        spec.addProperty("error", item.error());
                        artifacts.add(spec);
                    }
                    continue;
                }
                var name = safeName(item.path().getFileName().toString());
                String folder = "results/" + (++number) + "/";
                String file = folder + name;
                file(zip, file, item.path());
                spec.addProperty("path", file);
                if (item.source() != null) spec.addProperty("source", item.source());
                if (item.idColumn() != null) spec.addProperty("object_id_column", item.idColumn());
                if (item.region() != null) {
                    var region = item.region();
                    var coordinates = new JsonArray();
                    for (int value : new int[]{region.getX(), region.getY(), region.getWidth(), region.getHeight(),
                            region.getZ(), region.getT()}) coordinates.add(value);
                    spec.add("region", coordinates);
                }
                if (item.svg() != null) {
                    String svg = file;
                    if (!item.svgOnly()) {
                        svg = folder + safeName(item.svg().getFileName().toString());
                        if (svg.equals(file)) svg = folder + "vector.svg";
                        file(zip, svg, item.svg());
                    }
                    spec.addProperty("svg", svg);
                }
                var origin = item.origin();
                if (origin == null && run.input() != null && run.input().image != null)
                    origin = run.input().image.reference();
                if (origin != null) {
                    spec.addProperty("image", origin.name());
                    spec.addProperty("project_entry_id", origin.entryId());
                    spec.addProperty("server_path", origin.serverPath());
                    if (origin.projectPath() != null) spec.addProperty("project_path", origin.projectPath().toString());
                }
                if (item.scatter() != null) {
                    var scatter = item.scatter();
                    var scatterFile = folder + "points-" + safeName(scatter.path().getFileName().toString());
                    file(zip, scatterFile, scatter.path());
                    var link = new JsonObject();
                    link.addProperty("path", scatterFile);
                    link.addProperty("x_column", scatter.xColumn());
                    link.addProperty("y_column", scatter.yColumn());
                    link.addProperty("source", scatter.source());
                    link.addProperty("object_id_column", scatter.idColumn());
                    spec.add("scatter", link);
                }
                artifacts.add(spec);
            }
            manifest.add("artifacts", artifacts);
            text(zip, "run.json", GSON.toJson(manifest));
        }
    }

    private static void measurements(ZipOutputStream zip, String folder, AnalysisResults run) throws IOException {
        var request = run.provenance().request();
        if (!request.has("sources"))
            return;
        for (var tag : request.getAsJsonObject("sources").entrySet()) {
            var relative = tag.getValue().getAsJsonObject().get("path").getAsString();
            var directory = run.files().path().toRealPath();
            var path = directory.resolve(relative).normalize();
            if (!path.startsWith(directory.resolve("input")) || !path.toRealPath().startsWith(directory.resolve("input")))
                throw new IOException("The measurement snapshot is unavailable.");
            file(zip, folder + relative, path);
        }
    }

    private static String safeName(String name) {
        return name.replaceAll("[^\\p{L}\\p{N}._-]", "_");
    }

    private static void file(ZipOutputStream zip, String name, Path source) throws IOException {
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The run result is unavailable. Run the analysis again.");
        zip.putNextEntry(new ZipEntry(name));
        Files.copy(source, zip);
        zip.closeEntry();
    }

    private static void text(ZipOutputStream zip, String name, String value) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(value.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
