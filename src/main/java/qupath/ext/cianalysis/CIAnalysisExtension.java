package qupath.ext.cianalysis;

import javafx.application.Platform;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.MenuItem;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import qupath.lib.common.GeneralTools;
import qupath.lib.common.Version;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.extensions.QuPathExtension;

import java.util.List;

/** Project scripts and measurement analysis in QuPath. */
public final class CIAnalysisExtension implements QuPathExtension {
    static final String NAME = "CI Analysis";
    private AnalysisWindow window;
    private boolean installed;

    @Override
    public void installExtension(QuPathGUI qupath) {
        if (installed)
            return;
        installed = true;
        var menu = qupath.getMenu("Extensions>" + NAME, true);
        var menuIcon = new javafx.scene.image.ImageView(new javafx.scene.image.Image(
                CIAnalysisExtension.class.getResourceAsStream("workflow-step.png")));
        menuIcon.setFitWidth(16);
        menuIcon.setFitHeight(16);
        menuIcon.setPreserveRatio(true);
        menu.setGraphic(menuIcon);
        var open = CiUi.item("Open Analysis…");
        open.setOnAction(event -> {
            if (window == null)
                window = new AnalysisWindow(qupath, () -> window = null);
            window.show();
        });
        var interactive = CiUi.item("Interactive Analysis…");
        interactive.setOnAction(event -> InteractiveAnalysisWindow.show(qupath));
        var export = CiUi.item("Export project data…");
        export.setOnAction(event -> ProjectExport.show(qupath, qupath.getStage()));
        var plate = CiUi.item("Plate Analysis…", Icon.view(18));
        plate.setOnAction(event -> ReportWindow.show(ReportEngine.Type.PLATE, qupath));
        var track = CiUi.item("Track Analysis…", Icon.view(18));
        track.setOnAction(event -> ReportWindow.show(ReportEngine.Type.TRACK, qupath));
        menu.getItems().addAll(open, interactive, plate, track, export);
        Thread.ofVirtual().name("ci-analysis-cleanup").start(RunFiles::cleanStale);
        CiGuide.install(qupath, menu);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "Run Python, R, or QuPath Groovy on QuPath measurements and inspect tables, plots, and images with overlays.";
    }

    @Override
    public Version getQuPathVersion() {
        return Version.parse("v0.7.0");
    }

    static final class Icon {
        private static final List<Image> IMAGES = List.of(draw(16), draw(32), draw(48), draw(64));

        static ImageView view(int size) {
            var view = new ImageView(IMAGES.get(1));
            view.setFitWidth(size);
            view.setFitHeight(size);
            view.setPreserveRatio(true);
            return view;
        }

        static void decorate(javafx.scene.control.Dialog<?> dialog) {
            dialog.setOnShowing(event -> {
                if (dialog.getDialogPane().getScene().getWindow() instanceof Stage stage) apply(stage);
            });
        }

        static void apply(Stage stage) {
            stage.getIcons().setAll(IMAGES);
            if (GeneralTools.isWindows())
                stage.addEventHandler(WindowEvent.WINDOW_SHOWN, event -> Platform.runLater(() -> {
                    if (stage.isShowing())
                        WindowsCaptionIcon.apply(stage.getTitle(), IMAGES.get(0), IMAGES.get(1));
                }));
        }

        private static Image draw(int size) {
            var canvas = new Canvas(size, size);
            var graphics = canvas.getGraphicsContext2D();
            graphics.scale(size / 48.0, size / 48.0);
            graphics.setFill(new LinearGradient(0, 0, 48, 48, false, CycleMethod.NO_CYCLE,
                    new Stop(0, Color.web("#237f6a")), new Stop(1, Color.web("#10483f"))));
            graphics.fillRoundRect(0, 0, 48, 48, 12, 12);
            graphics.setFill(Color.web("#c3f7df"));
            graphics.fillRoundRect(8, 11, 32, 26, 6, 6);
            graphics.setStroke(Color.web("#6ab99f"));
            graphics.setLineWidth(1.5);
            graphics.strokeLine(8, 18, 40, 18);
            graphics.strokeLine(18, 12, 18, 37);
            graphics.strokeLine(8, 25, 18, 25);
            graphics.strokeLine(8, 31, 18, 31);
            graphics.setStroke(Color.web("#155548"));
            graphics.setLineWidth(2.7);
            graphics.strokePolyline(new double[]{22, 26, 31, 36}, new double[]{31, 24, 27, 21}, 4);
            var background = new SnapshotParameters();
            background.setFill(Color.TRANSPARENT);
            return canvas.snapshot(background, null);
        }
    }
}
