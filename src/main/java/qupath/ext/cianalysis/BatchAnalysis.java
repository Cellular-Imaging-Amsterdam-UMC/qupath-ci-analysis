package qupath.ext.cianalysis;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

final class BatchAnalysis {
    static AnalysisResults run(ScriptJob job, ScriptLanguage.Runtime runtime, String script, Project<BufferedImage> project,
                               List<ProjectImageEntry<BufferedImage>> images, boolean annotations, boolean detections)
            throws IOException, InterruptedException {
        var start = Instant.now();
        var files = RunFiles.create();
        var children = new ArrayList<AnalysisResults>();
        var items = new ArrayList<AnalysisResults.Item>();
        var statuses = new ArrayList<List<String>>();
        var inputs = new JsonArray();
        var tables = new LinkedHashMap<TableGroup, List<TablePart>>();
        boolean handedOff = false;
        boolean failed = false;
        try {
            var outputFolder = Files.createDirectory(files.path().resolve("output"));
            int position = 0;
            for (var entry : images) {
                job.checkCancelled();
                String name = entry.getImageName();
                String id = entry.getID();
                String state = "Finished";
                String detail = "";
                job.append("[" + ++position + "/" + images.size() + "] " + name + " · Running\n");
                try {
                    var data = entry.readImageData();
                    try (var server = data.getServer()) {
                        var input = AnalysisInput.fromProjectEntry(project, entry, data, annotations, detections);
                        var result = job.run(runtime, script, input);
                        var reference = input.image.reference();
                        children.add(new AnalysisResults(result.files(), null, List.of(), result.exitCode(),
                                result.provenance(), List.of()));
                        var occurrences = new HashMap<String, Integer>();
                        String prefix = name + " [" + id + "] · ";
                        for (var item : result.items()) {
                            items.add(item.forImage(reference, prefix));
                            if (item.kind() == AnalysisResults.Kind.TABLE && item.error() == null && result.exitCode() == 0) {
                                var group = new TableGroup(item.title(), occurrences.merge(item.title(), 1, Integer::sum));
                                tables.computeIfAbsent(group, key -> new ArrayList<>()).add(new TablePart(name, id, item.path()));
                            }
                        }
                        if (result.exitCode() != 0) {
                            state = "Failed";
                            detail = runtime.language() + " exited with code " + result.exitCode();
                        }
                    }
                } catch (InterruptedException error) {
                    throw error;
                } catch (Exception error) {
                    state = "Failed";
                    detail = ScriptJob.describe(error);
                }
                failed |= state.equals("Failed");
                statuses.add(List.of(name, id, state, detail));
                var record = new JsonObject();
                record.addProperty("name", name);
                record.addProperty("project_entry_id", id);
                record.addProperty("status", state);
                if (!detail.isEmpty())
                    record.addProperty("detail", detail);
                inputs.add(record);
                job.append(name + " · " + state + (detail.isEmpty() ? "" : " · " + detail) + "\n");
            }

            var statusFile = outputFolder.resolve("batch-status.csv");
            try (var out = DelimitedText.writer(statusFile)) {
                DelimitedText.writeRow(out, List.of("Project Image", "Project Entry ID", "Status", "Detail"), ',');
                for (var row : statuses)
                    DelimitedText.writeRow(out, row, ',');
            }
            var batchItems = new ArrayList<AnalysisResults.Item>();
            batchItems.add(new AnalysisResults.Item(AnalysisResults.Kind.TABLE, "Batch status", statusFile, null, null, null, null));
            int index = 0;
            for (var group : tables.entrySet()) {
                job.checkCancelled();
                var path = outputFolder.resolve("combined-" + ++index + ".csv");
                var title = "Combined · " + group.getKey().title()
                        + (group.getKey().occurrence() > 1 ? " (" + group.getKey().occurrence() + ")" : "");
                try {
                    combine(job, group.getValue(), path);
                    batchItems.add(new AnalysisResults.Item(AnalysisResults.Kind.TABLE, title, path, null, null, null, null));
                } catch (IOException error) {
                    failed = true;
                    job.append(title + " · " + ScriptJob.describe(error) + "\n");
                    batchItems.add(new AnalysisResults.Item(AnalysisResults.Kind.TABLE, title, null, null, null, null, ScriptJob.describe(error)));
                }
            }
            batchItems.addAll(items);
            var request = new JsonObject();
            request.addProperty("version", 1);
            request.addProperty("batch", true);
            request.add("images", inputs);
            String version = children.isEmpty() ? "Unavailable" : children.getFirst().provenance().runtimeVersion();
            handedOff = true;
            return new AnalysisResults(files, null, List.copyOf(batchItems), failed ? 1 : 0,
                    new AnalysisResults.Provenance(script, request, start, runtime.language(), version), List.copyOf(children));
        } finally {
            if (!handedOff) {
                children.forEach(AnalysisResults::close);
                files.close();
            }
        }
    }

    static void combine(ScriptJob job, List<TablePart> parts, Path destination) throws IOException, InterruptedException {
        var union = new LinkedHashSet<String>();
        for (var part : parts) {
            try (var reader = new DelimitedText.Reader(part.path(), DelimitedText.outputSeparator(part.path()))) {
                union.addAll(reader.header());
            }
        }
        var header = new ArrayList<String>();
        header.add(unique("Project Image", union));
        header.add(unique("Project Entry ID", union));
        header.addAll(union);
        try (var out = DelimitedText.writer(destination)) {
            DelimitedText.writeRow(out, header, ',');
            for (var part : parts) {
                try (var reader = new DelimitedText.Reader(part.path(), DelimitedText.outputSeparator(part.path()))) {
                    var columns = reader.header();
                    var positions = new HashMap<String, Integer>();
                    for (int i = 0; i < columns.size(); i++)
                        positions.put(columns.get(i), i);
                    var merged = new ArrayList<String>(header.size());
                    for (List<String> row; (row = reader.next()) != null;) {
                        job.checkCancelled();
                        DelimitedText.requireWidth(columns, row, reader.record);
                        merged.add(part.image());
                        merged.add(part.id());
                        for (var column : union) {
                            var position = positions.get(column);
                            merged.add(position == null ? "" : row.get(position));
                        }
                        DelimitedText.writeRow(out, merged, ',');
                        merged.clear();
                    }
                }
            }
        }
    }

    private static String unique(String label, java.util.Set<String> columns) {
        var name = label;
        for (int suffix = 2; columns.contains(name); suffix++)
            name = label + " (" + suffix + ")";
        return name;
    }

    record TablePart(String image, String id, Path path) {}
    private record TableGroup(String title, int occurrence) {}
}
