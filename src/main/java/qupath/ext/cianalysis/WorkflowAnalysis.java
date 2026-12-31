package qupath.ext.cianalysis;

import com.google.gson.*;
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
        return configure(gui, gui.getStage(), sample, old);
    }

    public static JsonObject configure(QuPathGUI gui, javafx.stage.Window owner,
                                       ImageData<BufferedImage> sample, JsonObject old) throws IOException {
        return AnalysisWindow.workflow(gui, owner, sample, old);
    }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
             List<ProjectImageEntry<BufferedImage>> entries, JsonObject settings, Path directory,
             BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        return runWithResults(gui, project, entries, Map.of(), settings, directory, cancelled, progress);
    }

    public static List<ProjectImageEntry<BufferedImage>> runWithResults(QuPathGUI gui, Project<BufferedImage> project,
             List<ProjectImageEntry<BufferedImage>> entries, Map<String, Path> archives, JsonObject settings, Path directory,
             BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        return execute(gui,project,entries,archives,settings,directory,cancelled,progress,null);
    }

    public static boolean canReplay(Path archive, boolean connectedResults) {
        try {
            ArchivedResults.measurementRequest(archive,null,null,connectedResults);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException ex) {
            return false;
        }
    }

    /** Reuse the archived measurement files and run only the script configured in the editor. */
    public static void replay(Project<BufferedImage> project, Path archive, Map<String,Path> results,
                              JsonObject settings, Path directory, BooleanSupplier cancelled,
                              BiConsumer<Double,String> progress) throws Exception {
        execute(null,project,List.of(),results,settings,directory,cancelled,progress,archive);
    }

    private static List<ProjectImageEntry<BufferedImage>> execute(QuPathGUI gui, Project<BufferedImage> project,
             List<ProjectImageEntry<BufferedImage>> entries, Map<String,Path> archives, JsonObject settings,
             Path directory, BooleanSupplier cancelled, BiConsumer<Double,String> progress, Path archive) throws Exception {
        var script = AnalysisResults.string(settings, "script", "");
        if (script.isBlank() || script.getBytes(StandardCharsets.UTF_8).length > 512 * 1024)
            throw new IllegalArgumentException("Configure a Python, R, or QuPath Groovy script of up to 512 KiB in CI Analysis.");
        boolean annotations = settings.has("annotations") && settings.get("annotations").getAsBoolean();
        boolean detections = settings.has("detections") && settings.get("detections").getAsBoolean();
        var filename = AnalysisResults.string(settings, "scriptName", "analysis.py");
        var language = ScriptLanguage.ofFilename(filename)
                .orElseThrow(() -> new IllegalArgumentException("Use a .py, .R, or .groovy filename in CI Analysis."));
        var interpreter = language.runtime(AnalysisWindow.workflowExecutable(language, settings));
        var job = new ScriptJob();
        var observer = new WorkflowScriptProgress(filename,progress);
        var monitor = Thread.ofVirtual().start(() -> {
            try {
                while (!cancelled.getAsBoolean()) Thread.sleep(100);
                job.cancel();
            } catch (InterruptedException ignored) {}
        });
        try {
            if (archive != null) {
                var input = AnalysisInput.snapshot("Saved workflow measurements", project, (root, activeJob) -> {
                    progress.accept(.03, "Reading saved measurement tables");
                    var request = ArchivedResults.measurementRequest(archive,root,activeJob,!archives.isEmpty());
                    var sources = request.getAsJsonObject("sources");
                    var movies = new JsonObject();
                    if (!archives.isEmpty()) copyResultTables(archives,root,activeJob,sources,movies);
                    if (!movies.isEmpty()) request.add("movies",movies);
                    if (sources.isEmpty() && movies.isEmpty()) throw new IOException("No saved inputs for this script.");
                    progress.accept(.14, "Loaded " + sources.size() + " saved table(s)");
                    return request;
                });
                save(job,interpreter,script,input,directory,progress,observer);
            } else if (entries.size() == 1 && archives.isEmpty()) {
                var entry = entries.getFirst();
                var data = entry.readImageData();
                try (var server = data.getServer()) {
                    save(job, interpreter, script, AnalysisInput.fromProjectEntry(project, entry, data,
                            annotations, detections), directory, progress, observer);
                }
            } else {
                var input = AnalysisInput.snapshot("Workflow tables", project, (root, activeJob) -> {
                    var request = aggregate(project, entries, annotations, detections, root, activeJob, progress);
                    var sources = request.getAsJsonObject("sources");
                    var movies=new JsonObject();
                    copyResultTables(archives, root, activeJob, sources, movies);
                    if(!movies.isEmpty())request.add("movies",movies);
                    if (sources.isEmpty() && movies.isEmpty()) throw new IOException("No object measurements or connected result tables are available.");
                    return request;
                });
                save(job, interpreter, script, input, directory, progress, observer);
            }
        } finally { monitor.interrupt(); }
        return entries;
    }

    private static void copyResultTables(Map<String, Path> archives, Path root, ScriptJob job, JsonObject sources, JsonObject movies)
            throws IOException, InterruptedException {
        var folder = root.resolve("input");
        for (var entry : archives.entrySet()) {
            job.checkCancelled();
            if (!entry.getKey().matches("[A-Za-z0-9_-]+")) throw new IOException("Invalid result source step ID.");
            try (var result = ArchivedResults.load(entry.getValue(), false).results()) {
                for (var item : result.items()) {
                    job.checkCancelled();
                    if (item.kind()==AnalysisResults.Kind.MOVIE && item.path()!=null && item.error()==null){
                        AnalysisResults.validateMovie(item.path());
                        var key=entry.getKey()+"_"+movies.size();
                        var filename=key+".gif";
                        Files.copy(item.path(),folder.resolve(filename));
                        movies.addProperty(key,"input/"+filename);
                        continue;
                    }
                    if (item.kind() != AnalysisResults.Kind.TABLE || item.path() == null || item.error() != null) continue;
                    var source = item.path();
                    var schema = DelimitedText.inspect(source, DelimitedText.Separator.AUTO);
                    var filename = source.getFileName().toString().replaceFirst("\\.[^.]+$", "");
                    var name = entry.getKey().replace('-', '_') + "_" + filename.replaceAll("[^A-Za-z0-9_]", "_");
                    var stem = name;
                    for (int i = 2; sources.has(name); i++) name = stem + "_" + i;
                    var target = folder.resolve(name + (schema.separator() == DelimitedText.Separator.TAB ? ".tsv" : ".csv"));
                    Files.copy(source, target);
                    var reference = AnalysisInput.sourceReference(target, root, schema.separator().character, "utf-8-sig");
                    reference.add("columns", new Gson().toJsonTree(schema.columns()));
                    sources.add(name, reference);
                }
            }
        }
    }

    private static void save(ScriptJob job, ScriptLanguage.Runtime interpreter, String script, AnalysisInput input,
                             Path directory, BiConsumer<Double, String> progress,
                             WorkflowScriptProgress observer) throws Exception {
        progress.accept(0.0, "Collecting measurements");
        try (var files = RunFiles.create()) {
            var capturedText = files.path().resolve("script-text.txt");
            try (var result = job.run(interpreter, script, input, capturedText, observer)) {
                progress.accept(0.97, "Saving "+result.items().size()+" results to analysis.zip");
                OutputPane.writeAtomically(directory.resolve("analysis.zip"), path ->
                        RunArchive.write(path, result, new RunArchive.Selection(result.items(), true, true),
                                job.logText(), job.hasScriptOutput(), capturedText));
            }
        }
    }

    private static JsonObject aggregate(Project<BufferedImage> project, List<ProjectImageEntry<BufferedImage>> entries,
            boolean annotations, boolean detections, Path root, ScriptJob job,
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
                    try (var source = AnalysisInput.fromProjectEntry(project, entry, data, a, d)) {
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
            progress.accept(0.14 * (i + 1) / entries.size(), "Measurements · " + (i + 1) + " / " + entries.size()+" · "+entry.getImageName());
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
        var request = new JsonObject();
        request.addProperty("version", 1);
        request.addProperty("input_label", entries.isEmpty() ? "Workflow · Connected results" : "Workflow · " + entries.size() + " images");
        request.addProperty("aggregate", true);
        request.addProperty("image_count", entries.size());
        request.add("sources", sources);
        progress.accept(0.145, "Combining measurements from "+entries.size()+" images");
        return request;
    }

    public static boolean resultsAvailable(Path archive) { return ArchivedResults.available(archive); }

    public static void showResults(QuPathGUI gui, javafx.stage.Window owner, Path archive) {
        WorkflowResultsDialog.show(gui, owner, archive, null);
    }

    /** The step name is available before the background archive read completes. */
    public static void showResults(QuPathGUI gui, javafx.stage.Window owner, Path archive, String stepName) {
        WorkflowResultsDialog.show(gui, owner, archive, stepName);
    }

    private WorkflowAnalysis() {}
}
