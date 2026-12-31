package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import qupath.lib.common.GeneralTools;
import qupath.lib.gui.scripting.QPEx;
import qupath.lib.gui.scripting.languages.GroovyLanguage;
import qupath.lib.scripting.ScriptParameters;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.script.ScriptException;

final class ScriptJob {
    private static final int LOG_LIMIT = 96 * 1024;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final StringBuilder log = new StringBuilder();
    private boolean logTrimmed;
    private boolean stableLog;
    private boolean scriptOutput;
    private Process process;
    private Thread groovyThread;
    private String runtimeVersion;

    AnalysisResults run(ScriptLanguage.Runtime runtime, String source, AnalysisInput input) throws IOException, InterruptedException {
        return run(runtime, source, input, null);
    }

    AnalysisResults run(ScriptLanguage.Runtime runtime, String source, AnalysisInput input, Path capturedText) throws IOException, InterruptedException {
        return run(runtime,source,input,capturedText,null);
    }

    AnalysisResults run(ScriptLanguage.Runtime runtime, String source, AnalysisInput input, Path capturedText,
                        WorkflowScriptProgress observer) throws IOException, InterruptedException {
        var language = runtime.language();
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
            var script = run.path().resolve(language.archiveScript());
            Files.writeString(script, source, StandardCharsets.UTF_8);
            Files.createDirectory(run.path().resolve("output"));
            append("Running " + language + "…" + System.lineSeparator());
            if(observer!=null)observer.started();
            int exit;
            try (var text = capturedText == null ? null : Files.newBufferedWriter(capturedText, StandardCharsets.UTF_8)) {
                var requestPath = run.path().resolve("request.json");
                ProcessOutput output = line -> {
                    if (!line.isBlank()) scriptOutput = true;
                    if (text != null) text.write(line);
                    append(line);
                    if(observer!=null)observer.accept(line);
                };
                exit = language.runsInQuPath()
                        ? executeGroovy(script, source, requestPath, input, output)
                        : execute(runtime, run.path(), List.of(script.toString(), requestPath.toString()), output);
            }
            checkCancelled();
            if (exit != 0)
                append(System.lineSeparator() + language + " exited with code " + exit + "." + System.lineSeparator());
            if(observer!=null){
                if(exit!=0)throw new IOException(observer.failure(logText(),exit));
                observer.checking();
            }
            var results = AnalysisResults.load(run, input, exit, this,
                    new AnalysisResults.Provenance(source, request, started, language, runtimeVersion(runtime, run.path())));
            handedOff = true;
            return results;
        } finally {
            if (!handedOff && run != null)
                run.close();
        }
    }

    boolean hasScriptOutput() { return scriptOutput; }

    int test(ScriptLanguage.Runtime runtime) throws IOException, InterruptedException {
        try (var run = RunFiles.create()) {
            var script = run.path().resolve("check" + runtime.language().suffix());
            var code = switch (runtime.language()) {
                case PYTHON -> """
                    import sys
                    from importlib.metadata import version
                    import numpy, pandas, matplotlib
                    print(sys.executable)
                    print(sys.version.split()[0])
                    for package in ("numpy", "pandas", "matplotlib"):
                        print(f"{package}: {version(package)}")
                    """;
                case GROOVY -> throw new IllegalArgumentException("QuPath provides the Groovy runtime.");
                case R -> """
                    cat(R.version.string, "\\n")
                    for (package in c("jsonlite", "readr", "dplyr", "ggplot2", "ragg", "svglite")) {
                        if (!requireNamespace(package, quietly = TRUE)) stop(paste("Missing R package:", package))
                        cat(package, ": ", as.character(packageVersion(package)), "\\n", sep = "")
                    }
                    """;
            };
            Files.writeString(script, code, StandardCharsets.UTF_8);
            return execute(runtime, run.path(), List.of(script.toString()));
        }
    }

    int report(ScriptLanguage.Runtime runtime, Path folder, Path script, Path request) throws IOException, InterruptedException {
        return execute(runtime, folder, List.of(script.toString(), request.toString()));
    }

    private int execute(ScriptLanguage.Runtime runtime, Path folder, List<String> arguments) throws IOException, InterruptedException {
        return execute(runtime, folder, arguments, this::append);
    }

    private String runtimeVersion(ScriptLanguage.Runtime runtime, Path folder) throws InterruptedException {
        if (runtime.language().runsInQuPath())
            return "QuPath " + GeneralTools.getVersion() + " · Groovy";
        if (runtimeVersion == null) {
            var captured = new StringBuilder();
            try {
                int status = execute(runtime, folder, List.of("--version"), captured::append);
                runtimeVersion = status == 0 && !captured.toString().isBlank() ? captured.toString().strip() : "Unavailable";
            } catch (IOException error) {
                runtimeVersion = "Unavailable";
            }
        }
        return runtimeVersion;
    }

    @FunctionalInterface
    private interface ProcessOutput { void accept(String chunk) throws IOException; }

    private int execute(ScriptLanguage.Runtime runtime, Path folder, List<String> arguments, ProcessOutput output)
            throws IOException, InterruptedException {
        var command = new ArrayList<String>();
        command.add(runtime.executable().toString());
        if (runtime.language() == ScriptLanguage.PYTHON)
            command.addAll(List.of("-u", "-B", "-X", "utf8"));
        else if (!arguments.equals(List.of("--version")))
            command.addAll(List.of("--vanilla", "--encoding=UTF-8"));
        command.addAll(arguments);
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        var environment = builder.environment();
        if (runtime.language() == ScriptLanguage.PYTHON)
            configurePython(environment, runtime.executable(), folder);
        else {
            environment.remove("R_HOME");
            if (isWindows())
                environment.entrySet().removeIf(entry -> (entry.getKey().equals("LANG") || entry.getKey().startsWith("LC_"))
                        && entry.getValue().equalsIgnoreCase("C.UTF-8"));
        }
        return execute(builder, output);
    }

    private static void configurePython(java.util.Map<String, String> environment, Path python, Path folder)
            throws IOException {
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
    }

    private int executeGroovy(Path script, String source, Path request, AnalysisInput input, ProcessOutput output)
            throws IOException, InterruptedException {
        var writer = new Writer() {
            @Override
            public void write(char[] chars, int offset, int length) throws IOException {
                output.accept(new String(chars, offset, length));
            }

            @Override public void flush() {}
            @Override public void close() {}
        };
        synchronized (this) {
            checkCancelled();
            groovyThread = Thread.currentThread();
        }
        // The script engine uses the calling thread's context loader as its parent.
        // Workflow and MCP workers can inherit the application loader without extensions.
        var thread = Thread.currentThread();
        var previousLoader = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(GroovyResults.class.getClassLoader());
            GroovyLanguage.getInstance().execute(ScriptParameters.builder()
                    .setFile(script.toFile()).setScript(source).setArgs(new String[]{request.toString()})
                    .setProject(input.project).setImageData(input.image == null ? null : input.image.data())
                    .setDefaultImports(QPEx.getCoreClasses()).setDefaultStaticImports(List.of(QPEx.class))
                    .setWriter(writer).setErrorWriter(writer).doUpdateHierarchy(false).build());
            return 0;
        } catch (ScriptException error) {
            checkCancelled();
            output.accept(describe(error) + System.lineSeparator());
            return 1;
        } finally {
            synchronized (this) {
                groovyThread = null;
            }
            thread.setContextClassLoader(previousLoader);
        }
    }

    private int execute(ProcessBuilder builder, ProcessOutput output) throws IOException, InterruptedException {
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
            if (groovyThread != null)
                groovyThread.interrupt();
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
