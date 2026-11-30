package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

final class PythonJob {
    private static final int LOG_LIMIT = 96 * 1024;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final StringBuilder log = new StringBuilder();
    private boolean logTrimmed;
    private boolean stableLog;
    private boolean scriptOutput;
    private Process process;
    private String runtimeVersion;

    static Path interpreter(String configured) throws IOException {
        var executable = configured == null || configured.isBlank() ? System.getenv("QUPATH_FULL_PYTHON") : configured;
        if (executable == null || executable.isBlank())
            throw new IOException("Choose a Python executable in Settings. QuPath Standalone Full provides one when started with its launcher.");
        try {
            var path = Path.of(executable).toAbsolutePath().normalize();
            if (!Files.isRegularFile(path) || !Files.isExecutable(path))
                throw new IOException("Python executable is unavailable: " + path);
            return path;
        } catch (InvalidPathException error) {
            throw new IOException("The Python executable path is invalid.", error);
        }
    }

    AnalysisResults run(Path python, String source, AnalysisInput input) throws IOException, InterruptedException {
        return run(python, source, input, null);
    }

    AnalysisResults run(Path python, String source, AnalysisInput input, Path capturedText) throws IOException, InterruptedException {
        var started = Instant.now();
        scriptOutput = false;
        JsonObject request;
        RunFiles run = null;
        boolean handedOff = false;
        try {
            try (input) {
                run = RunFiles.create();
                append("Reading measurements…" + System.lineSeparator());
                checkCancelled();
                request = input.write(run.path(), this);
                try (var writer = Files.newBufferedWriter(run.path().resolve("request.json"), StandardCharsets.UTF_8)) {
                    new Gson().toJson(request, writer);
                }
            } catch (IOException | RuntimeException error) {
                throw new IOException("Could not read measurements: " + describe(error), error);
            }
            checkCancelled();
            var script = run.path().resolve("script.py");
            Files.writeString(script, source, StandardCharsets.UTF_8);
            Files.createDirectory(run.path().resolve("output"));
            append("Running Python…" + System.lineSeparator());
            int exit;
            try (var text = capturedText == null ? null : Files.newBufferedWriter(capturedText, StandardCharsets.UTF_8)) {
                exit = execute(python, run.path(), List.of(script.toString(), run.path().resolve("request.json").toString()), line -> {
                    if (!line.isBlank()) scriptOutput = true;
                    if (text != null) text.write(line);
                    append(line);
                });
            }
            checkCancelled();
            if (exit != 0)
                append(System.lineSeparator() + "Python exited with code " + exit + "." + System.lineSeparator());
            var results = AnalysisResults.load(run, input, exit, this,
                    new AnalysisResults.Provenance(source, request, started, runtimeVersion(python, run.path())));
            handedOff = true;
            return results;
        } finally {
            if (!handedOff && run != null)
                run.close();
        }
    }

    boolean hasScriptOutput() { return scriptOutput; }

    int test(Path python) throws IOException, InterruptedException {
        try (var run = RunFiles.create()) {
            var script = run.path().resolve("check_python.py");
            Files.writeString(script, """
                    import sys
                    from importlib.metadata import version
                    import numpy, pandas, matplotlib
                    print(sys.executable)
                    print(sys.version.split()[0])
                    for package in ("numpy", "pandas", "matplotlib"):
                        print(f"{package}: {version(package)}")
                    """, StandardCharsets.UTF_8);
            return execute(python, run.path(), List.of(script.toString()));
        }
    }

    int report(Path python, Path folder, Path script, Path request) throws IOException, InterruptedException {
        return execute(python, folder, List.of(script.toString(), request.toString()));
    }

    private int execute(Path python, Path folder, List<String> arguments) throws IOException, InterruptedException {
        return execute(python, folder, arguments, this::append);
    }

    private String runtimeVersion(Path python, Path folder) throws InterruptedException {
        if (runtimeVersion == null) {
            var captured = new StringBuilder();
            try {
                int status = execute(python, folder, List.of("--version"), captured::append);
                runtimeVersion = status == 0 && !captured.toString().isBlank() ? captured.toString().strip() : "Unavailable";
            } catch (IOException error) {
                runtimeVersion = "Unavailable";
            }
        }
        return runtimeVersion;
    }

    @FunctionalInterface
    private interface ProcessOutput { void accept(String chunk) throws IOException; }

    private int execute(Path python, Path folder, List<String> arguments, ProcessOutput output)
            throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of(python.toString(), "-u", "-B", "-X", "utf8"));
        command.addAll(arguments);
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        var environment = builder.environment();
        environment.remove("PYTHONPATH");
        environment.remove("PYTHONHOME");
        environment.put("PYTHONNOUSERSITE", "1");
        environment.put("MPLBACKEND", "Agg");
        var matplotlibCache = Files.createDirectories(folder.resolve("matplotlib-cache"));
        environment.put("MPLCONFIGDIR", matplotlibCache.toString());
        if (isWindows()) {
            var root = python.getParent();
            if (root != null && Files.isDirectory(root.resolve("Library/bin"))) {
                var pathKey = environment.keySet().stream().filter(key -> key.equalsIgnoreCase("PATH"))
                        .findFirst().orElse("PATH");
                var existing = environment.getOrDefault(pathKey, "");
                environment.put(pathKey, root + ";" + root.resolve("Library/bin") + ";"
                        + root.resolve("Scripts") + ";" + existing);
            }
        }
        Process current;
        synchronized (this) {
            checkCancelled();
            current = builder.start();
            process = current;
        }
        try {
            current.getOutputStream().close();
            try (var reader = new InputStreamReader(current.getInputStream(), StandardCharsets.UTF_8)) {
                var buffer = new char[4096];
                for (int count; (count = reader.read(buffer)) >= 0;) {
                    output.accept(new String(buffer, 0, count));
                    checkCancelled();
                }
            }
            return current.waitFor();
        } finally {
            if (current.isAlive())
                terminate(current);
            synchronized (this) {
                process = null;
            }
        }
    }

    void cancel() {
        cancelled.set(true);
        Process running;
        synchronized (this) {
            running = process;
        }
        if (running != null)
            Thread.ofVirtual().name("ci-analysis-stop").start(() -> terminate(running));
    }

    private static void terminate(Process process) {
        if (!process.isAlive())
            return;
        if (isWindows()) {
            try {
                var killer = new ProcessBuilder("taskkill.exe", "/PID", Long.toString(process.pid()), "/T", "/F")
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (!killer.waitFor(4, TimeUnit.SECONDS))
                    killer.destroyForcibly();
            } catch (IOException ignored) {
                // Process handles provide a fallback if taskkill is unavailable.
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
        }
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        if (process.isAlive())
            process.destroyForcibly();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    boolean isCancelled() {
        return cancelled.get();
    }

    void checkCancelled() throws InterruptedException {
        if (isCancelled() || Thread.currentThread().isInterrupted())
            throw new InterruptedException("Run cancelled.");
    }

    synchronized void append(String addition) {
        log.append(addition);
        if (log.length() > LOG_LIMIT) {
            log.delete(0, log.length() - LOG_LIMIT);
            logTrimmed = true;
        }
        stableLog = false;
    }

    synchronized String updatedLog() {
        if (stableLog)
            return null;
        stableLog = true;
        return logText();
    }

    synchronized String logText() {
        return logTrimmed ? "[Earlier output omitted]" + System.lineSeparator() + log : log.toString();
    }

    static String describe(Throwable error) {
        return error.getMessage() == null || error.getMessage().isBlank() ? error.getClass().getSimpleName() : error.getMessage();
    }
}
