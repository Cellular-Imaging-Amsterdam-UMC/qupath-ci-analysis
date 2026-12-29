package qupath.ext.cianalysis;

import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.prefs.QuPathStyleManager;

import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.Executors;

final class WorkflowResultsDialog {
    // Older workflow versions do not pass the originating step. The stored request
    // also identifies a previous result when a step ID was reused in a later graph.
    static String title(com.google.gson.JsonObject request, String stepName) {
        if (request.has("charts")) return "Interactive Analysis · Results";
        if (request.has("tracking")) return "CI Trackastra · Results";
        if (request.has("comparison_steps")) return "Compare Segmentations · Results";
        if (request.has("report_type")) {
            for (var type : ReportEngine.Type.values())
                if (type.name().equalsIgnoreCase(AnalysisResults.string(request, "report_type", "")))
                    return type.label + " · Results";
        }
        return stepName == null ? "Script Results" : stepName + " · Results";
    }

    static void show(QuPathGUI gui, Window owner, Path archive, String stepName) {
        var stage = new Stage();
        stage.initOwner(owner);
        stage.setTitle(stepName == null ? "Results" : stepName + " · Results");
        stage.setMinWidth(540);
        stage.setMinHeight(390);
        CIAnalysisExtension.Icon.apply(stage);

        var executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon(true)
                .name("ci-analysis-archived-results").factory());
        var status = new Label("Loading results…");
        status.setWrapText(true);
        status.getStyleClass().add("analysis-status");
        var pane = new OutputPane(stage, gui, executor, status::setText, true);
        pane.begin("Opening saved run…");
        pane.setDisable(true);
        var label = new Label(null, CIAnalysisExtension.Icon.view(29));
        label.textProperty().bind(stage.titleProperty());
        label.getStyleClass().add("analysis-title");
        var close = CiUi.button("Close");
        close.setCancelButton(true);
        close.setOnAction(event -> stage.hide());
        HBox.setHgrow(status, Priority.ALWAYS);
        var footer = new HBox(9, status, close);
        footer.getStyleClass().add("analysis-execution");
        footer.setAlignment(Pos.CENTER_RIGHT);
        var header = new VBox(8, label);
        header.getStyleClass().add("analysis-header");
        var root = new BorderPane(pane, header, null, footer, null);
        root.getStyleClass().add("ci-analysis");
        var scene = new Scene(root, 880, 625);
        scene.getStylesheets().add(Objects.requireNonNull(AnalysisWindow.class.getResource("workspace.css")).toExternalForm());
        stage.setScene(scene);
        var dark = PseudoClass.getPseudoClass("dark");
        Runnable theme = () -> root.pseudoClassStateChanged(dark, QuPathStyleManager.getStyleColorScheme() == ColorScheme.DARK);
        var styleListener = (javafx.beans.InvalidationListener)obs -> theme.run();
        QuPathStyleManager.selectedStyleProperty().addListener(styleListener);
        theme.run();
        stage.setOnHidden(event -> {
            QuPathStyleManager.selectedStyleProperty().removeListener(styleListener);
            pane.clear();
            executor.shutdown();
        });
        stage.show();

        executor.execute(() -> {
            try {
                var loaded = ArchivedResults.load(archive);
                Platform.runLater(() -> {
                    if (!stage.isShowing()) {
                        Thread.ofVirtual().start(loaded.results()::close);
                        return;
                    }
                    var request = loaded.results().provenance().request();
                    stage.setTitle(title(request, stepName));
                    pane.setDisable(false);
                    pane.log(loaded.text());
                    String context = AnalysisResults.string(request, "input_label", "Saved run")
                            .replace("Workflow · 0 images", "Workflow · Connected results");
                    if (stage.getTitle().equalsIgnoreCase(context + " · Results")) {
                        int count = loaded.results().items().size();
                        context = count == 1 ? "1 saved output" : count + " saved outputs";
                    }
                    pane.complete(loaded.results(), context);
                    status.setText("Ready");
                });
            } catch (Exception error) {
                Platform.runLater(() -> {
                    if (stage.isShowing()) status.setText("Could not open results: " + ScriptJob.describe(error));
                });
            }
        });
    }

    private WorkflowResultsDialog() {}
}
