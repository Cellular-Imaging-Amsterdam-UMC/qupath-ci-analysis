package qupath.ext.cianalysis;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.StringProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.beans.value.ChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.fxmisc.flowless.VirtualizedScrollPane;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.dialogs.Dialogs;
import qupath.lib.gui.prefs.PathPrefs;
import qupath.lib.gui.prefs.QuPathStyleManager;
import qupath.lib.images.ImageData;
import qupath.lib.objects.hierarchy.events.PathObjectHierarchyListener;
import qupath.lib.objects.hierarchy.events.PathObjectSelectionListener;
import qupath.lib.projects.Project;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.prefs.Preferences;
import java.util.concurrent.Executors;

final class AnalysisWindow {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static final String STARTER = AnalysisAssets.text("measurement-summary.py");
    private static final String PYTHON_TEMPLATE = AnalysisAssets.text("new-analysis.py");
    private static final String R_TEMPLATE = AnalysisAssets.text("new-analysis.R");
    private static final String GROOVY_TEMPLATE = AnalysisAssets.text("new-analysis.groovy");
    private static final StringProperty PYTHON = PathPrefs.createPersistentPreference("ciAnalysisPythonExecutable", "");
    private static final StringProperty RSCRIPT = PathPrefs.createPersistentPreference("ciAnalysisRscriptExecutable", "");

    static String preferredExecutable(ScriptLanguage language) {
        return switch (language) {
            case PYTHON -> PYTHON.get();
            case R -> RSCRIPT.get();
            case GROOVY -> "";
        };
    }
    static String workflowExecutable(ScriptLanguage language, com.google.gson.JsonObject settings) {
        if (language.runsInQuPath()) return "";
        var preference = preferredExecutable(language);
        var configured = AnalysisResults.string(settings, language.settingsKey(), preference);
        return language == ScriptLanguage.R && configured.isBlank() ? preference : configured;
    }

