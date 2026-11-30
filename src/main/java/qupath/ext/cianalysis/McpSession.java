package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import javafx.application.Platform;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** Project scope and requests owned by the JavaFX thread. Network calls can only propose actions. */
final class McpSession implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private static final int SCRIPT_BYTES = 512 * 1024;
    private static final int HISTORY_LIMIT = 32;
    private static final Pattern SCRIPT_NAME = Pattern.compile("[\\p{L}\\p{N}_][\\p{L}\\p{N} _.()\\-]{0,119}\\.[pP][yY]");
    private static final Pattern DEVICE_NAME = Pattern.compile("(?i)(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?");
    private static final Pattern REVISION = Pattern.compile("[a-f0-9]{64}");
    private final Path directory;
    private final AnalysisDialogs.InputSource capture;
    private final Runnable changed;
    private final Map<String, Status> history = new LinkedHashMap<>();
    private final McpBridge bridge;
    private Request pending;
    private boolean closed;

    McpSession(Path directory, AnalysisDialogs.InputSource capture, Runnable changed) throws IOException {
        this.directory = directory;
        this.capture = capture;
        this.changed = changed;
        requireDirectory();
        bridge = McpBridge.start(this::call);
    }

    McpBridge bridge() {
        return bridge;
    }

    Request pending() {
        return pending;
    }

    private JsonElement call(String tool, JsonObject arguments) throws Exception {
        if (tool.equals("get_context"))
            return context();
        return onFx(() -> {
            requireOpen();
            return switch (tool) {
                case "list_scripts" -> GSON.toJsonTree(Map.of("scripts", listScripts()));
                case "read_script" -> GSON.toJsonTree(readScript(name(arguments)));
                case "propose_script" -> GSON.toJsonTree(propose(arguments));
                case "request_run" -> GSON.toJsonTree(requestRun(arguments));
                case "get_status" -> GSON.toJsonTree(status(required(arguments, "request_id")));
                default -> throw new IllegalArgumentException("Unknown Local MCP tool.");
            };
        });
    }

    private JsonObject context() throws Exception {
        var context = new JsonObject();
        context.addProperty("contract_version", 1);
        context.addProperty("run_requires_confirmation", true);
        var input = onFx(() -> {
            requireOpen();
            try {
                return capture.capture();
            } catch (IOException error) {
                context.addProperty("input_status", PythonJob.describe(error));
                return null;
            }
        });
        if (input != null) {
            try (input) {
                var bounded = new LinkedHashMap<String, Object>();
                input.schema().forEach((key, fields) -> bounded.put(key, Map.of(
                        "columns", fields.stream().limit(512).toList(), "truncated", fields.size() > 512)));
                context.add("sources", GSON.toJsonTree(bounded));
            } catch (IOException error) {
                context.addProperty("input_status", "QuPath could not read the selected input schema.");
            }
        }
        onFx(() -> {
            requireOpen();
            return null;
        });
        return context;
    }

    private java.util.List<String> listScripts() throws IOException {
        requireDirectory();
        if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS))
            return java.util.List.of();
        try (var files = Files.list(directory)) {
            return files.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .map(path -> path.getFileName().toString()).filter(SCRIPT_NAME.asMatchPredicate())
                    .sorted(Comparator.naturalOrder()).limit(512).toList();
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

    private Status propose(JsonObject arguments) throws IOException {
        requireIdleSlot();
        var name = name(arguments);
        var source = required(arguments, "source").replace("\r\n", "\n").replace('\r', '\n');
        if (source.getBytes(StandardCharsets.UTF_8).length > SCRIPT_BYTES)
            throw new IllegalArgumentException("Local MCP supports scripts up to 512 KiB.");
        var expected = AnalysisResults.string(arguments, "revision", null);
        if (expected != null && !REVISION.matcher(expected).matches())
            throw new IllegalArgumentException("Use the revision returned by read_script.");
        var current = checkRevision(name, expected);
        pending = new Request(UUID.randomUUID().toString(), name, source, current == null ? null : current.source(),
                expected, true, false);
        return remember(pending, "awaiting_review");
    }

    private Status requestRun(JsonObject arguments) throws IOException {
        String id = AnalysisResults.string(arguments, "request_id", null);
        String name = AnalysisResults.string(arguments, "name", null);
        if ((id == null) == (name == null))
            throw new IllegalArgumentException("Supply either a proposal request_id or a saved script name.");
        if (id != null) {
            if (pending == null || !id.equals(pending.request_id()))
                throw new IllegalArgumentException("This proposal is no longer awaiting review. Use the saved script name or submit a new proposal.");
            pending = new Request(id, pending.name(), pending.source(), pending.original(), pending.expectedRevision(),
                    pending.proposal(), true);
        } else {
            requireIdleSlot();
            var script = readScript(name(arguments));
            pending = new Request(UUID.randomUUID().toString(), script.name(), script.source(), null,
                    script.revision(), false, true);
        }
        return remember(pending, "awaiting_confirmation");
    }

    Status status(String id) {
        var status = history.get(id);
        if (status == null)
            throw new IllegalArgumentException("The request ID was not found in this Local MCP session.");
        return status;
    }

    void verify(Request request) throws IOException {
        requireOpen();
        if (pending != request)
            throw new IllegalStateException("The MCP request changed. Close this review and open it again.");
        checkRevision(request.name(), request.expectedRevision());
    }

    Path save(Request request) throws IOException {
        verify(request);
        Files.createDirectories(directory);
        var destination = path(request.name());
        if (request.expectedRevision() == null) {
            try {
                Files.writeString(destination, request.source(), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            } catch (FileAlreadyExistsException error) {
                throw new IOException("This script already exists. Refresh the proposal with its current revision.", error);
            }
        } else {
            OutputPane.writeAtomically(destination, temporary -> Files.writeString(temporary, request.source(), StandardCharsets.UTF_8));
        }
        if (request.runRequested()) {
            pending = new Request(request.request_id(), request.name(), request.source(), null, revision(request.source()), false, true);
            remember(pending, "awaiting_confirmation");
        } else {
            pending = null;
            remember(request, "saved");
        }
        return destination;
    }

    void discard(Request request) {
        if (pending == request) {
            pending = null;
            remember(request, "declined");
        }
    }

    void started(Request request) {
        if (pending == request) {
            pending = null;
            remember(request, "running");
        }
    }

    void finished(Request request, String status) {
        if (!closed && history.containsKey(request.request_id()))
            remember(request, status);
    }

    private Status remember(Request request, String state) {
        var status = new Status(request.request_id(), request.name(), state);
        history.put(request.request_id(), status);
        if (history.size() > HISTORY_LIMIT)
            history.remove(history.keySet().iterator().next());
        changed.run();
        return status;
    }

    private Script checkRevision(String name, String expected) throws IOException {
        if (!Files.exists(path(name), LinkOption.NOFOLLOW_LINKS)) {
            if (expected != null)
                throw new IllegalArgumentException("This script was removed. Refresh the project script list.");
            return null;
        }
        if (expected == null)
            throw new IllegalArgumentException("This script already exists. Read it and supply its revision.");
        var current = readScript(name);
        if (!current.revision().equals(expected))
            throw new IllegalArgumentException("This script changed on disk. Read the latest revision and submit a new proposal.");
        return current;
    }

    private void requireIdleSlot() {
        if (pending != null)
            throw new IllegalStateException("QuPath already has a pending MCP request. Review or decline it first.");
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

    private static String name(JsonObject arguments) {
        var name = required(arguments, "name");
        if (!SCRIPT_NAME.matcher(name).matches() || DEVICE_NAME.matcher(name).matches())
            throw new IllegalArgumentException("Use a simple .py filename in the project's pythonscripts folder.");
        return name;
    }

    private static String required(JsonObject arguments, String key) {
        var value = AnalysisResults.string(arguments, key, "");
        if (value.isBlank())
            throw new IllegalArgumentException("Provide " + key + ".");
        return value;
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
            pending = null;
            history.clear();
            bridge.close();
        }
    }

    record Request(String request_id, String name, String source, String original, String expectedRevision,
                   boolean proposal, boolean runRequested) {}
    private record Script(String name, String source, String revision) {}
    record Status(String request_id, String name, String status) {}
}
