package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import qupath.lib.measurements.MeasurementList;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Export only the selected measurements. Image pixels and scripts from incoming reports are never loaded. */
final class ReportEngine {
    enum Type {
        PLATE("Plate Analysis", "plate-analysis"),
        TRACK("Track Analysis", "track-analysis");
        final String label, slug;
        Type(String label, String slug) { this.label = label; this.slug = slug; }
    }

    private static final Pattern WELL = Pattern.compile("([A-Za-z]{1,2})0*([1-9][0-9]{0,2})");
    private static final Pattern IMAGE_WELL = Pattern.compile("^(.+?)\\s*/\\s*([A-Za-z]{1,2}\\d+)\\s*/\\s*[^/]+$");
    private static final List<String> SHAPE = List.of("Area µm^2", "Length µm", "Circularity",
            "Solidity", "Max diameter µm", "Min diameter µm");

    static String string(JsonObject settings, String key, String fallback) {
        return AnalysisResults.string(settings, key, fallback).strip();
    }

    static boolean flag(JsonObject settings, String key, boolean fallback) {
        if (!settings.has(key)) return fallback;
        var item = settings.get(key);
        if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException(key + " must be true or false.");
        return item.getAsBoolean();
    }

    private static void choice(JsonObject settings, String key, String... names) {
        if (!List.of(names).contains(string(settings, key, names[0])))
            throw new IllegalArgumentException("Invalid " + key + ". Choose " + String.join(", ", names) + ".");
    }

    private static void range(JsonObject settings, String key, double lo, double hi, boolean integer) {
        if (!settings.has(key)) return;
        var item = settings.get(key);
        if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("A number is required for " + key + ".");
        double value = item.getAsDouble();
        if (!Double.isFinite(value) || value < lo || value > hi || (integer && Math.rint(value) != value))
            throw new IllegalArgumentException("Invalid value for " + key + ".");
    }

    private static Set<String> wells(String names) {
        var ids = new HashSet<String>();
        for (var value : names.split("[,;\\s]+")) {
            if (value.isBlank()) continue;
            var well = WELL.matcher(value);
            if (!well.matches()) throw new IllegalArgumentException("Use well names such as A01, A02, B03.");
            ids.add(well.group(1).toUpperCase(Locale.ROOT) + well.group(2));
        }
        return ids;
    }

    static void validate(Type type, JsonObject settings) {
        if (settings == null) throw new IllegalArgumentException("Configure " + type.label + " first.");
        if (string(settings, "title", "").length() > 120)
            throw new IllegalArgumentException("Keep the title below 121 characters.");
        if (type == Type.TRACK) {
            range(settings, "minFrames", 1, 10000000, true);
            range(settings, "focus", 1, 12, true);
            flag(settings, "movie", true);
            flag(settings, "shape", false);
            var signal = string(settings, "signal", "");
            if (signal.startsWith("Tracking:") || Set.of("Track ID", "Frame", "Segment", "Series",
                    "Image", "Project Entry ID", "Hours", "Parent ID", "Time s", "Direction deg").contains(signal))
                throw new IllegalArgumentException("Choose a non-tracking signal measurement.");
            return;
        }
        choice(settings, "objects", "DETECTIONS", "ANNOTATIONS", "CELLS");
        choice(settings, "statistic", "POSITIVE", "COUNT", "MEAN", "MEDIAN");
        choice(settings, "normalization", "STANDARD", "ROBUST");
        choice(settings, "direction", "HIGH", "LOW");
        if (!"COUNT".equals(string(settings, "statistic", "POSITIVE")) &&
                string(settings, "measurement", "").isBlank())
            throw new IllegalArgumentException("Choose a measurement or select Object count.");
        var known = wells(string(settings, "controls", ""));
        var positive = wells(string(settings, "positiveControls", ""));
        if (!java.util.Collections.disjoint(known, positive))
            throw new IllegalArgumentException("A well cannot be in both control groups.");
        range(settings, "threshold", -Double.MAX_VALUE, Double.MAX_VALUE, false);
        range(settings, "scoreThreshold", 0, Double.MAX_VALUE, false);
        range(settings, "minimum", 0, 1000000000, true);
        range(settings, "minCountZ", -Double.MAX_VALUE, Double.MAX_VALUE, false);
        range(settings, "maxAreaOutliers", 0, 100, false);
        for (String key : List.of("area","countMeasurement","marker","classification"))
            string(settings, key, "");
    }