    private final QuPathGUI qupath;
    private final boolean workflowMode;
    private final boolean workflowTables;
    private final StringProperty pythonSetting;
    private final StringProperty rSetting;
    private com.google.gson.JsonObject workflowResult;
    private final Stage stage = new Stage();
    private final ScriptEditor editor = new ScriptEditor();
    private final ComboBox<ScriptLanguage> scriptLanguage = new ComboBox<>();
    private final Label scriptName = new Label();
    private final TextField workflowScriptName = new TextField();
    private final Label status = new Label();
    private final Label sourceInfo = new Label();
    private final Label fileName = new Label("No file chosen");
    private final MenuButton scripts = CiUi.menu("Project Scripts");
    private final ComboBox<InputMode> source = new ComboBox<>();
    private final ComboBox<DelimitedText.Separator> separator = new ComboBox<>();
    private final CheckBox annotations = new CheckBox("Annotations");
    private final CheckBox detections = new CheckBox("Detections");
    private final CheckBox selected = new CheckBox("Selected Objects Only");
    private final Button run = CiUi.button("Run");
    private final Button stop = CiUi.button("Stop");
    private final Button batch = CiUi.button("Run on Selected Images…");
    private final VBox inputs = new VBox(7);
    private final Button mcpButton = CiUi.button("Local MCP…");
    private final ReadOnlyStringWrapper mcpStatus = new ReadOnlyStringWrapper();
    private final OutputPane output;
    private final Timeline pollLog;
    private final javafx.animation.PauseTransition refreshCounts = new javafx.animation.PauseTransition(Duration.millis(150));
    private final java.util.concurrent.ExecutorService files = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon(true).name("ci-analysis-files").factory());
    private final ChangeListener<ImageData<BufferedImage>> imageListener = (value, previous, current) -> observeImage(current);
    private final ChangeListener<Project<BufferedImage>> projectListener = (value, before, after) -> {
        closeMcp();
        if (this.mode == RunMode.BATCH && this.job != null)
            this.job.cancel();
        refreshMcp();
        if (hasDraft()) {
            updateScriptName();
            if (!editorMatchesProject())
                message("The draft belongs to another project. Open a script from this project or save the draft here.");
        } else {
            restoreProjectScript();
        }
    };
    private final PathObjectHierarchyListener hierarchyListener = event -> scheduleCounts();
    private final PathObjectSelectionListener selectionListener = (object, previous, all) -> scheduleCounts();
    private final ChangeListener<QuPathStyleManager.StyleOption> styleListener;
    private ImageData<BufferedImage> observedImage;
    private String savedText;
    private Path script;
    private Path editorProject;
    private String draftName;
    private Path measurementFile;
    private int sourceSequence;
    private ScriptJob job;
    private McpSession mcp;
    private AiHelpDialog aiHelp;
    private RunMode mode;
    private boolean closed;
    private boolean loadingLanguage;

    AnalysisWindow(QuPathGUI qupath, Runnable onClosed) {
        this(qupath, onClosed, qupath.getStage(), null, null);
    }

    private AnalysisWindow(QuPathGUI qupath, Runnable onClosed, javafx.stage.Window owner, ImageData<BufferedImage> sample,
                           com.google.gson.JsonObject workflowSettings) {
        this.qupath = qupath;
        workflowMode = workflowSettings != null;
        workflowTables = workflowMode && workflowSettings.has("_resultInputs") && workflowSettings.get("_resultInputs").getAsBoolean();
        pythonSetting = workflowMode ? new javafx.beans.property.SimpleStringProperty(
                AnalysisResults.string(workflowSettings, "python", PYTHON.get())) : PYTHON;
        rSetting = workflowMode ? new javafx.beans.property.SimpleStringProperty(
                workflowExecutable(ScriptLanguage.R, workflowSettings)) : RSCRIPT;
        output = workflowMode ? null : new OutputPane(stage, qupath, files, this::message);
        stage.initOwner(owner);
        stage.setTitle(CIAnalysisExtension.NAME + (workflowMode ? " · Workflow settings" : ""));
        if (workflowMode && owner == qupath.getStage()) stage.initModality(javafx.stage.Modality.WINDOW_MODAL);
        stage.setMinWidth(830);
        stage.setMinHeight(510);
        CIAnalysisExtension.Icon.apply(stage);

        var title = new Label(CIAnalysisExtension.NAME);
        title.getStyleClass().add("analysis-title");
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        mcpButton.setId("analysis-mcp");
        mcpButton.setOnAction(event -> showMcpDialog());
        var header = new HBox(9, CIAnalysisExtension.Icon.view(30), title, spacer,
                mcpButton,
                button("AI Help", "analysis-ai", this::showAiHelp),
                button("Settings", "analysis-settings", () -> AnalysisDialogs.settings(stage, pythonSetting, rSetting)));
        if (!workflowMode) header.getChildren().add(3,
                button("Export…", "analysis-export", () -> ProjectExport.show(qupath, stage)));
        header.getChildren().add(CiGuide.help());
        header.getStyleClass().add("analysis-header");
        header.setAlignment(Pos.CENTER_LEFT);

        var scriptPanel = scriptPane();
        javafx.scene.Node body = scriptPanel;
        if (!workflowMode) {
            var split = new SplitPane(scriptPanel, output);
            split.setDividerPositions(0.48);
            body = split;
        }
        var sourcePane = inputPane();
        var footer = new HBox(8, status, batch, stop, run);
        HBox.setHgrow(status, Priority.ALWAYS);
        footer.setAlignment(Pos.CENTER_RIGHT);
        footer.getStyleClass().add("analysis-execution");
        var root = new BorderPane(body, new VBox(header, sourcePane, new Separator()), null, footer, null);
        root.getStyleClass().add("ci-analysis");
        status.setId("analysis-status");
        status.setMaxWidth(Double.MAX_VALUE);
        status.getStyleClass().add("analysis-status");
        var scene = new Scene(root, 1140, 695);
        scene.getStylesheets().add(Objects.requireNonNull(AnalysisWindow.class.getResource("workspace.css")).toExternalForm());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN), () -> { if (workflowMode) acceptWorkflow(); else saveScript(false); });
        stage.setScene(scene);

        var dark = PseudoClass.getPseudoClass("dark");
        Runnable applyTheme = () -> root.pseudoClassStateChanged(dark, QuPathStyleManager.getStyleColorScheme() == ColorScheme.DARK);
        styleListener = (value, before, after) -> applyTheme.run();
        QuPathStyleManager.selectedStyleProperty().addListener(styleListener);
        applyTheme.run();
        stage.setOnCloseRequest(event -> {
            if (!workflowMode && !canReplaceScript())
                event.consume();
        });
        stage.setOnHidden(event -> {
            dispose();
            onClosed.run();
        });
        refreshCounts.setOnFinished(event -> updateSource());
        if (!workflowMode) {
            qupath.imageDataProperty().addListener(imageListener);
            qupath.projectProperty().addListener(projectListener);
        }
        observeImage(workflowMode ? sample : qupath.getImageData());
        if (workflowMode) {
            annotations.setSelected(workflowSettings.has("annotations") && workflowSettings.get("annotations").getAsBoolean());
            detections.setSelected(!workflowSettings.has("detections") || workflowSettings.get("detections").getAsBoolean());
            var filename = AnalysisResults.string(workflowSettings, "scriptName",
                    workflowSettings.has("script") ? "analysis.py" : "measurement-summary.py");
            workflowScriptName.setText(filename);
            var language = ScriptLanguage.ofFilename(filename).orElse(ScriptLanguage.PYTHON);
            var template = language == ScriptLanguage.PYTHON ? STARTER : template(language);
            loadScript(null, filename, AnalysisResults.string(workflowSettings, "script", template));
            message("One script runs over measurements from all images routed to this step.");
        } else restoreProjectScript();
        editor.textProperty().addListener((value, before, after) -> updateScriptName());

        pollLog = new Timeline(new KeyFrame(Duration.millis(200), event -> flushLog()));
        pollLog.setCycleCount(Timeline.INDEFINITE);
    }

    static com.google.gson.JsonObject workflow(QuPathGUI gui, javafx.stage.Window owner, ImageData<BufferedImage> sample,
                                              com.google.gson.JsonObject previous) {
        var dialog = new AnalysisWindow(gui, () -> {}, owner, sample, previous);
        dialog.stage.showAndWait();
        return dialog.workflowResult;
    }

    private void acceptWorkflow() {
        if ((!workflowTables && !annotations.isSelected() && !detections.isSelected()) || editor.getText().isBlank()) {
            message(workflowTables ? "Enter a script for the connected result tables." : "Choose an object source and enter a script.");
            return;
        }
        var filename = workflowScriptName.getText().strip();
        if (!filename.matches("(?i)[\\p{L}\\p{N}_-][\\p{L}\\p{N} _.-]{0,76}\\.(?:py|r|groovy)")
                || ScriptLanguage.ofFilename(filename).orElse(null) != editor.language()) {
            message("Enter a filename ending in " + editor.language().suffix() + ", without a folder.");
            workflowScriptName.requestFocus();
            return;
        }
        var settings = new com.google.gson.JsonObject();
        settings.addProperty("annotations", annotations.isSelected());
        settings.addProperty("detections", detections.isSelected());
        settings.addProperty("python", pythonSetting.get());
        settings.addProperty("rscript", rSetting.get());
        settings.addProperty("script", editor.getText());
        settings.addProperty("scriptName", filename);
        workflowResult = settings;
        stage.hide();
    }

    void show() {
        if (!stage.isShowing()) {
            stage.show();
            if (!workflowMode) refreshMcp();
        }
        stage.toFront();
    }

    private VBox scriptPane() {
        var label = new Label("Script");
        label.getStyleClass().add("analysis-section-title");
        scriptName.setId("analysis-script-name");
        scriptName.getStyleClass().add("analysis-muted");
        scripts.setId("analysis-project-scripts");
        scripts.setOnShowing(event -> listScripts());
        scriptLanguage.setId("analysis-script-language");
        scriptLanguage.getItems().setAll(ScriptLanguage.values());
        scriptLanguage.setValue(ScriptLanguage.PYTHON);
        scriptLanguage.valueProperty().addListener((value, before, after) -> {
            if (!loadingLanguage && after != null)
                chooseLanguage(after);
        });
        var languageLabel = new Label("Language");
        languageLabel.setLabelFor(scriptLanguage);
        var languageChoice = new HBox(6, languageLabel, scriptLanguage);
        languageChoice.setAlignment(Pos.CENTER_LEFT);
        var tools = new FlowPane(6, 6, scripts, examples(),
                button("New", "analysis-new", () -> { if (canReplaceScript()) newScript(editor.language()); }),
                button("Import…", "analysis-import", this::importScript),
                button("Save", "analysis-script-save", () -> saveScript(false)),
                button("Save As…", "analysis-script-save-as", () -> saveScript(true)), languageChoice);
        if (workflowMode) tools.getChildren().removeIf(node -> "analysis-script-save".equals(node.getId())
                || "analysis-script-save-as".equals(node.getId()));
        var code = new VirtualizedScrollPane<>(editor);
        VBox.setVgrow(code, Priority.ALWAYS);
        var panel = new VBox(8, label, scriptName, tools, code);
        if (workflowMode) {
            var filenameLabel = new Label("Script name");
            filenameLabel.setLabelFor(workflowScriptName);
            workflowScriptName.setId("analysis-workflow-script-name");
            workflowScriptName.setPrefColumnCount(32);
            workflowScriptName.setPromptText("analysis.py");
            var filenameRow = new HBox(8, filenameLabel, workflowScriptName);
            filenameRow.setAlignment(Pos.CENTER_LEFT);
            panel.getChildren().set(1, filenameRow);
        }
        panel.setMinWidth(390);
        panel.getStyleClass().add("analysis-pane");
        return panel;
    }

    private void chooseLanguage(ScriptLanguage language) {
        if (!editor.getText().isBlank()) {
            setLanguage(editor.language());
            if (canReplaceScript())
                newScript(language);
            return;
        }
        setLanguage(language);
        if (workflowMode) {
            var name = workflowScriptName.getText().replaceFirst("(?i)\\.(py|r|groovy)$", "");
            workflowScriptName.setText((name.isBlank() ? "analysis" : name) + language.suffix());
        }
        updateScriptName();
    }

    private void setLanguage(ScriptLanguage language) {
        editor.setLanguage(language);
        loadingLanguage = true;
        try {
            scriptLanguage.setValue(language);
        } finally {
            loadingLanguage = false;
        }
    }

    private void newScript(ScriptLanguage language) {
        var filename = "analysis" + language.suffix();
        loadScript(null, filename, template(language));
        if (workflowMode)
            workflowScriptName.setText(filename);
        message("New " + language + " script. Review the template and its measurements before running.");
    }

    private static String template(ScriptLanguage language) {
        return switch (language) {
            case PYTHON -> PYTHON_TEMPLATE;
            case R -> R_TEMPLATE;
            case GROOVY -> GROOVY_TEMPLATE;
        };
    }

    private MenuButton examples() {
        var menu = CiUi.menu("Start from Example");
        menu.setId("analysis-examples");
        populateExamples(menu);
        scriptLanguage.valueProperty().addListener((value, before, after) -> populateExamples(menu));
        return menu;
    }

    private void populateExamples(MenuButton menu) {
        menu.getItems().clear();
        if (editor.language() == ScriptLanguage.R) {
            addExample(menu, "Measurement summary", "measurement-summary.R", R_TEMPLATE);
            return;
        }
        var language = editor.language();
        var suffix = language.suffix();
        addExample(menu, "Measurement summary", "measurement-summary" + suffix,
                language == ScriptLanguage.PYTHON ? STARTER : GROOVY_TEMPLATE);
        addExample(menu, "Mean intensity by annotation", "annotation-intensity" + suffix);
        addExample(menu, "Counts by classification", "counts-by-class" + suffix);
        addExample(menu, "Two-channel scatter", "channel-scatter" + suffix);
        addExample(menu, "Classification overlays", "class-overlays" + suffix);
    }

    private void addExample(MenuButton menu, String title, String resource) {
        addExample(menu, title, resource, AnalysisAssets.text("examples/" + resource));
    }

    private void addExample(MenuButton menu, String title, String resource, String content) {
        var item = CiUi.item(title);
        item.setOnAction(event -> {
            if (canReplaceScript()) {
                loadScript(null, resource, content);
                if (workflowMode) workflowScriptName.setText(resource);
            }
        });
        menu.getItems().add(item);
    }

    private VBox inputPane() {
        source.setId("analysis-input-mode");
        source.getItems().setAll(InputMode.values());
        source.setValue(InputMode.CURRENT);
        annotations.setId("analysis-annotations");
        detections.setId("analysis-detections");
        selected.setId("analysis-selected-only");
        var current = qupath.getImageData();
        boolean annotationOnly = current != null && !current.getHierarchy().getAnnotationObjects().isEmpty()
                && current.getHierarchy().getDetectionObjects().isEmpty();
        annotations.setSelected(annotationOnly);
        detections.setSelected(!annotationOnly);
        var live = new FlowPane(12, 4, annotations, detections, selected);
        live.setAlignment(Pos.CENTER_LEFT);
        var browse = button("Choose File…", "analysis-choose-file", this::chooseFile);
        fileName.setId("analysis-file-name");
        fileName.setMaxWidth(340);
        separator.setId("analysis-delimiter");
        separator.getItems().setAll(DelimitedText.Separator.values());
        separator.setValue(DelimitedText.Separator.AUTO);
        var file = new FlowPane(7, 4, browse, fileName, new Label("Delimiter"), separator);
        file.setAlignment(Pos.CENTER_LEFT);
        live.visibleProperty().bind(source.valueProperty().isEqualTo(InputMode.CURRENT));
        live.managedProperty().bind(live.visibleProperty());
        file.visibleProperty().bind(source.valueProperty().isEqualTo(InputMode.FILE));
        file.managedProperty().bind(file.visibleProperty());

        run.setId("analysis-run");
        run.getStyleClass().add("analysis-primary");
        run.setOnAction(event -> start());
        batch.setId("analysis-run-batch");
        batch.setOnAction(event -> chooseBatch());
        stop.setId("analysis-stop");
        stop.setDisable(true);
        stop.setOnAction(event -> {
            if (job != null) {
                job.cancel();
                stop.setDisable(true);
                message("Stopping…");
            }
        });
        sourceInfo.setId("analysis-source-info");
        sourceInfo.setWrapText(true);
        sourceInfo.getStyleClass().add("analysis-muted");
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var row = new HBox(8, new Label("Input"), source,
                button("Input Preview…", "analysis-input-preview", () -> AnalysisDialogs.preview(stage, () -> capture(false))),
                spacer);
        if (workflowMode) {
            selected.setVisible(false);
            selected.setManaged(false);
            batch.setVisible(false);
            batch.setManaged(false);
            run.setText("Save step");
            run.setGraphic(null);
            CiUi.decorate(run);
            run.setOnAction(event -> acceptWorkflow());
            stop.setText("Cancel");
            stop.setGraphic(null);
            CiUi.decorate(stop);
            stop.setDisable(false);
            stop.setOnAction(event -> stage.hide());
            row.getChildren().setAll(new Label("Measurements from images routed to this step"));
        }
        row.setAlignment(Pos.CENTER_LEFT);
        inputs.getStyleClass().add("analysis-source");
        inputs.getChildren().setAll(row, live, file, sourceInfo);
        source.valueProperty().addListener((value, before, after) -> updateSource());
        separator.valueProperty().addListener((value, before, after) -> updateSource());
        for (var box : new CheckBox[]{annotations, detections, selected})
            box.selectedProperty().addListener((value, before, after) -> updateSource());
        return inputs;
    }

    private void chooseFile() {
        var chooser = new FileChooser();
        chooser.setTitle("Open Measurement File");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Measurement files", "*.csv", "*.tsv", "*.txt"));
        var file = chooser.showOpenDialog(stage);
        if (file != null) {
            measurementFile = file.toPath();
            fileName.setText(file.getName());
            fileName.setTooltip(new javafx.scene.control.Tooltip(file.getAbsolutePath()));
            updateSource();
        }
    }

    private void observeImage(ImageData<BufferedImage> image) {
        if (observedImage != null) {
            observedImage.getHierarchy().removeListener(hierarchyListener);
            observedImage.getHierarchy().getSelectionModel().removePathObjectSelectionListener(selectionListener);
        }
        observedImage = image;
        if (image != null) {
            image.getHierarchy().addListener(hierarchyListener);
            image.getHierarchy().getSelectionModel().addPathObjectSelectionListener(selectionListener);
        }
        updateSource();
    }

    private void scheduleCounts() {
        if (Platform.isFxApplicationThread()) {
            if (!closed && source.getValue() == InputMode.CURRENT)
                refreshCounts.playFromStart();
        } else {
            Platform.runLater(this::scheduleCounts);
        }
    }

    private void updateSource() {
        int sequence = ++sourceSequence;
        if (source.getValue() == InputMode.CURRENT) {
            var image = workflowMode ? observedImage : qupath.getImageData();
            if (image == null) {
                sourceInfo.setText(workflowMode ? "No example image available." : "Open a QuPath image, or choose Measurement File.");
                return;
            }
            var hierarchy = image.getHierarchy();
            var selection = hierarchy.getSelectionModel().getSelectedObjects();
            long a = selected.isSelected() ? selection.stream().filter(object -> object.isAnnotation()).count()
                    : annotations.isSelected() ? hierarchy.getAnnotationObjects().size() : 0;
            long d = selected.isSelected() ? selection.stream().filter(object -> object.isDetection()).count()
                    : detections.isSelected() ? hierarchy.getDetectionObjects().size() : 0;
            sourceInfo.setText((workflowMode ? "Example image · " : "") + qupath.getDisplayedImageName(image)
                    + (annotations.isSelected() ? " · " + a + (a == 1 ? " annotation" : " annotations") : "")
                    + (detections.isSelected() ? " · " + d + (d == 1 ? " detection" : " detections") : ""));
        } else if (measurementFile == null) {
            sourceInfo.setText("Choose a CSV, TSV, or QuPath TXT measurement file.");
        } else {
            var path = measurementFile;
            var delimiter = separator.getValue();
            sourceInfo.setText("Reading columns…");
            files.execute(() -> {
                String detail;
                try {
                    var preview = DelimitedText.inspect(path, delimiter);
                    var columns = preview.columns();
                    detail = preview.separator() + " · " + columns.size() + " columns · "
                            + String.join(", ", columns.subList(0, Math.min(5, columns.size())))
                            + (columns.size() > 5 ? ", …" : "");
                } catch (IOException | RuntimeException error) {
                    detail = ScriptJob.describe(error);
                }
                String label = detail;
                Platform.runLater(() -> {
                    if (!closed && sequence == sourceSequence)
                        sourceInfo.setText(label);
                });
            });
        }
    }

    private AnalysisInput capture(boolean watch) throws IOException {
        if (source.getValue() == InputMode.FILE) {
            if (measurementFile == null)
                throw new IOException("Choose a measurement file first.");
            return AnalysisInput.fromFile(measurementFile, separator.getValue(), qupath.getProject());
        }
        return AnalysisInput.fromViewer(qupath, annotations.isSelected(), detections.isSelected(), selected.isSelected(), watch);
    }

    private void start() {
        try {
            requireEditorProject();
            startScript(editor.getText(), scriptLabel(), editor.language(), null, (state, results, messages) -> {});
        } catch (IOException | RuntimeException error) {
            message(ScriptJob.describe(error));
        }
    }

    private void startScript(String code, String name, ScriptLanguage language, McpSession.Inputs selection, RunCompletion completion) throws IOException {
        requireReady(code);
        var runtime = runtime(language);
        var input = selection == null ? capture(true) : captureMcpInput(selection, true);
        launch(name + " · " + input.label, selection == null ? RunMode.SINGLE : RunMode.MCP,
                current -> current.run(runtime, code, input), completion);
    }

    private void chooseBatch() {
        var project = qupath.getProject();
        if (project == null || project.getImageList().isEmpty()) {
            message("Open a project with images first.");
            return;
        }
        AnalysisDialogs.batch(qupath, stage, project.getImageList(), annotations.isSelected(), detections.isSelected(),
                (images, useAnnotations, useDetections) -> {
                    try {
                        if (project != qupath.getProject())
                            throw new IOException("The active project changed. Choose its images again.");
                        requireEditorProject();
                        var code = editor.getText();
                        requireReady(code);
                        var runtime = runtime(editor.language());
                        launch(scriptLabel() + " · " + images.size() + " project images", RunMode.BATCH,
                                current -> BatchAnalysis.run(current, runtime, code, project,
                                        images, useAnnotations, useDetections),
                                (state, results, messages) -> {});
                    } catch (IOException | RuntimeException error) {
                        message(ScriptJob.describe(error));
                    }
                });
    }

    private void requireReady(String code) throws IOException {
        if (job != null)
            throw new IOException("A script is already running.");
        if (code.isBlank())
            throw new IOException("The script is empty.");
    }

    private void requireEditorProject() throws IOException {
        if (!editorMatchesProject())
            throw new IOException("Open or save a script for the current project before running.");
    }

    private void updateRunButtons() {
        if (workflowMode)
            return;
        boolean disabled = job != null || editor.getText().isBlank() || !editorMatchesProject();
        run.setDisable(disabled);
        batch.setDisable(disabled);
    }

    private void launch(String title, RunMode mode, JobAction action, RunCompletion completion) {
        var current = new ScriptJob();
        job = current;
        this.mode = mode;
        if (mcp != null)
            mcp.clearResults();
        updateRunButtons();
        stop.setDisable(false);
        var label = title + " · " + LocalTime.now().format(TIME);
        output.begin(label);
        message("Running…");
        pollLog.playFromStart();
        Thread.ofVirtual().name("ci-analysis-script").start(() -> {
            AnalysisResults result = null;
            Throwable failure = null;
            try {
                result = action.run(current);
            } catch (IOException | InterruptedException | RuntimeException error) {
                failure = error;
            }
            var latest = result;
            var error = failure;
            Platform.runLater(() -> finish(current, latest, error, label, completion));
        });
    }

    private void flushLog() {
        if (job != null)
            output.log(job.updatedLog());
    }

    private void finish(ScriptJob current, AnalysisResults result, Throwable error, String label, RunCompletion completion) {
        if (closed) {
            if (result != null)
                Thread.ofVirtual().start(result::close);
            return;
        }
        String state;
        if (current.isCancelled()) {
            current.append("\nRun stopped.\n");
            message("Run stopped.");
            if (result != null)
                files.execute(result::close);
            result = null;
            state = "stopped";
        } else if (error != null) {
            current.append("\n" + ScriptJob.describe(error) + "\n");
            message("Run failed. See Text for details.");
            state = "failed";
        } else {
            output.complete(result, label);
            message(result.exitCode() == 0 ? "Finished."
                    : mode == RunMode.BATCH ? "Finished with errors. See Batch status and Text."
                    : result.provenance().language() + " exited with an error. See Text for details.");
            state = result.exitCode() == 0 ? "finished" : "failed";
        }
        flushLog();
        pollLog.stop();
        job = null;
        mode = null;
        completion.finished(state, result, current.logText());
        updateRunButtons();
        stop.setDisable(true);
    }

    private void listScripts() {
        scripts.getItems().clear();
        var directory = scriptDirectory();
        if (directory == null || !Files.isDirectory(directory)) {
            emptyScripts();
            return;
        }
        try (var paths = Files.list(directory)) {
            for (var path : paths.filter(AnalysisWindow::isScriptFile).sorted(Comparator.comparing(
                    item -> item.getFileName().toString().toLowerCase(Locale.ROOT))).toList()) {
                var item = CiUi.item(path.getFileName().toString());
                item.setOnAction(event -> {
                    if (canReplaceScript())
                        readScript(path, path);
                });
                scripts.getItems().add(item);
            }
        } catch (IOException error) {
            message("Could not list project scripts. " + ScriptJob.describe(error));
        }
        if (scripts.getItems().isEmpty())
            emptyScripts();
    }

    private void emptyScripts() {
        var item = CiUi.item("No project scripts");
        item.setDisable(true);
        scripts.getItems().add(item);
    }

    private static boolean isScriptFile(Path file) {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && ScriptLanguage.ofFilename(file.getFileName().toString()).isPresent();
    }

    private void importScript() {
        if (!canReplaceScript())
            return;
        var chooser = scriptChooser("Import Analysis Script");
        var file = chooser.showOpenDialog(stage);
        if (file != null) {
            var path = file.toPath().toAbsolutePath().normalize();
            boolean inProject = Objects.equals(scriptDirectory(), path.getParent()) && isScriptFile(path);
            readScript(path, inProject ? path : null);
        }
    }

    private void readScript(Path path, Path saved) {
        try {
            if (Files.size(path) > 2 * 1024 * 1024)
                throw new IOException("Scripts in the editor can be up to 2 MiB.");
            var filename = path.getFileName().toString();
            if (ScriptLanguage.ofFilename(filename).isEmpty())
                throw new IOException("Choose a .py, .R, or .groovy script.");
            loadScript(saved, filename, readUtf8Script(path));
            if (workflowMode) workflowScriptName.setText(path.getFileName().toString());
            if (saved == null) {
                savedText = null;
                updateScriptName();
            } else if (!workflowMode)
                rememberProjectScript(saved);
            message("Opened " + path.getFileName() + ".");
        } catch (IOException | RuntimeException error) {
            message("Could not open the script. " + ScriptJob.describe(error));
        }
    }

    private boolean saveScript(boolean choose) {
        var directory = scriptDirectory();
        if (directory == null) {
            message("Open a local QuPath project before saving a script.");
            return false;
        }
        try {
            Files.createDirectories(directory);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("The project script folder must be a regular directory.");
            Path target = script;
            if (choose || target == null || !directory.equals(target.getParent())) {
                var chooser = scriptChooser("Save Project Analysis Script");
                chooser.setSelectedExtensionFilter(chooser.getExtensionFilters().get(editor.language().ordinal() + 1));
                chooser.setInitialDirectory(directory.toFile());
                chooser.setInitialFileName(script == null ? "analysis" + editor.language().suffix() : script.getFileName().toString());
                var file = chooser.showSaveDialog(stage);
                if (file == null)
                    return false;
                target = file.toPath().toAbsolutePath().normalize();
                if (!directory.equals(target.getParent()))
                    throw new IOException("Save the script in the current project's pythonscripts folder.");
                if (ScriptLanguage.ofFilename(target.getFileName().toString()).orElse(null) != editor.language())
                    throw new IOException("Choose a filename ending in " + editor.language().suffix() + ".");
            }
            if (Files.isSymbolicLink(target))
                throw new IOException("Choose a regular script file.");
            if (!choose && target.equals(script) && Files.exists(target)
                    && !Objects.equals(savedText, readUtf8Script(target)))
                throw new IOException("This script changed on disk. Reopen it or use Save As… to keep your edits.");
            var content = editor.getText();
            OutputPane.writeAtomically(target, temporary -> Files.writeString(temporary, content, StandardCharsets.UTF_8));
            script = target;
            editorProject = projectPath();
            savedText = content;
            updateScriptName();
            rememberProjectScript(target);
            message("Saved " + target.getFileName() + ".");
            return true;
        } catch (IOException | RuntimeException error) {
            message("Could not save the script. " + ScriptJob.describe(error));
            return false;
        }
    }

    Path scriptDirectory() {
        var path = projectPath();
        if (path == null)
            return null;
        var parent = Files.isDirectory(path) ? path : path.getParent();
        return parent == null ? null : parent.resolve("pythonscripts");
    }

    private Path projectPath() {
        var project = qupath.getProject();
        var path = project == null ? null : project.getPath();
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    private boolean editorMatchesProject() {
        return Objects.equals(editorProject, projectPath());
    }

    private Preferences scriptPreferences() {
        return PathPrefs.getUserPreferences().node("ciAnalysisProjectScripts");
    }

    private static String scriptPreferenceKey(Path project) {
        return UUID.nameUUIDFromBytes(project.toUri().toString().getBytes(StandardCharsets.UTF_8)).toString();
    }

    private void rememberProjectScript(Path saved) {
        var project = projectPath();
        if (project != null)
            scriptPreferences().put(scriptPreferenceKey(project), saved.getFileName().toString());
    }

    private void restoreProjectScript() {
        loadScript(null, null, "");
        var directory = scriptDirectory();
        var project = projectPath();
        var filename = directory == null ? "" : scriptPreferences().get(scriptPreferenceKey(project), "");
        if (filename.isEmpty()) {
            message("Choose a project script, import a file, or start a new script.");
        } else {
            var path = directory.resolve(filename).normalize();
            if (directory.equals(path.getParent()) && filename.equals(path.getFileName().toString()) && isScriptFile(path))
                readScript(path, path);
            else
                message("The last project script is unavailable: " + filename + ". Choose a script to continue.");
        }
    }

    private static FileChooser scriptChooser(String title) {
        var chooser = new FileChooser();
        chooser.setTitle(title);
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Analysis scripts", "*.py", "*.PY", "*.R", "*.r", "*.groovy", "*.GROOVY"),
                new FileChooser.ExtensionFilter("Python scripts", "*.py", "*.PY"),
                new FileChooser.ExtensionFilter("R scripts", "*.R", "*.r"),
                new FileChooser.ExtensionFilter("QuPath Groovy scripts", "*.groovy", "*.GROOVY"));
        return chooser;
    }

    private void loadScript(Path path, String name, String content) {
        script = path == null ? null : path.toAbsolutePath().normalize();
        editorProject = projectPath();
        draftName = name;
        savedText = content;
        setLanguage(name == null ? ScriptLanguage.PYTHON : ScriptLanguage.ofFilename(name).orElse(ScriptLanguage.PYTHON));
        editor.load(content);
        updateScriptName();
    }

    static String readUtf8Script(Path path) throws IOException {
        var content = Files.readString(path, StandardCharsets.UTF_8);
        return content.startsWith("\ufeff") ? content.substring(1) : content;
    }

    private boolean canReplaceScript() {
        if (!hasDraft())
            return true;
        var save = new ButtonType("Save", ButtonBar.ButtonData.YES);
        var discard = new ButtonType("Discard", ButtonBar.ButtonData.NO);
        var alert = new Alert(Alert.AlertType.CONFIRMATION, "Save changes to the current script?", save, discard, ButtonType.CANCEL);
        alert.initOwner(stage);
        alert.setTitle("Unsaved Analysis Script");
        return alert.showAndWait().filter(choice -> choice == discard || (choice == save && saveScript(false))).isPresent();
    }

    private boolean hasDraft() {
        return !Objects.equals(savedText, editor.getText());
    }

    private String scriptLabel() {
        String label = script != null ? script.getFileName().toString() : draftName;
        if (label == null)
            label = editor.getText().isBlank() ? "No script selected" : "Untitled" + editor.language().suffix();
        return hasDraft() ? label + " (draft)" : label;
    }

    private void updateScriptName() {
        scriptName.setText(scriptLabel());
        updateRunButtons();
    }

    private void message(String text) {
        status.setText(text);
    }

    McpSession currentMcp() {
        return mcp != null && mcp.bridge().active() ? mcp : null;
    }

    private void showAiHelp() {
        if (aiHelp == null)
            aiHelp = new AiHelpDialog(stage, this, files, () -> capture(false), () -> aiHelp = null);
        aiHelp.show();
    }

    QuPathGUI qupath() { return qupath; }

    void showMcpDialog() {
        try {
            AnalysisMcp.show(qupath);
        } catch (IOException e) {
            Dialogs.showErrorMessage("Local MCP", e.getMessage());
        }
    }


    Path pythonInterpreter() throws IOException {
        return runtime(ScriptLanguage.PYTHON).executable();
    }

    private ScriptLanguage.Runtime runtime(ScriptLanguage language) throws IOException {
        return language.runtime(switch (language) {
            case PYTHON -> pythonSetting.get();
            case R -> rSetting.get();
            case GROOVY -> "";
        });
    }

    ReadOnlyStringProperty mcpStatusProperty() {
        return mcpStatus.getReadOnlyProperty();
    }

    private void closeMcp() {
        if (mcp != null) {
            mcpStatus.unbind();
            mcp.close();
            mcp = null;
            if (mode == RunMode.MCP && job != null)
                job.cancel();
            mcpEvent("Local MCP session ended");
        }
    }

    private void refreshMcp() {
        if (closed || !stage.isShowing())
            return;
        var directory = scriptDirectory();
        if (directory == null) {
            mcpStatus.set("Open a local QuPath project to start Local MCP.");
        } else if (mcp == null) {
            try {
                mcp = new McpSession(this, directory);
                mcpStatus.bind(AnalysisMcp.statusProperty());
                mcpEvent("Local MCP started for " + mcp.projectName());
            } catch (IOException | RuntimeException error) {
                var detail = "Local MCP could not start. " + ScriptJob.describe(error);
                mcpStatus.set(detail);
                mcpEvent(detail);
            }
        }
        mcpButton.setText(mcp == null ? "Local MCP…" : "Local MCP · On");

    }

    void mcpEvent(String message) { AnalysisMcp.log(message); }

    AnalysisInput captureMcpInput(McpSession.Inputs selection, boolean watch) throws IOException {
        var sources = selection.sources();
        if (sources.contains("file") || (sources.isEmpty() && source.getValue() == InputMode.FILE)) {
            if (measurementFile == null)
                throw new IOException("Choose a measurement file in CI Analysis first.");
            return AnalysisInput.fromFile(measurementFile, separator.getValue(), qupath.getProject());
        }
        return AnalysisInput.fromViewer(qupath,
                sources.isEmpty() ? annotations.isSelected() : sources.contains("annotations"),
                sources.isEmpty() ? detections.isSelected() : sources.contains("detections"),
                selection.selectedOnly() == null ? selected.isSelected() : selection.selectedOnly(), watch);
    }

    void startMcpRun(String code, Path target, McpSession.Inputs selection, RunCompletion completion) throws IOException {
        var name = target.getFileName().toString();
        startScript(code, name + " (MCP)", ScriptLanguage.ofFilename(name).orElseThrow(), selection, completion);
        if (!hasDraft()) {
            loadScript(target, name, code);
            rememberProjectScript(target);
        }
    }

    void verifyMcpWrite(Path target) {
        if (target.equals(script) && !Objects.equals(savedText, editor.getText()))
            throw new IllegalStateException("Save or discard the current draft before applying changes to this script.");
    }

    void mcpScriptWritten(Path target, String code) {
        if (target.equals(script))
            loadScript(target, target.getFileName().toString(), code);
        message("Saved " + target.getFileName() + ".");
    }

    @FunctionalInterface
    interface RunCompletion {
        void finished(String status, AnalysisResults results, String messages);
    }

    @FunctionalInterface
    private interface JobAction {
        AnalysisResults run(ScriptJob job) throws IOException, InterruptedException;
    }

    private enum RunMode { SINGLE, MCP, BATCH }

    private void dispose() {
        closed = true;
        if (aiHelp != null)
            aiHelp.close();
        closeMcp();

        pollLog.stop();
        refreshCounts.stop();
        editor.dispose();
        qupath.imageDataProperty().removeListener(imageListener);
        qupath.projectProperty().removeListener(projectListener);
        QuPathStyleManager.selectedStyleProperty().removeListener(styleListener);
        if (observedImage != null) {
            observedImage.getHierarchy().removeListener(hierarchyListener);
            observedImage.getHierarchy().getSelectionModel().removePathObjectSelectionListener(selectionListener);
        }
        if (job != null)
            job.cancel();
        if (output != null) output.clear();
        files.shutdown();
    }

    private static Button button(String label, String id, Runnable action) {
        var button = CiUi.button(label);
        button.setId(id);
        button.setOnAction(event -> action.run());
        return button;
    }

    private enum InputMode {
        CURRENT("Current Image"), FILE("Measurement File");

        private final String label;

        InputMode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }
}
