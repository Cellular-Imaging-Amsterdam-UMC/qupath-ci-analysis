package qupath.ext.cianalysis;

import com.google.gson.JsonObject;
import javafx.stage.Window;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/** JavaFX configuration and headless execution share the same report engine. */
public final class WorkflowTrackAnalysis {
    private static final ReportEngine.Type TYPE = ReportEngine.Type.TRACK;

    public static JsonObject configure(QuPathGUI gui, ImageData<BufferedImage> sample, JsonObject settings) {
        return configure(gui, gui.getStage(), sample, settings);
    }

    public static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample, JsonObject settings) {
        return configureWithResults(gui, owner, sample, List.of(), settings, null);
    }

    public static JsonObject configureFromRun(QuPathGUI gui, Window owner,
           List<ProjectImageEntry<BufferedImage>> entries, JsonObject settings) {
        return configureWithResults(gui, owner, null, entries, settings, null);
    }

    public static JsonObject configureWithResults(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample,
               List<ProjectImageEntry<BufferedImage>> entries, JsonObject settings, Path archive) {
        return ReportWindow.configure(TYPE, gui, owner, sample, entries, settings, archive);
    }

    public static void validate(JsonObject settings) {
        ReportEngine.validate(TYPE, settings);
    }

    public static void validateRunSettings(JsonObject settings) { validate(settings); }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> entries, JsonObject settings, Path directory,
            BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        return runWithResults(gui, project, entries, Map.of(), settings, directory, cancelled, progress);
    }

    public static List<ProjectImageEntry<BufferedImage>> runWithResults(QuPathGUI gui, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> entries, Map<String, Path> archives, JsonObject settings,
            Path directory, BooleanSupplier cancelled, BiConsumer<Double, String> progress) throws Exception {
        ReportEngine.run(TYPE, project, entries, archives, settings, directory, cancelled, progress);
        return entries;
    }

    public static boolean resultsAvailable(Path archive) { return ArchivedResults.available(archive); }

    public static void showResults(QuPathGUI gui, Window owner, Path archive) {
        ReportExplorer.show(TYPE, gui, owner, archive);
    }

    private WorkflowTrackAnalysis() {}
}