    static void run(Type type, Project<BufferedImage> project, List<ProjectImageEntry<BufferedImage>> entries,
                    Map<String, Path> archives, JsonObject settings, Path directory, BooleanSupplier cancelled,
                    BiConsumer<Double, String> progress) throws IOException, InterruptedException {
        validate(type, settings);
        var config = settings.deepCopy();
        config.remove("python");
        var job = new ScriptJob();
        var script = resource("workflow-report.py") + "\n" + resource(type.slug + ".py");
        var runtime = ScriptLanguage.PYTHON.runtime(AnalysisWindow.workflowExecutable(ScriptLanguage.PYTHON, settings));
        if (cancelled.getAsBoolean()) throw new InterruptedException();
        var monitor = Thread.ofVirtual().start(() -> {
            try {
                while (!cancelled.getAsBoolean()) Thread.sleep(100);
                job.cancel();
            } catch (InterruptedException ignored) {}
        });
        try (var files = RunFiles.create()) {
            var captured = files.path().resolve("report-text.txt");
            var input = AnalysisInput.snapshot(type.label, project, (root, active) -> {
                Files.createDirectory(root.resolve("input"));
                var request = new JsonObject();
                request.addProperty("version", 1);
                request.addProperty("input_label", type.label);
                request.addProperty("image_count", entries.size());
                request.addProperty("report_type", type.name());
                request.add("report_settings", config);
                var sources = new JsonObject();
                request.add("sources", sources);
                if (type == Type.PLATE) {
                    plate(entries, config, root, active, progress, sources);
                } else {
                    if (archives.isEmpty()) throw new IOException("Connect CI Trackastra Results to Track Analysis.");
                    track(archives, entries, config, root, active, progress, sources, request);
                }
                progress.accept(.76, "Generating plots and summaries");
                return request;
            });
            try (var result = job.run(runtime, script, input, captured)) {
                if (result.exitCode() != 0) {
                    var lines = job.logText().lines().filter(s -> s.contains("Error: ")).toList();
                    throw new IOException(type.label + " failed. " + (lines.isEmpty() ? job.logText() : lines.getLast()));
                }
                job.checkCancelled();
                for (var item : result.items())
                    if (item.error() != null) throw new IOException(item.title() + " · " + item.error());
                progress.accept(.94, "Saving " + type.label + " results");
                Files.createDirectories(directory);
                OutputPane.writeAtomically(directory.resolve("analysis.zip"), target ->
                    RunArchive.write(target, result, new RunArchive.Selection(result.items(), true, true),
                            job.logText(), job.hasScriptOutput(), captured));
                progress.accept(1.0, type.label + " complete");
            }
        } finally {
            monitor.interrupt();
        }
    }

