package qupath.ext.cianalysis;

import com.google.gson.JsonObject;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.prefs.QuPathStyleManager;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class ReportWindow {
    private final Stage stage = new Stage();
    private final QuPathGUI gui;
    private final ReportEngine.Type type;
    private final boolean workflow;
    private final JsonObject previous;
    private final VBox form = new VBox(13);
    private final Label status = hint("");
    private final Label source = hint("");
    private final ProgressBar progress = new ProgressBar();
    private final List<Consumer<JsonObject>> capture = new ArrayList<>();
    private final List<ComboBox<String>> measurements = new ArrayList<>();
    private final TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final TreeSet<String> classes = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Path> archives = new LinkedHashMap<>();
    private Project<BufferedImage> project;
    private List<ProjectImageEntry<BufferedImage>> entries;
    private JsonObject result;
    private final AtomicBoolean cancel = new AtomicBoolean();
    private boolean running;
    private ComboBox<String> classification;
    private int refresh;

    static JsonObject configure(ReportEngine.Type type, QuPathGUI gui, Window owner,
             ImageData<BufferedImage> sample, List<ProjectImageEntry<BufferedImage>> images, JsonObject settings, Path archive) {
        var dialog = new ReportWindow(type, gui, owner, sample, images,
                settings == null ? new JsonObject() : settings, archive);
        dialog.stage.showAndWait();
        return dialog.result;
    }

    static void show(ReportEngine.Type type, QuPathGUI gui) {
        new ReportWindow(type, gui, gui.getStage(), gui.getImageData(), List.of(), null, null).stage.show();
    }

    private ReportWindow(ReportEngine.Type type, QuPathGUI gui, Window owner, ImageData<BufferedImage> sample,
                         List<ProjectImageEntry<BufferedImage>> images, JsonObject settings, Path archive) {
        this.type = type;
        this.gui = gui;
        this.workflow = settings != null;
        this.previous = workflow ? settings : new JsonObject();
        this.entries = List.copyOf(images);
        this.project = gui.getProject();
        stage.initOwner(owner);
        stage.setTitle(workflow ? type.label + " · Workflow settings" : "CI Analysis · " + type.label);
        CIAnalysisExtension.Icon.apply(stage);
        var title = new Label(type.label, CIAnalysisExtension.Icon.view(30));
        title.setGraphicTextGap(9);
        title.getStyleClass().add("analysis-title");
        var header = new HBox(10, title, spacer(), CiGuide.help(type.slug));
        if (archive != null && ArchivedResults.available(archive)) {
            var results = CiUi.button("Results");
            results.setOnAction(e -> ReportExplorer.show(type, gui, stage, archive));
            header.getChildren().add(2, results);
        }
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("analysis-header");
        if (sample != null) collect(sample.getHierarchy(), names, classes);
        if (!entries.isEmpty()) inspect(entries);
        var sourceBox = new VBox(7, source);
        if (!workflow) {
            var choose = CiUi.button(type == ReportEngine.Type.PLATE ? "Choose project images…" : "Match measurements…");
            choose.setOnAction(e -> chooseImages());
            var chooseArchives = CiUi.button("Open results…");
            chooseArchives.setOnAction(e -> chooseResults());
            var clear = CiUi.button("Clear");
            clear.setOnAction(e -> {
                archives.clear();
                entries = List.of();
                refresh++;
                refreshSource();
            });
            sourceBox.getChildren().add(type == ReportEngine.Type.PLATE ? choose : new FlowPane(7, 7, chooseArchives, choose, clear));
        }
        refreshSource();
        form.setPadding(new Insets(14));
        form.getChildren().addAll(sourceBox, field("Report title", input("title", "", type.label)));
        if (type == ReportEngine.Type.PLATE) plate();
        else track();
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        var submit = CiUi.button(workflow ? "Save step" : "Run analysis");
        submit.setId(type.slug + "-submit");
        submit.getStyleClass().add("analysis-primary");
        var close = CiUi.button("Cancel");
        var stop = CiUi.button("Stop");
        stop.visibleProperty().bind(submit.disableProperty());
        stop.managedProperty().bind(stop.visibleProperty());
        stop.setOnAction(e -> { cancel.set(true); status.setText("Stopping…"); });
        close.setOnAction(e -> stage.close());
        submit.setOnAction(e -> {
            try {
                var value = new JsonObject();
                if (previous.has("python")) value.add("python", previous.get("python"));
                capture.forEach(action -> action.accept(value));
                if (value.has("title") && value.get("title").getAsString().isBlank()) value.remove("title");
                ReportEngine.validate(type, value);
                if (workflow) {
                    result = value;
                    stage.close();
                } else {
                    start(value, submit);
                }
            } catch (RuntimeException error) { status.setText(ScriptJob.describe(error)); }
        });
        close.setCancelButton(true);
        var buttons = new HBox(8, status, spacer(), stop, close, submit);
        buttons.setAlignment(Pos.CENTER_RIGHT);
        buttons.getStyleClass().add("analysis-execution");
        progress.setVisible(false);
        progress.managedProperty().bind(progress.visibleProperty());
        progress.setMaxWidth(Double.MAX_VALUE);
        var root = new BorderPane(scroll, header, null, new VBox(progress, buttons), null);
        layout(stage, owner, root, type == ReportEngine.Type.PLATE ? 700 : 640,
                type == ReportEngine.Type.PLATE ? 924 : 736);
        stage.addEventHandler(WindowEvent.WINDOW_HIDDEN, e -> cancel.set(true));
    }

    static void layout(Stage stage, Window owner, BorderPane root, int w, int h) {
        root.getStyleClass().add("ci-analysis");
        var screens = Screen.getScreensForRectangle(owner.getX() + owner.getWidth() / 2,
                owner.getY() + owner.getHeight() / 2, 1, 1);
        var bounds = (screens.isEmpty() ? Screen.getPrimary() : screens.getFirst()).getVisualBounds();
        var scene = new Scene(root, Math.min(w, bounds.getWidth() - 34), Math.min(h, bounds.getHeight() - 75));
        scene.getStylesheets().add(Objects.requireNonNull(ReportWindow.class.getResource("workspace.css")).toExternalForm());
        stage.setScene(scene);
        stage.setMinWidth(Math.min(w, 500));
        stage.setMinHeight(350);
        Runnable theme = () -> root.pseudoClassStateChanged(PseudoClass.getPseudoClass("dark"),
                QuPathStyleManager.getStyleColorScheme() == ColorScheme.DARK);
        var listener = (javafx.beans.InvalidationListener)ignored -> theme.run();
        QuPathStyleManager.selectedStyleProperty().addListener(listener);
        theme.run();
        stage.addEventHandler(WindowEvent.WINDOW_HIDDEN, e -> QuPathStyleManager.selectedStyleProperty().removeListener(listener));
    }

    private void plate() {
        var objects = select("objects", new String[]{"DETECTIONS", "CELLS", "ANNOTATIONS"},
                "Detections (includes cells)", "Cells only", "Annotations");
        classification = feature("classification", "All classes", true);
        var statistic = select("statistic", new String[]{"POSITIVE", "COUNT", "MEAN", "MEDIAN"},
                "Positive percentage", "Object count", "Mean", "Median");
        var value = feature("measurement", "Select or type a measurement", false);
        var threshold = number("threshold", "0.5", "Positive threshold", false);
        value.disableProperty().bind(statistic.valueProperty().isEqualTo("Object count"));
        threshold.disableProperty().bind(value.disableProperty());
        var controls = input("controls", "", "e.g. B02, B03, B04");
        var positive = input("positiveControls", "", "Optional, for Z′");
        var method = select("normalization", new String[]{"STANDARD", "ROBUST"}, "Mean and sample SD", "Median and scaled MAD");
        var direction = select("direction", new String[]{"HIGH", "LOW"}, "Higher response", "Lower response");
        var marker = feature("marker", "Optional measurement", false);
        var size = feature("area", "Optional area feature", false);
        var assigned = feature("countMeasurement", "Optional count", false);
        var fraction = number("maxAreaOutliers", "20", "Maximum area outliers", false);
        var score = number("scoreThreshold", "3", "Z threshold", false);
        var floor = number("minCountZ", "-3", "Minimum count Z", false);
        var min = number("minimum", "1", "Minimum measured objects", true);
        form.getChildren().addAll(
            section("Well response",
                pair(field("Objects", objects), field("Classification", classification)),
                pair(field("Summarize", statistic), field("Positive at or above", threshold)),
                field("Measurement", value),
                hint("The percentage pools finite object measurements within each well. Empty fields remain in the output.")),
            section("Controls and normalization",
                pair(field("Reference wells", controls), field("Positive control wells", positive)),
                pair(field("Reference model", method), field("Review direction", direction)),
                hint("Well names apply within each plate. Use at least two wells per group for Z′. Leave references empty for raw summaries.")),
            section("Quality and review",
                pair(field("Response Z magnitude ≥", score), field("Minimum count Z", floor)),
                pair(field("Minimum measured objects", min), field("Maximum area outliers (%)", fraction)),
                field("Area for outlier detection", size),
                hint("Use the area measure to flag unusually small or large objects. Flagged wells stay in the report.")),
            section("Additional measurements",
                pair(field("Marker · medians and quartiles", marker), field("Assigned objects", assigned)),
                hint("Choose a Cell: … marker to include matching nucleus and cytoplasm medians when available.")));
    }

    private void track() {
        var minimum = number("minFrames", "1", "Minimum observations", true);
        var longest = number("focus", "5", "Longest tracks", true);
        var movie = toggle("movie", "Include Trackastra overlay movies when available", true);
        var shape = toggle("shape", "Include area, circularity, diameters and solidity", false);
        var signal = feature("signal", "Optional intensity or other measurement", false);
        form.getChildren().addAll(
            section("Trajectories",
                pair(field("Minimum observations", minimum), field("Longest tracks to highlight (1–12)", longest)),
                movie, hint("All frames retain their original object counts. Filtered tracks contribute to the movement summaries. A time-calibrated series uses µm/min. Otherwise speed is in µm/frame.")),
            section("Match object measurements",
                shape, field("Signal over time", signal),
                hint(workflow ? "Also connect Measurements from the same Trackastra step for shape or signal. Track IDs and frames are matched separately in each image."
                        : "Choose the same saved project images used by Trackastra for shape or signal analysis.")),
            section("Review and coverage", hint("Track counts, speed, direction, path length, lineages and QC events are included. Add CI Confluence Results for coverage, correlations and consecutive changes.")));
    }

    private static VBox section(String title, Node... nodes) {
        var heading = new Label(title);
        heading.getStyleClass().add("analysis-section-title");
        var box = new VBox(8, heading);
        box.getChildren().addAll(nodes);
        box.getStyleClass().addAll("analysis-pane", "analysis-output-body");
        return box;
    }

    private static Region spacer() {
        var space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        return space;
    }

    private static VBox field(String name, Region editor) {
        var label = new Label(name);
        label.setLabelFor(editor);
        label.setWrapText(true);
        var box = new VBox(4, label, editor);
        editor.setMinWidth(0);
        editor.setMaxWidth(Double.MAX_VALUE);
        box.setMinWidth(0);
        return box;
    }

    private static GridPane pair(Node first, Node last) {
        var row = new GridPane();
        row.setHgap(12);
        for (int i = 0; i < 2; i++) {
            var c = new ColumnConstraints();
            c.setPercentWidth(50);
            row.getColumnConstraints().add(c);
        }
        row.addRow(0, first, last);
        return row;
    }

    private static Label hint(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        label.getStyleClass().add("analysis-muted");
        return label;
    }

    private TextField input(String key, String fallback, String prompt) {
        var text = new TextField(ReportEngine.string(previous, key, fallback));
        text.setPromptText(prompt);
        text.setId(type.slug + "-" + key);
        capture.add(o -> o.addProperty(key, text.getText().strip()));
        return text;
    }

    private ComboBox<String> select(String key, String[] ids, String... options) {
        var select = new ComboBox<String>();
        select.getItems().addAll(options);
        select.setId(type.slug + "-" + key);
        var value = ReportEngine.string(previous, key, ids[0]);
        select.getSelectionModel().select(Math.max(0, List.of(ids).indexOf(value)));
        capture.add(o -> o.addProperty(key, ids[select.getSelectionModel().getSelectedIndex()]));
        return select;
    }

    private TextField number(String key, String fallback, String label, boolean integer) {
        var input = new TextField(previous.has(key) ? previous.get(key).getAsString() : fallback);
        input.setId(type.slug + "-" + key);
        capture.add(o -> {
            try {
                double d = Double.parseDouble(input.getText().strip().replace(',', '.'));
                if (!Double.isFinite(d) || integer && d != Math.rint(d)) throw new NumberFormatException();
                if (integer) o.addProperty(key, Math.toIntExact((long)d));
                else o.addProperty(key, d);
            } catch (NumberFormatException | ArithmeticException e) {
                throw new IllegalArgumentException("Enter a valid " + (integer ? "integer" : "number") + " for " + label + ".");
            }
        });
        return input;
    }

    private CheckBox toggle(String key, String title, boolean fallback) {
        var box = new CheckBox(title);
        box.setWrapText(true);
        box.setId(type.slug + "-" + key);
        box.setSelected(ReportEngine.flag(previous, key, fallback));
        capture.add(o -> o.addProperty(key, box.isSelected()));
        return box;
    }

    private ComboBox<String> feature(String key, String placeholder, boolean isClass) {
        var box = new ComboBox<String>();
        box.setEditable(true);
        box.setId(type.slug + "-" + key);
        box.getItems().setAll(isClass ? classes : names);
        box.setPromptText(placeholder);
        var value = ReportEngine.string(previous, key, "");
        box.setValue(value);
        box.getEditor().setText(value);
        capture.add(o -> o.addProperty(key, box.getEditor().getText().strip()));
        if (!isClass) measurements.add(box);
        return box;
    }

    private static void collect(qupath.lib.objects.hierarchy.PathObjectHierarchy h,
                                java.util.Set<String> names, java.util.Set<String> labels) {
        for (var objects : List.of(h.getDetectionObjects(), h.getAnnotationObjects())) {
            int n = 0;
            for (var obj : objects) {
                if (n++ == 2000) break;
                names.addAll(obj.getMeasurementList().getNames());
                labels.add(Objects.toString(obj.getPathClass(), "Unclassified"));
            }
        }
        names.removeIf(name -> name.startsWith("Tracking: "));
    }

    private void inspect(List<ProjectImageEntry<BufferedImage>> images) {
        int generation = ++refresh;
        Thread.ofVirtual().start(() -> {
            var options = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            var labels = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (var image : images.stream().limit(3).toList()) {
                try { collect(image.readHierarchy(), options, labels); }
                catch (java.io.IOException | RuntimeException ignored) { /* Custom measurement names remain editable. */ }
                if (!options.isEmpty()) break;
            }
            Platform.runLater(() -> {
                if (generation != refresh || !stage.isShowing()) return;
                names.addAll(options);
                classes.addAll(labels);
                for (var box : measurements) addOptions(box, names);
                if (classification != null) addOptions(classification, classes);
            });
        });
    }

    private static void addOptions(ComboBox<String> combo, java.util.Set<String> values) {
        String text = combo.getEditor().getText();
        combo.getItems().setAll(values);
        combo.setValue(text);
        combo.getEditor().setText(text);
    }

    private void refreshSource() {
        if (type == ReportEngine.Type.PLATE)
            source.setText(entries.isEmpty() ? (workflow ? "Connect Measurements from HCS fields. Names can be typed before the first run."
                    : "Choose the measured project images to summarize using saved objects and well metadata.")
                    : entries.size() + " selected fields · plate and replicate are summarized independently");
        else if (workflow) source.setText("Connect the Results output of CI Trackastra. Each image keeps its own track IDs.");
        else source.setText(archives.isEmpty() ? "Open Trackastra analysis.zip files and optionally one CI Confluence results archive."
                : archives.size() + " result archives · " + entries.size() + " images for measurements");
    }

    private void chooseImages() {
        if (gui.getProject() == null) { status.setText("Open a QuPath project first."); return; }
        var active = gui.getProject();
        CiUi.chooseImages(gui, stage, active.getImageList(), project == active ? entries : List.of(),
                type.label, "Select images with saved measurements.").ifPresent(images -> {
            project = active;
            entries = List.copyOf(images);
            refreshSource();
            inspect(entries);
        });
    }

    private void chooseResults() {
        var dialog = new FileChooser();
        dialog.setTitle("Open Trackastra or Confluence results");
        dialog.getExtensionFilters().add(new FileChooser.ExtensionFilter("Analysis archives", "*.zip"));
        var files = dialog.showOpenMultipleDialog(stage);
        if (files == null) return;
        for (var file : files)
            if (!archives.containsValue(file.toPath()))
                archives.put("result_" + (archives.size() + 1), file.toPath());
        refreshSource();
    }

    private void start(JsonObject settings, Button submit) {
        if (running) return;
        if (type == ReportEngine.Type.PLATE && entries.isEmpty())
            throw new IllegalArgumentException("Choose the measured fields first.");
        if (type == ReportEngine.Type.TRACK && archives.isEmpty())
            throw new IllegalArgumentException("Choose the Trackastra results first.");
        if (!entries.isEmpty() && project != gui.getProject())
            throw new IllegalArgumentException("The project changed. Select the inputs again.");
        running = true;
        cancel.set(false);
        progress.setVisible(true);
        progress.setProgress(0);
        form.setDisable(true);
        submit.setDisable(true);
        status.setText("Preparing inputs…");
        var data = entries;
        var files = Map.copyOf(archives);
        Thread.ofVirtual().start(() -> {
            RunFiles run = null;
            try {
                run = RunFiles.create();
                ReportEngine.run(type, project, data, files, settings, run.path(), cancel::get,
                    (value, label) -> Platform.runLater(() -> { progress.setProgress(value); status.setText(label); }));
                var saved = run;
                Platform.runLater(() -> {
                    if (stage.isShowing() && !cancel.get()) {
                        ReportExplorer.show(type, gui, stage, saved.path().resolve("analysis.zip"), saved);
                        status.setText("Report ready");
                    } else saved.close();
                });
            } catch (Exception problem) {
                if (run != null) run.close();
                Platform.runLater(() -> status.setText(cancel.get() ? "Stopped" : ScriptJob.describe(problem)));
            } finally {
                Platform.runLater(() -> {
                    running = false;
                    submit.setDisable(false);
                    form.setDisable(false);
                    progress.setVisible(false);
                });
            }
        });
    }
}
