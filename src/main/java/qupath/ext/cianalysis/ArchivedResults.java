package qupath.ext.cianalysis;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import qupath.lib.regions.ImageRegion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipFile;

final class ArchivedResults {
    private static final int MAX_METADATA = 4 * 1024 * 1024;

    record Loaded(AnalysisResults results, String text) {}

    static boolean available(Path archive) {
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS))
            return false;
        try (var zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            var manifest = manifest(zip);
            var available = manifest.get("has_results");
            return available != null ? available.getAsBoolean() :
                    !AnalysisResults.array(manifest, "artifacts").isEmpty() || zip.getEntry("text.txt") != null;
        } catch (IOException | RuntimeException error) {
            return false;
        }
    }

    static Loaded load(Path archive) throws IOException { return load(archive, true); }

    static Loaded load(Path archive, boolean includeMeasurements) throws IOException {
        try (var zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            var manifest = manifest(zip);
            var definitions = AnalysisResults.array(manifest, "artifacts");
            if (definitions.size() > 64) throw new IOException("The archive lists too many result items.");
            var run = RunFiles.create();
            boolean handedOff = false;
            try {
                var request = JsonParser.parseString(requiredText(zip, "request.json")).getAsJsonObject();
                var language = ScriptLanguage.valueOf(AnalysisResults.string(manifest, "language", "PYTHON"));
                var script = requiredText(zip, language.archiveScript());
                var log = text(zip, "text.txt");
                var items = new ArrayList<AnalysisResults.Item>();
                for (var definition : definitions) {
                    var spec = definition.getAsJsonObject();
                    var kind = AnalysisResults.Kind.valueOf(required(spec, "kind").toUpperCase(Locale.ROOT));
                    var title = required(spec, "title");
                    String error = optional(spec, "error");
                    if (error != null) {
                        items.add(new AnalysisResults.Item(kind, title, null, null, null, null, error));
                        continue;
                    }
                    var path = extract(zip, run.path(), required(spec, "path"), "results/");
                    var svg = optional(spec, "svg");
                    var scatter = AnalysisResults.object(spec, "scatter");
                    AnalysisResults.Scatter points = null;
                    if (!scatter.isEmpty()) {
                        points = new AnalysisResults.Scatter(extract(zip, run.path(), required(scatter, "path"), "results/"),
                                required(scatter, "x_column"), required(scatter, "y_column"),
                                required(scatter, "source"), required(scatter, "object_id_column"));
                    }
                    items.add(new AnalysisResults.Item(kind, title, path, optional(spec, "source"),
                            optional(spec, "object_id_column"), region(spec), null, points, origin(spec),
                            svg == null ? null : extract(zip, run.path(), svg, "results/")));
                }
                if (includeMeasurements && manifest.has("measurement_snapshots") && manifest.get("measurement_snapshots").getAsBoolean()) {
                    for (var entry : AnalysisResults.object(request, "sources").entrySet()) {
                        var source = entry.getValue().getAsJsonObject();
                        extract(zip, run.path(), required(source, "path"), "input/");
                    }
                }
                var version = manifest.has("runtime_version") ? required(manifest, "runtime_version")
                        : required(manifest, "python_version");
                var provenance = new AnalysisResults.Provenance(script, request,
                        Instant.parse(required(manifest, "started_at")), language, version);
                var result = new AnalysisResults(run, null, List.copyOf(items), manifest.get("exit_code").getAsInt(),
                        provenance, List.of());
                handedOff = true;
                return new Loaded(result, log == null ? "" : log);
            } finally {
                if (!handedOff) run.close();
            }
        } catch (RuntimeException error) {
            throw new IOException("Invalid CI Analysis archive: " + ScriptJob.describe(error), error);
        }
    }

    /** Validate just the saved request and inputs. Never unpack old plots or execute the archived script. */
    static JsonObject measurementRequest(Path archive, Path target, ScriptJob job, boolean replaceResults)
            throws IOException, InterruptedException {
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("The saved measurements are missing. Run the workflow again.");
        try (var zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            var info = manifest(zip);
            if (!info.has("measurement_snapshots") || !info.get("measurement_snapshots").getAsBoolean()
                    || info.get("exit_code").getAsInt() != 0)
                throw new IOException("The analysis archive has no successful measurement snapshot.");
            var request = JsonParser.parseString(requiredText(zip, "request.json")).getAsJsonObject();
            var sources = request.getAsJsonObject("sources");
            if (request.get("version").getAsInt()!=1 || sources==null || sources.isEmpty())
                throw new IOException("The archived request has no measurement tables.");
            if (request.has("movies") && !replaceResults)
                throw new IOException("Connected movie inputs must be supplied again.");
            if (replaceResults) {
                sources.keySet().removeIf(k -> !k.equals("annotations") && !k.equals("detections"));
                request.remove("movies");
            }
            if (target != null) Files.createDirectories(target.resolve("input"));
            for (var entry : sources.entrySet()) {
                if (job != null) job.checkCancelled();
                var name = required(entry.getValue().getAsJsonObject(), "path");
                if (!name.matches("input/[\\p{L}\\p{N}_.-]+\\.(csv|tsv)") || zip.getEntry(name)==null
                        || zip.getEntry(name).isDirectory())
                    throw new IOException("Missing or invalid archived table for " + entry.getKey());
                if (target != null) extract(zip, target, name, "input/");
            }
            return request;
        } catch (RuntimeException ex) {
            throw new IOException("Invalid archived measurement request.", ex);
        }
    }

    static boolean saveScriptText(Path archive, Path target) throws IOException {
        try (var zip = new ZipFile(archive.toFile(), StandardCharsets.UTF_8)) {
            var entry = zip.getEntry("script-text.txt");
            if (entry == null && !manifest(zip).has("script_output")) entry = zip.getEntry("text.txt");
            if (entry == null || entry.isDirectory()) return false;
            try (var text = zip.getInputStream(entry)) { Files.copy(text, target); }
            return true;
        }
    }

    private static JsonObject manifest(ZipFile zip) throws IOException {
        var manifest = JsonParser.parseString(requiredText(zip, "run.json")).getAsJsonObject();
        if (!manifest.has("version") || manifest.get("version").getAsInt() != 1)
            throw new IOException("This CI Analysis archive version is unsupported.");
        return manifest;
    }

    private static AnalysisInput.ImageReference origin(JsonObject spec) {
        var project = optional(spec, "project_path");
        var entry = optional(spec, "project_entry_id");
        var server = optional(spec, "server_path");
        return project != null && entry != null && server != null
                ? new AnalysisInput.ImageReference(AnalysisResults.string(spec, "image", ""), Path.of(project), entry, server)
                : null;
    }

    private static ImageRegion region(JsonObject spec) throws IOException {
        var coords = AnalysisResults.array(spec, "region");
        if (coords.isEmpty()) return null;
        if (coords.size() != 6) throw new IOException("Invalid region in the analysis archive.");
        return ImageRegion.createInstance(coords.get(0).getAsInt(), coords.get(1).getAsInt(), coords.get(2).getAsInt(),
                coords.get(3).getAsInt(), coords.get(4).getAsInt(), coords.get(5).getAsInt());
    }

    private static Path extract(ZipFile zip, Path root, String name, String prefix) throws IOException {
        if (!name.startsWith(prefix) || name.contains("\\") || name.contains(":")
                || java.util.Arrays.stream(name.split("/", -1)).anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."))) {
            throw new IOException("Invalid member path in the analysis archive.");
        }
        var destination = root.resolve(name).normalize();
        if (!destination.startsWith(root.resolve(prefix))) throw new IOException("Invalid archive member location.");
        if (Files.isRegularFile(destination, LinkOption.NOFOLLOW_LINKS)) return destination;
        var member = zip.getEntry(name);
        if (member == null || member.isDirectory()) throw new IOException("The archive is missing " + name + ".");
        Files.createDirectories(destination.getParent());
        try (var content = zip.getInputStream(member)) {
            Files.copy(content, destination);
        }
        return destination;
    }

    private static String text(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null) return null;
        if (entry.isDirectory() || entry.getSize() > MAX_METADATA)
            throw new IOException("Invalid or oversized " + name + " in the analysis archive.");
        try (var in = zip.getInputStream(entry)) {
            var bytes = in.readNBytes(MAX_METADATA + 1);
            if (bytes.length > MAX_METADATA) throw new IOException("Oversized " + name + " in the analysis archive.");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static String requiredText(ZipFile zip, String name) throws IOException {
        var value = text(zip, name);
        if (value == null) throw new IOException("The archive is missing " + name + ".");
        return value;
    }

    private static String required(JsonObject object, String name) throws IOException {
        var value = optional(object, name);
        if (value == null) throw new IOException("An analysis archive entry is missing " + name + ".");
        return value;
    }

    private static String optional(JsonObject object, String name) {
        var value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private ArchivedResults() {}
}
