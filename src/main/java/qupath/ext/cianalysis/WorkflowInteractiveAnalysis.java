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
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

public final class WorkflowInteractiveAnalysis {
    public static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> image, JsonObject previous) {
        return InteractiveAnalysisWindow.configure(gui, owner, image, previous);
    }

    public static JsonObject configureFromRun(QuPathGUI gui, Window owner,
            List<ProjectImageEntry<BufferedImage>> images, JsonObject previous) {
        return InteractiveAnalysisWindow.configure(gui, owner, images, previous);
    }

    public static JsonObject configureWithResults(QuPathGUI gui, Window owner, ImageData<BufferedImage> image,
            List<ProjectImageEntry<BufferedImage>> images, JsonObject previous, Path archive) {
        return InteractiveAnalysisWindow.configure(gui, owner, image, images, previous, archive);
    }

    public static List<ProjectImageEntry<BufferedImage>> run(QuPathGUI gui, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> images, JsonObject config, Path directory, BooleanSupplier cancelled,
            BiConsumer<Double, String> progress) throws Exception {
        var settings = InteractiveCharts.settings(config);
        var job = new ScriptJob();
        var monitor = Thread.ofVirtual().start(() -> {
            try {
                while (!cancelled.getAsBoolean()) Thread.sleep(100);
                job.cancel();
            } catch (InterruptedException ignored) {}
        });
        try (var result = InteractiveCharts.generate(settings, project, images, null, job,
                AnalysisWindow.workflowExecutable(ScriptLanguage.PYTHON, config), progress)) {
            progress.accept(0.95, "Saving PNG and SVG plots");
            OutputPane.writeAtomically(directory.resolve("analysis.zip"), temporary ->
                    RunArchive.write(temporary, result, new RunArchive.Selection(result.items(), true, true),
                            job.logText(), job.hasScriptOutput(), null));
        } finally {
            monitor.interrupt();
        }
        return images;
    }

    private WorkflowInteractiveAnalysis() {}
}
