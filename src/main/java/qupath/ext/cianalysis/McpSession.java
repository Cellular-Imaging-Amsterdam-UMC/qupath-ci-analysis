package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import javafx.application.Platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** Project-scoped automation enabled by the user for the lifetime of the window. */
final class McpSession implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private static final int SCRIPT_BYTES = 512 * 1024;
    private static final int HISTORY_LIMIT = 32;
    private static final Pattern SCRIPT_NAME = Pattern.compile("[\\p{L}\\p{N}_][\\p{L}\\p{N} _.()\\-]{0,119}\\.(?:[pP][yY]|[rR]|(?i:groovy))");
    private static final Pattern DEVICE_NAME = Pattern.compile("(?i)(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?");
    private final AnalysisWindow window;
    private final Path directory;
    private final Map<String, Status> history = new LinkedHashMap<>();
    private final AnalysisMcp bridge;
    private Completed output;
    private boolean closed;

    McpSession(AnalysisWindow window, Path directory) throws IOException {
        this.window = window;
        this.directory = directory;
        requireDirectory();
        bridge = AnalysisMcp.connect(window.qupath(), this::call);
    }

    AnalysisMcp bridge() {
        return bridge;
    }

    String projectName() {
        var folder = directory.getParent();
        return folder.getFileName() == null ? folder.toString() : folder.getFileName().toString();
    }

    private JsonElement call(String tool, JsonObject arguments) throws Exception {
        try {
            var result = switch (tool) {
                case "get_context" -> context(Inputs.parse(arguments));
                case "read_result" -> readResult(arguments);
                default -> onFx(() -> dispatch(tool, arguments));
            };
            log(tool + " · completed");
            return result;
        } catch (IOException error) {
            log(tool + " · " + ScriptJob.describe(error));
            throw new IllegalStateException(ScriptJob.describe(error), error);
        } catch (Exception error) {
            log(tool + " · " + ScriptJob.describe(error));
            throw error;
        }
    }

    private JsonElement dispatch(String tool, JsonObject args) throws IOException {
        requireOpen();
        return switch (tool) {
            case "list_scripts" -> GSON.toJsonTree(Map.of("scripts", listScripts()));
            case "read_script" -> GSON.toJsonTree(readScript(name(args)));
            case "write_script", "propose_script" -> GSON.toJsonTree(writeScript(args));
            case "request_run" -> GSON.toJsonTree(run(args));
            case "get_status" -> GSON.toJsonTree(status(required(args, "request_id")));
            case "get_results" -> results(required(args, "request_id"));
            default -> throw new IllegalArgumentException("Unknown Local MCP tool.");
        };
    }

    private JsonObject context(Inputs selection) throws Exception {
        var context = new JsonObject();
        context.addProperty("project_name", projectName());
        context.addProperty("contract", "QuPath CI Analysis measurement contract");
        context.addProperty("contract_version", 1);
        context.addProperty("script_contract", CONTRACT);
        var input = onFx(() -> {
            requireOpen();
            try {
                return window.captureMcpInput(selection, false);
            } catch (IOException error) {
                context.addProperty("input_status", ScriptJob.describe(error));
                return null;
            }
        });
        if (input != null) {
            try (input) {
                var bounded = new LinkedHashMap<String, Object>();
                var counts = input.objectCounts();
                input.schema(false).forEach((key, fields) -> {
                    var overview = new LinkedHashMap<String, Object>();
                    overview.put("columns", fields.stream().limit(512).toList());
                    overview.put("truncated", fields.size() > 512);
                    if (counts.containsKey(key))
                        overview.put("rows", counts.get(key));
                    bounded.put(key, overview);
                });
                context.addProperty("input_label", input.label);
                context.add("sources", GSON.toJsonTree(bounded));
            } catch (IOException error) {
                context.addProperty("input_status", "QuPath could not read the selected input schema.");
            }
        }
        onFx(() -> { requireOpen(); return null; });
        return context;
    }

    private List<String> listScripts() throws IOException {
        requireDirectory();
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS))
            return List.of();
        try (var files = Files.list(directory)) {
            return files.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .map(path -> path.getFileName().toString()).filter(McpSession::validName).sorted().limit(512).toList();
        }
    }

    private Script readScript(String name) throws IOException {
        var path = path(name);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("The project script was not found.");
        if (Files.size(path) > SCRIPT_BYTES)
            throw new IllegalArgumentException("Local MCP supports scripts up to 512 KiB.");
        var source = AnalysisWindow.readUtf8Script(path);
        return new Script(name, source, revision(source));
    }

    private Status writeScript(JsonObject args) throws IOException {
        var name = name(args);
        var source = required(args, "source").replace("\r\n", "\n").replace('\r', '\n');
        if (source.getBytes(StandardCharsets.UTF_8).length > SCRIPT_BYTES)
            throw new IllegalArgumentException("Local MCP supports scripts up to 512 KiB.");
        var expected = AnalysisResults.string(args, "revision", null);
        var target = path(name);
        boolean exists = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        if (exists && expected == null)
            throw new IllegalArgumentException("This script already exists. Read it and supply its revision.");
        if (expected != null && (!exists || !expected.equals(readScript(name).revision())))
            throw new IllegalArgumentException("The script on disk changed. Read the current revision before editing.");
        window.verifyMcpWrite(target);
        Files.createDirectories(directory);
        if (exists) {
            OutputPane.writeAtomically(target, tmp -> Files.writeString(tmp, source, StandardCharsets.UTF_8));
        } else {
            var temporary = Files.createTempFile(directory, ".mcp-script-", ".tmp");
            try {
                Files.writeString(temporary, source, StandardCharsets.UTF_8, StandardOpenOption.WRITE);
                Files.move(temporary, target);
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        window.mcpScriptWritten(target, source);
        window.mcpEvent("Saved " + name);
        return remember(new Status(newId(), name, "saved", revision(source)));
    }

    private Status run(JsonObject args) throws IOException {
        var id = AnalysisResults.string(args, "request_id", null);
        var givenName = AnalysisResults.string(args, "name", null);
        if ((id == null) == (givenName == null))
            throw new IllegalArgumentException("Supply either a saved script name or the request_id from write_script.");
        var saved = id == null ? null : status(id);
        if (saved != null && !saved.status().equals("saved"))
            throw new IllegalArgumentException("Run by script name or use the ID of a newly saved script.");
        var script = readScript(saved == null ? name(args) : saved.name());
        var expected = AnalysisResults.string(args, "revision", saved == null ? null : saved.revision());
        if (expected != null && !expected.equals(script.revision()))
            throw new IllegalArgumentException("The script on disk changed. Read the current revision before running.");
        var selection = Inputs.parse(args);
        var running = new Status(id == null ? newId() : id, script.name(), "running", script.revision());
        window.startMcpRun(script.source(), path(script.name()), selection, (state, results, messages) -> {
            if (!closed) {
                var done = remember(new Status(running.request_id(), script.name(), state, script.revision()));
                output = new Completed(done, results, messages);
                window.mcpEvent(script.name() + " · " + state + (results == null ? "" : " · " + results.items().size() + " result items"));
            }
        });
        window.mcpEvent("Started " + script.name() + (selection.sources().isEmpty() ? "" : " · " + String.join(", ", selection.sources())));
        return remember(running);
    }

    private Status status(String id) {
        var result = history.get(id);
        if (result == null)
            throw new IllegalArgumentException("The request ID was not found in this Local MCP session.");
        return result;
    }

    private Status remember(Status status) {
        history.put(status.request_id(), status);
        if (history.size() > HISTORY_LIMIT)
            history.remove(history.keySet().iterator().next());
        return status;
    }

    void clearResults() {
        output = null;
    }

    private JsonElement results(String id) {
        var result = GSON.toJsonTree(status(id)).getAsJsonObject();
        boolean available = output != null && output.status().request_id().equals(id);
        result.addProperty("output_available", available);
        if (available)
            McpResults.describe(result, output.results(), output.messages());
        return result;
    }

    private JsonObject readResult(JsonObject args) throws Exception {
        var id = required(args, "request_id");
        int index = AnalysisResults.integer(args, "item", 0);
        var item = onFx(() -> {
            requireOpen();
            if (output == null || !output.status().request_id().equals(id) || output.results() == null)
                throw new IllegalArgumentException("Run output is no longer available. Run the script again.");
            var items = output.results().items();
            if (index < 1 || index > items.size())
                throw new IllegalArgumentException("Use an item number from get_results.");
            return items.get(index - 1);
        });
        var value = McpResults.read(item, args);
        onFx(() -> {
            requireOpen();
            if (output == null || !output.status().request_id().equals(id))
                throw new IllegalArgumentException("Run output was replaced. Run the script again.");
            return null;
        });
        return value;
    }

    private void log(String message) {
        Platform.runLater(() -> { if (!closed) window.mcpEvent(message); });
    }

    private void requireOpen() {
        if (closed)
            throw new IllegalStateException("Local MCP is disabled for this project.");
    }

    private void requireDirectory() throws IOException {
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS) &&
                (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
                        || !directory.toRealPath().equals(directory.getParent().toRealPath().resolve(directory.getFileName()))))
            throw new IOException("The project's pythonscripts folder must be a regular directory.");
    }

    private Path path(String name) throws IOException {
        requireDirectory();
        return directory.resolve(name);
    }

    private static String name(JsonObject args) {
        var name = required(args, "name");
        if (!validName(name))
            throw new IllegalArgumentException("Use a simple .py, .R, or .groovy filename in the project's pythonscripts folder.");
        return name;
    }

    private static boolean validName(String name) {
        return SCRIPT_NAME.matcher(name).matches() && !DEVICE_NAME.matcher(name).matches();
    }

    private static String required(JsonObject args, String key) {
        var value = AnalysisResults.string(args, key, "");
        if (value.isBlank())
            throw new IllegalArgumentException("Provide " + key + ".");
        return value;
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }

    private static String revision(String source) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static <T> T onFx(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        Platform.runLater(task);
        try {
            return task.get(15, TimeUnit.SECONDS);
        } catch (TimeoutException error) {
            task.cancel(false);
            throw new IllegalStateException("QuPath is busy. Try again when the CI Analysis window is available.");
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause)
                throw cause;
            throw error;
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            output = null;
            history.clear();
            bridge.close();
        }
    }

    record Inputs(List<String> sources, Boolean selectedOnly) {
        static Inputs parse(JsonObject args) {
            var sources = new LinkedHashSet<String>();
            for (var item : AnalysisResults.array(args, "sources")) {
                if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()
                        || !List.of("annotations", "detections", "file").contains(item.getAsString()))
                    throw new IllegalArgumentException("Choose annotations, detections, or file as the input sources.");
                sources.add(item.getAsString());
            }
            if (sources.contains("file") && sources.size() > 1)
                throw new IllegalArgumentException("Use file on its own or select live measurement sources.");
            var selected = args.get("selected_only");
            if (selected != null && (!selected.isJsonPrimitive() || !selected.getAsJsonPrimitive().isBoolean()))
                throw new IllegalArgumentException("selected_only must be true or false.");
            return new Inputs(List.copyOf(sources), selected == null ? null : selected.getAsBoolean());
        }
    }

    private record Script(String name, String source, String revision) {}
    private record Status(String request_id, String name, String status, String revision) {}
    private record Completed(Status status, AnalysisResults results, String messages) {}

    private static final String CONTRACT = """
            Use a .py file for Python, a .R file for R, or a .groovy file for native QuPath Groovy.
            Use the exact column names returned here.
            Read the JSON request path from sys.argv[1] in Python, commandArgs(trailingOnly = TRUE)[1] in R, or args[0] in Groovy.
            For each requested source, read its relative path from request["sources"] with its delimiter and encoding.
            Resolve paths relative to the request's parent. Print text or write CSV/TSV and PNG plots into output/.
            output/results.json v1 supports kind table, plot, image (PNG), and qupath_image (QuPath-rendered crop).
            Save a same-stem SVG beside a plot's PNG or set the plot item's svg path to offer vector export.
            Use source and object_id_column on table items to link rows to an object. QuPath image overlays use
            source, object_id, mode, color, and an optional label for the PNG legend.
            Add scatter details to a plot for interactive linking from a points table. See the CI Analysis contract.
            """;
}
