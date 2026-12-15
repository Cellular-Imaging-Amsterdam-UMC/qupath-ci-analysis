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

final class ScriptResultsDialog {
    static void show(QuPathGUI gui, Window owner, Path archive) {
        var stage = new Stage();
        stage.initOwner(owner);
        stage.setTitle("Script Results");
        stage.setMinWidth(540);
        stage.setMinHeight(390);
        CIAnalysisExtension.Icon.apply(stage);

        var executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon(true)
                .name("ci-analysis-archived-results").factory());
        var status = new Label("Loading the script results…");
        status.setWrapText(true);
        status.getStyleClass().add("analysis-status");
        var pane = new OutputPane(stage, gui, executor, status::setText);
        pane.setDisable(true);
        var label = new Label("Script Results", CIAnalysisExtension.Icon.view(29));
        label.getStyleClass().add("analysis-title");
        var close = CiUi.button("Close");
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
                    pane.setDisable(false);
                    pane.log(loaded.text());
                    pane.complete(loaded.results(), AnalysisResults.string(
                            loaded.results().provenance().request(), "input_label", "Workflow analysis").replace("Workflow · 0 images", "Workflow · Connected results"));
                    status.setText("Ready");
                });
            } catch (Exception error) {
                Platform.runLater(() -> {
                    if (stage.isShowing()) status.setText("Could not open the script results: " + ScriptJob.describe(error));
                });
            }
        });
    }

    private ScriptResultsDialog() {}
}
