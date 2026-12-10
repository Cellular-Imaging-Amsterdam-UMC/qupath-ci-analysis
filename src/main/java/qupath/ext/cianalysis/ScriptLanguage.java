package qupath.ext.cianalysis;

import qupath.lib.gui.prefs.PathPrefs;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

enum ScriptLanguage {
    PYTHON("Python", ".py", "python", "QUPATH_FULL_PYTHON"),
    R("R", ".R", "rscript", "QUPATH_FULL_RSCRIPT"),
    GROOVY("QuPath Groovy", ".groovy", "", "");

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
    boolean runsInQuPath() { return this == GROOVY; }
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
        if (runsInQuPath())
            return new Runtime(this, null);
        try {
            var path = executablePath(configured);
            if (path == null) {
                path = executablePath(System.getenv(standaloneVariable));
                if (this == R && !isExecutable(path))
                    path = bundledR().orElse(path);
            }
            if (path == null)
                throw new IOException("Choose a " + executableLabel() + " executable in Settings. Standalone Full can supply one from its launcher.");
            if (!isExecutable(path))
                throw new IOException(executableLabel() + " executable is unavailable: " + path);
            return new Runtime(this, path);
        } catch (InvalidPathException error) {
            throw new IOException("The " + executableLabel() + " executable path is invalid.", error);
        }
    }

    private static Path executablePath(String value) {
        return value == null || value.isBlank() ? null : Path.of(value.strip()).toAbsolutePath().normalize();
    }

    private static boolean isExecutable(Path path) {
        return path != null && Files.isRegularFile(path) && Files.isExecutable(path);
    }

    private static Optional<Path> bundledR() {
        var base = executablePath(System.getenv("QUPATH_BASE"));
        var bundled = bundledRAt(base);
        if (isExecutable(bundled))
            return Optional.of(bundled);

        var userPath = executablePath(PathPrefs.userPathProperty().get());
        bundled = bundledRAt(userPath == null ? null : userPath.getParent());
        if (isExecutable(bundled))
            return Optional.of(bundled);

        var source = ScriptLanguage.class.getProtectionDomain().getCodeSource();
        if (source != null && "file".equals(source.getLocation().getProtocol())) {
            try {
                for (var folder = Path.of(source.getLocation().toURI()).getParent(); folder != null; folder = folder.getParent()) {
                    bundled = bundledRAt(folder);
                    if (isExecutable(bundled))
                        return Optional.of(bundled);
                }
            } catch (URISyntaxException ignored) {
                // There is no local JAR location to check.
            }
        }
        return Optional.empty();
    }

    private static Path bundledRAt(Path folder) {
        return folder == null ? null : folder.resolve("REnvs/qupath-r/bin/Rscript.exe");
    }

    @Override public String toString() { return label; }

    record Runtime(ScriptLanguage language, Path executable) {}
}
