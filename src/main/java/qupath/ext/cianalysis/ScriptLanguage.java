package qupath.ext.cianalysis;

import qupath.lib.gui.prefs.PathPrefs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

enum ScriptLanguage {
    PYTHON("Python", ".py", "python", "QUPATH_FULL_PYTHON"),
    R("R", ".R", "rscript", "QUPATH_FULL_RSCRIPT");

    private final String label;
    private final String suffix;
    private final String settingsKey;
    private final String standaloneVariable;

    ScriptLanguage(String label, String suffix, String settingsKey, String standaloneVariable) {
        this.label = label;
        this.suffix = suffix;
        this.settingsKey = settingsKey;
        this.standaloneVariable = standaloneVariable;
    }

    String suffix() { return suffix; }
    String settingsKey() { return settingsKey; }
    String archiveScript() { return "script" + suffix; }
    String executableLabel() { return this == R ? "Rscript" : label; }

    static Optional<ScriptLanguage> ofFilename(String filename) {
        var lower = filename.toLowerCase(Locale.ROOT);
        for (var language : values()) {
            if (lower.endsWith(language.suffix.toLowerCase(Locale.ROOT)))
                return Optional.of(language);
        }
        return Optional.empty();
    }

    Runtime runtime(String configured) throws IOException {
        var executable = configured == null || configured.isBlank() ? System.getenv(standaloneVariable) : configured;
        try {
            if ((executable == null || executable.isBlank()) && this == R) {
                var userPath = PathPrefs.userPathProperty().get();
                if (userPath != null && !userPath.isBlank()) {
                    var bundled = Path.of(userPath).toAbsolutePath().normalize().resolveSibling("REnvs")
                            .resolve("qupath-r/bin/Rscript.exe");
                    if (Files.isRegularFile(bundled))
                        executable = bundled.toString();
                }
            }
            if (executable == null || executable.isBlank())
                throw new IOException("Choose a " + executableLabel() + " executable in Settings. Standalone Full can supply one from its launcher.");
            var path = Path.of(executable).toAbsolutePath().normalize();
            if (!Files.isRegularFile(path) || !Files.isExecutable(path))
                throw new IOException(executableLabel() + " executable is unavailable: " + path);
            return new Runtime(this, path);
        } catch (InvalidPathException error) {
            throw new IOException("The " + executableLabel() + " executable path is invalid.", error);
        }
    }

    @Override public String toString() { return label; }

    record Runtime(ScriptLanguage language, Path executable) {}
}
