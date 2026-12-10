package qupath.ext.cianalysis;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class AnalysisAssets {
    private static final String SKILL = "qupath-ci-analysis/";

    static InputStream open(String name) throws IOException {
        var stream = AnalysisAssets.class.getResourceAsStream(name);
        if (stream == null)
            throw new IOException("Missing CI Analysis resource: " + name);
        return stream;
    }

    static String text(String name) {
        try (var stream = open(name)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }

    static void saveSkill(Path target) throws IOException {
        OutputPane.writeAtomically(target, path -> {
            try (var out = new ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8)) {
                copy(out, "skill/SKILL.md", "SKILL.md");
                copy(out, "skill/contract.md", "references/contract.md");
                copy(out, "measurement-summary.py", "scripts/measurement-summary.py");
                copy(out, "new-analysis.py", "scripts/new-analysis.py");
                copy(out, "new-analysis.R", "scripts/new-analysis.R");
                copy(out, "new-analysis.groovy", "scripts/new-analysis.groovy");
                for (var example : java.util.List.of("annotation-intensity", "counts-by-class", "channel-scatter", "class-overlays"))
                    copy(out, "examples/" + example + ".groovy", "scripts/" + example + ".groovy");
            }
        });
    }

    private static void copy(ZipOutputStream zip, String name, String path) throws IOException {
        zip.putNextEntry(new ZipEntry(SKILL + path));
        try (var stream = open(name)) {
            stream.transferTo(zip);
        }
        zip.closeEntry();
    }
}