    private static String resource(String name) throws IOException {
        try (var resource = ReportEngine.class.getResourceAsStream(name)) {
            if (resource == null) throw new IOException("Missing CI Analysis resource " + name);
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String measured(MeasurementList ml, String name) {
        if (name.isBlank()) return "";
        double value = ml.get(name);
        return Double.isFinite(value) ? Double.toString(value) : "";
    }

    private static void register(JsonObject sources, Path root, String id, Path file,
                                 List<String> columns, char delimiter) {
        var ref = AnalysisInput.sourceReference(file, root, delimiter, "utf-8-sig");
        ref.add("columns", new Gson().toJsonTree(columns));
        sources.add(id, ref);
    }

    private static void plate(List<ProjectImageEntry<BufferedImage>> entries, JsonObject opts, Path root, ScriptJob job,
                              BiConsumer<Double, String> progress, JsonObject sources)
            throws IOException, InterruptedException {
        if (entries.isEmpty()) throw new IOException("Connect measured plate fields.");
        String category = string(opts, "objects", "DETECTIONS");
        String classification = string(opts, "classification", "");
        String marker = string(opts, "marker", "");
        String suffix = marker.startsWith("Cell: ") ? marker.substring(6) : "";
        List<String> features = List.of(string(opts, "measurement", ""), marker, string(opts, "area", ""),
                string(opts, "countMeasurement", ""), suffix.isBlank() ? "" : "Nucleus: " + suffix,
                suffix.isBlank() ? "" : "Cytoplasm: " + suffix);
        var file = root.resolve("input/objects.tsv");
        var columns = List.of("Plate", "Well", "Field", "Image", "Project Entry ID", "Treatment",
                "Object", "Value", "Marker", "Area", "Assigned", "Nuclear marker", "Cytoplasmic marker");
        var plateSources = new HashMap<String, String>();
        var loaded = new HashSet<List<String>>();
        try (var writer = DelimitedText.writer(file)) {
            DelimitedText.writeRow(writer, columns, '\t');
            int index = 0;
            for (var entry : entries) {
                job.checkCancelled();
                String image = entry.getImageName();
                var meta = entry.getMetadata();
                String plate = meta.getOrDefault("HCS plate", "").strip();
                String well = meta.getOrDefault("HCS well", meta.getOrDefault("Well", "")).strip();
                String field = meta.getOrDefault("HCS field", image);
                String replicate = meta.getOrDefault("HCS replicate", "").strip();
                var fromName = IMAGE_WELL.matcher(image);
                if (fromName.matches()) {
                    if (plate.isBlank()) plate = fromName.group(1).strip();
                    if (well.isBlank()) well = fromName.group(2);
                }
                if (well.isBlank()) throw new IOException("Missing HCS well metadata for " + image);
                if (plate.isBlank()) plate = meta.getOrDefault("Plate", "Project images");
                if (!replicate.isBlank()) plate += " · " + replicate;
                String source = meta.getOrDefault("HCS plate source", "");
                var previous = plateSources.putIfAbsent(plate, source);
                if (previous != null && !previous.equals(source))
                    throw new IOException("Two plate sources share the same name. Distinguish the replicates for " + plate);
                if (!loaded.add(List.of(plate, well, field)))
                    throw new IOException("This plate field occurs twice: " + image);
                var hierarchy = entry.readHierarchy();
                var objects = category.equals("ANNOTATIONS") ? hierarchy.getAnnotationObjects() : hierarchy.getDetectionObjects();
                List<String> prefix = List.of(plate, well, field, image, entry.getID(), meta.getOrDefault("HCS well content", ""));
                var values = new ArrayList<String>(columns.size());
                int written = 0;
                for (PathObject object : objects) {
                    if (category.equals("CELLS") && !object.isCell()) continue;
                    if (!classification.isBlank() && !Objects.toString(object.getPathClass(), "Unclassified").equals(classification)) continue;
                    if (written % 1024 == 0) job.checkCancelled();
                    values.clear();
                    values.addAll(prefix);
                    values.add("1");
                    var ml = object.getMeasurementList();
                    for (String feature : features) values.add(measured(ml, feature));
                    DelimitedText.writeRow(writer, values, '\t');
                    written++;
                }
                // A field with no objects is still part of the denominator for field coverage.
                if (written == 0) {
                    values.clear();
                    values.addAll(prefix);
                    values.add("0");
                    while (values.size() < columns.size()) values.add("");
                    DelimitedText.writeRow(writer, values, '\t');
                }
                progress.accept(.7 * ++index / entries.size(), "Reading " + plate + " · " + well + " · " + index + " / " + entries.size());
            }
        }
        register(sources, root, "objects", file, columns, '\t');
    }

    private static void track(Map<String, Path> archives, List<ProjectImageEntry<BufferedImage>> entries,
                              JsonObject config, Path root, ScriptJob job, BiConsumer<Double, String> progress,
                              JsonObject sources, JsonObject request) throws IOException, InterruptedException {
        var series = new JsonArray();
        boolean includeMovie = flag(config, "movie", true);
        int n = 0;
        for (var entry : archives.entrySet()) {
            job.checkCancelled();
            progress.accept(.25 * n++ / archives.size(), "Reading " + entry.getKey());
            try (var results = ArchivedResults.load(entry.getValue(), false).results()) {
                var tracking = AnalysisResults.object(results.provenance().request(), "tracking");
                var jobs = AnalysisResults.array(tracking, "jobs");
                boolean recognized = false;
                var byIndex = new HashMap<String, JsonObject>();
                for (var item : results.items()) {
                    job.checkCancelled();
                    if (item.path() == null || item.error() != null) continue;
                    String filename = item.path().getFileName().toString();
                    if (item.kind() == AnalysisResults.Kind.TABLE && filename.equals("confluence-fields.csv")) {
                        if (sources.has("coverage")) throw new IOException("Connect a single CI Confluence Results archive.");
                        copyTable(root, sources, "coverage", item.path());
                        recognized = true;
                        continue;
                    }
                    if (jobs.isEmpty()) continue;
                    String part = switch (filename) {
                        case "counts.csv" -> "counts";
                        case "tracks.csv" -> "tracks";
                        case "track-quality.csv" -> "quality";
                        case "tracks.gif" -> includeMovie ? "movie" : "";
                        default -> "";
                    };
                    if (part.isEmpty()) continue;
                    String idx = item.path().getParent().getFileName().toString();
                    if (!idx.matches("\\d+") || Integer.parseInt(idx) >= jobs.size())
                        throw new IOException("Invalid Trackastra movie index " + idx);
                    var record = byIndex.get(idx);
                    if (record == null) {
                        var source = jobs.get(Integer.parseInt(idx)).getAsJsonObject();
                        record = new JsonObject();
                        record.addProperty("image", string(source, "name", entry.getKey() + " · " + idx));
                        record.addProperty("pixel", Math.max(source.get("sx").getAsDouble(), source.get("sy").getAsDouble()));
                        record.addProperty("source", entry.getKey());
                        record.addProperty("id", series.size());
                        byIndex.put(idx, record);
                        series.add(record);
                    }
                    if (record.has(part)) throw new IOException("Duplicate Trackastra input " + filename);
                    String stem = "t" + record.get("id").getAsInt() + "_" + part;
                    if (part.equals("movie")) {
                        AnalysisResults.validateMovie(item.path());
                        String path = "input/" + stem + ".gif";
                        Files.copy(item.path(), root.resolve(path));
                        record.addProperty(part, path);
                    } else {
                        copyTable(root, sources, stem, item.path());
                        record.addProperty(part, stem);
                    }
                    recognized = true;
                }
                if (!recognized) throw new IOException("Expected CI Trackastra or CI Confluence Results for " + entry.getKey());
            }
        }
        if (series.isEmpty()) throw new IOException("Connect CI Trackastra Results to Track Analysis.");
        for (var row : series) {
            var record = row.getAsJsonObject();
            if (!record.has("counts") || !record.has("tracks"))
                throw new IOException("Missing track or count table in " + record.get("image").getAsString());
        }
        request.add("series", series);
        request.addProperty("image_count", series.size());
        var signal = string(config, "signal", "");
        boolean shape = flag(config, "shape", false);
        if (!shape && signal.isBlank()) return;
        if (entries.isEmpty()) throw new IOException("Connect the matching Trackastra Measurements for shape or signal analysis.");
        var file = root.resolve("input/shape.tsv");
        var features = new ArrayList<String>();
        if (shape) features.addAll(SHAPE);
        if (!signal.isBlank() && !features.contains(signal)) features.add(signal);
        var columns = new ArrayList<>(List.of("Image", "Project Entry ID", "Track ID", "Frame"));
        columns.addAll(features);
        var seen = new HashSet<String>();
        var images = new HashSet<String>();
        try (var writer = DelimitedText.writer(file)) {
            DelimitedText.writeRow(writer, columns, '\t');
            int i = 0;
            for (var e : entries) {
                job.checkCancelled();
                if (!images.add(e.getImageName()))
                    throw new IOException("Use unique image names when joining measurements with tracks.");
                var detections = e.readHierarchy().getDetectionObjects();
                var row = new ArrayList<String>();
                int index = 0;
                for (var object : detections) {
                    if (index++ % 1024 == 0) job.checkCancelled();
                    var ml = object.getMeasurementList();
                    String id = measured(ml, "Tracking: Track ID"), frame = measured(ml, "Tracking: Frame");
                    if (id.isEmpty() || frame.isEmpty()) continue;
                    row.clear();
                    row.add(e.getImageName());
                    row.add(e.getID());
                    row.add(id);
                    row.add(frame);
                    for (String column : features) {
                        String value = measured(ml, column);
                        if (value.isBlank() && shape && SHAPE.contains(column)) value = measured(ml, "Cell: " + column);
                        row.add(value);
                        if (!value.isBlank()) seen.add(column);
                    }
                    DelimitedText.writeRow(writer, row, '\t');
                }
                progress.accept(.25 + .45 * ++i / entries.size(), "Reading measurements · " + i + " / " + entries.size());
            }
        }
        if (shape && java.util.Collections.disjoint(seen, SHAPE))
            throw new IOException("No shape features on tracked objects. Enable shape measurements before tracking.");
        if (!signal.isBlank() && !seen.contains(signal))
            throw new IOException("No values for " + signal + " on tracked objects.");
        register(sources, root, "shape", file, columns, '\t');
    }

    private static void copyTable(Path root, JsonObject sources, String key, Path file) throws IOException {
        var schema = DelimitedText.inspect(file, DelimitedText.Separator.COMMA);
        var copied = Files.copy(file, root.resolve("input/" + key + ".csv"));
        register(sources, root, key, copied, schema.columns(), ',');
    }

    private ReportEngine() {}
}
