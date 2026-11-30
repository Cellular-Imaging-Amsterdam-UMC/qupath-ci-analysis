package qupath.ext.cianalysis;

import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.ColorScheme;
import javafx.application.Platform;
import javafx.beans.property.StringProperty;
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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

final class AnalysisWindow {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT);
    private static final String STARTER = AnalysisAssets.text("measurement-summary.py");
    private static final StringProperty PYTHON = PathPrefs.createPersistentPreference("ciAnalysisPythonExecutable", "");
    private final QuPathGUI qupath;
    private final Stage stage = new Stage();
    private final PythonEditor editor = new PythonEditor();
    private final Label scriptName = new Label();
    private final Label status = new Label();
    private final Label sourceInfo = new Label();
    private final Label fileName = new Label("No file chosen");
    private final MenuButton scripts = new MenuButton("Project Scripts");
    private final ComboBox<InputMode> source = new ComboBox<>();
    private final ComboBox<DelimitedText.Separator> separator = new ComboBox<>();
    private final CheckBox annotations = new CheckBox("Annotations");
    private final CheckBox detections = new CheckBox("Detections");
    private final CheckBox selected = new CheckBox("Selected Objects Only");
    private final Button run = new Button("Run");
    private final Button stop = new Button("Stop");
    private final VBox inputs = new VBox(7);
    private final Label mcpNotice = new Label();
    private final HBox mcpBanner = new HBox(9);
    private final Button mcpButton = new Button("Local MCP…");
    private final OutputPane output;
    private final Timeline pollLog;
    private final javafx.animation.PauseTransition refreshCounts = new javafx.animation.PauseTransition(Duration.millis(150));
    private final java.util.concurrent.ExecutorService files = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon(true).name("ci-analysis-files").factory());
    private final ChangeListener<ImageData<BufferedImage>> imageListener = (value, previous, current) -> observeImage(current);
    private final ChangeListener<Project<BufferedImage>> projectListener = (value, before, after) -> {
        disableMcp();
        updateScriptName();
    };
    private final PathObjectHierarchyListener hierarchyListener = event -> scheduleCounts();
    private final PathObjectSelectionListener selectionListener = (object, previous, all) -> scheduleCounts();
    private final ChangeListener<QuPathStyleManager.StyleOption> styleListener;
    private ImageData<BufferedImage> observedImage;
    private String savedText;
    private Path script;
    private Path measurementFile;
    private int sourceSequence;
    private PythonJob job;
    private McpSession mcp;
    private boolean closed;

    AnalysisWindow(QuPathGUI qupath, Runnable onClosed) {
        this.qupath = qupath;
        output = new OutputPane(stage, qupath, files, this::message);
        stage.initOwner(qupath.getStage());
        stage.setTitle(CIAnalysisExtension.NAME);
        stage.setMinWidth(830);
        stage.setMinHeight(510);
        CIAnalysisExtension.Icon.apply(stage);

        var title = new Label(CIAnalysisExtension.NAME);
        title.getStyleClass().add("analysis-title");
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        mcpButton.setId("analysis-mcp");
        mcpButton.setOnAction(event -> McpDialogs.setup(stage, this));
        var header = new HBox(9, CIAnalysisExtension.Icon.view(30), title, spacer,
                mcpButton,
                button("AI Help", "analysis-ai", () -> AnalysisDialogs.aiHelp(stage, files, () -> capture(false), this::message)),
                button("Settings", "analysis-settings", () -> AnalysisDialogs.settings(stage, PYTHON)));
        header.getStyleClass().add("analysis-header");
        header.setAlignment(Pos.CENTER_LEFT);

        var body = new SplitPane(scriptPane(), output);
        body.setDividerPositions(0.48);
        mcpNotice.setWrapText(true);
        HBox.setHgrow(mcpNotice, Priority.ALWAYS);
        var review = button("Review MCP Request…", "analysis-mcp-review", () -> McpDialogs.review(stage, this, mcp));
        review.setMinWidth(Region.USE_PREF_SIZE);
        mcpBanner.getChildren().setAll(mcpNotice, review);
        mcpBanner.setAlignment(Pos.CENTER_LEFT);
        mcpBanner.getStyleClass().add("analysis-mcp-banner");
        mcpBanner.managedProperty().bind(mcpBanner.visibleProperty());
        updateMcpControls();
        var root = new BorderPane(body, new VBox(header, mcpBanner, inputPane(), new Separator()), null, status, null);
        root.getStyleClass().add("ci-analysis");
        status.setId("analysis-status");
        status.setMaxWidth(Double.MAX_VALUE);
        status.getStyleClass().add("analysis-status");
        var scene = new Scene(root, 1140, 695);
        scene.getStylesheets().add(Objects.requireNonNull(AnalysisWindow.class.getResource("workspace.css")).toExternalForm());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN), () -> saveScript(false));
        stage.setScene(scene);

        var dark = PseudoClass.getPseudoClass("dark");
        Runnable applyTheme = () -> root.pseudoClassStateChanged(dark, QuPathStyleManager.getStyleColorScheme() == ColorScheme.DARK);
        styleListener = (value, before, after) -> applyTheme.run();
        QuPathStyleManager.selectedStyleProperty().addListener(styleListener);
        applyTheme.run();
        stage.setOnCloseRequest(event -> {
            if (!canReplaceScript())
                event.consume();
        });
        stage.setOnHidden(event -> {
            dispose();
            onClosed.run();
        });
        refreshCounts.setOnFinished(event -> updateSource());
        qupath.imageDataProperty().addListener(imageListener);
        qupath.projectProperty().addListener(projectListener);
        observeImage(qupath.getImageData());
        loadScript(null, STARTER);
        editor.textProperty().addListener((value, before, after) -> updateScriptName());

        pollLog = new Timeline(new KeyFrame(Duration.millis(200), event -> flushLog()));
        pollLog.setCycleCount(Timeline.INDEFINITE);
        message("Ready");
    }

    void show() {
        stage.show();
        stage.toFront();
    }

    private VBox scriptPane() {
        var label = new Label("Script");
        label.getStyleClass().add("analysis-section-title");
        scriptName.setId("analysis-script-name");
        scriptName.getStyleClass().add("analysis-muted");
        scripts.setId("analysis-project-scripts");
        scripts.setOnShowing(event -> listScripts());
        var tools = new FlowPane(6, 6, scripts,
                button("New", "analysis-new", () -> { if (canReplaceScript()) loadScript(null, STARTER); }),
                button("Import…", "analysis-import", this::importScript),
                button("Save", "analysis-script-save", () -> saveScript(false)),
                button("Save As…", "analysis-script-save-as", () -> saveScript(true)));
        var code = new VirtualizedScrollPane<>(editor);
        VBox.setVgrow(code, Priority.ALWAYS);
        var panel = new VBox(8, label, scriptName, tools, code);
        panel.setMinWidth(390);
        panel.getStyleClass().add("analysis-pane");
        return panel;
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
        var row = new HBox(8, new Label("Input"), source, spacer, run, stop);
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
            var image = qupath.getImageData();
            if (image == null) {
                sourceInfo.setText("Open a QuPath image, or choose Measurement File.");
                return;
            }
            var hierarchy = image.getHierarchy();
            var selection = hierarchy.getSelectionModel().getSelectedObjects();
            long a = selected.isSelected() ? selection.stream().filter(object -> object.isAnnotation()).count()
                    : annotations.isSelected() ? hierarchy.getAnnotationObjects().size() : 0;
            long d = selected.isSelected() ? selection.stream().filter(object -> object.isDetection()).count()
                    : detections.isSelected() ? hierarchy.getDetectionObjects().size() : 0;
            sourceInfo.setText(qupath.getDisplayedImageName(image)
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
                    detail = PythonJob.describe(error);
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
            return AnalysisInput.fromFile(measurementFile, separator.getValue());
        }
        return AnalysisInput.fromViewer(qupath, annotations.isSelected(), detections.isSelected(), selected.isSelected(), watch);
    }

    private void start() {
        try {
            startScript(editor.getText(), scriptLabel(), state -> {});
        } catch (IOException | RuntimeException error) {
            message(PythonJob.describe(error));
        }
    }

    private void startScript(String code, String name, Consumer<String> completion) throws IOException {
        if (job != null)
            throw new IOException("A Python script is already running.");
        if (code.isBlank())
            throw new IOException("The script is empty.");
        var python = pythonInterpreter();
        var input = capture(true);
        var current = new PythonJob();
        job = current;
        run.setDisable(true);
        stop.setDisable(false);
        var label = name + " · " + input.label + " · " + LocalTime.now().format(TIME);
        output.begin(label);
        message("Running…");
        pollLog.playFromStart();
        Thread.ofVirtual().name("ci-analysis-python").start(() -> {
            AnalysisResults result = null;
            Throwable failure = null;
            try {
                result = current.run(python, code, input);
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

    private void finish(PythonJob current, AnalysisResults result, Throwable error, String label, Consumer<String> completion) {
        if (closed) {
            if (result != null)
                Thread.ofVirtual().start(result::close);
            return;
        }
        if (current.isCancelled()) {
            current.append("\nRun stopped.\n");
            message("Run stopped.");
            if (result != null)
                files.execute(result::close);
            completion.accept("stopped");
        } else if (error != null) {
            current.append("\n" + PythonJob.describe(error) + "\n");
            message("Run failed. See Text for details.");
            completion.accept("failed");
        } else {
            output.complete(result, label);
            message(result.exitCode() == 0 ? "Finished." : "Python exited with an error. See Text for details.");
            completion.accept(result.exitCode() == 0 ? "finished" : "failed");
        }
        flushLog();
        pollLog.stop();
        job = null;
        run.setDisable(false);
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
            for (var path : paths.filter(AnalysisWindow::isPythonFile).sorted(Comparator.comparing(
                    item -> item.getFileName().toString().toLowerCase(Locale.ROOT))).toList()) {
                var item = new MenuItem(path.getFileName().toString());
                item.setOnAction(event -> {
                    if (canReplaceScript())
                        readScript(path, path);
                });
                scripts.getItems().add(item);
            }
        } catch (IOException error) {
            message("Could not list project scripts. " + PythonJob.describe(error));
        }
        if (scripts.getItems().isEmpty())
            emptyScripts();
    }

    private void emptyScripts() {
        var item = new MenuItem("No project scripts");
        item.setDisable(true);
        scripts.getItems().add(item);
    }

    private static boolean isPythonFile(Path file) {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".py");
    }

    private void importScript() {
        if (!canReplaceScript())
            return;
        var chooser = scriptChooser("Import Python Script");
        var file = chooser.showOpenDialog(stage);
        if (file != null)
            readScript(file.toPath(), null);
    }

    private void readScript(Path path, Path saved) {
        try {
            if (Files.size(path) > 2 * 1024 * 1024)
                throw new IOException("Scripts in the editor can be up to 2 MiB.");
            loadScript(saved, readUtf8Script(path));
            if (saved == null) {
                savedText = null;
                updateScriptName();
            }
            message("Opened " + path.getFileName() + ".");
        } catch (IOException | RuntimeException error) {
            message("Could not open the script. " + PythonJob.describe(error));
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
                var chooser = scriptChooser("Save Project Python Script");
                chooser.setInitialDirectory(directory.toFile());
                chooser.setInitialFileName(script == null ? "analysis.py" : script.getFileName().toString());
                var file = chooser.showSaveDialog(stage);
                if (file == null)
                    return false;
                target = file.toPath().toAbsolutePath().normalize();
                if (!directory.equals(target.getParent()))
                    throw new IOException("Save the script in the current project's pythonscripts folder.");
                if (!target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".py"))
                    throw new IOException("Choose a filename ending in .py.");
            }
            if (Files.isSymbolicLink(target))
                throw new IOException("Choose a regular script file.");
            if (!choose && target.equals(script) && Files.exists(target)
                    && !Objects.equals(savedText, readUtf8Script(target)))
                throw new IOException("This script changed on disk. Reopen it or use Save As… to keep your edits.");
            var content = editor.getText();
            OutputPane.writeAtomically(target, temporary -> Files.writeString(temporary, content, StandardCharsets.UTF_8));
            script = target;
            savedText = content;
            updateScriptName();
            message("Saved " + target.getFileName() + ".");
            return true;
        } catch (IOException | RuntimeException error) {
            message("Could not save the script. " + PythonJob.describe(error));
            return false;
        }
    }

    Path scriptDirectory() {
        var project = qupath.getProject();
        var path = project == null ? null : project.getPath();
        if (path == null)
            return null;
        path = path.toAbsolutePath().normalize();
        var parent = Files.isDirectory(path) ? path : path.getParent();
        return parent == null ? null : parent.resolve("pythonscripts");
    }

    private static FileChooser scriptChooser(String title) {
        var chooser = new FileChooser();
        chooser.setTitle(title);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Python script", "*.py"));
        return chooser;
    }

    private void loadScript(Path path, String content) {
        script = path == null ? null : path.toAbsolutePath().normalize();
        savedText = content;
        editor.load(content);
        updateScriptName();
    }

    static String readUtf8Script(Path path) throws IOException {
        var content = Files.readString(path, StandardCharsets.UTF_8);
        return content.startsWith("\ufeff") ? content.substring(1) : content;
    }

    private boolean canReplaceScript() {
        if (Objects.equals(savedText, editor.getText()))
            return true;
        var save = new ButtonType("Save", ButtonBar.ButtonData.YES);
        var discard = new ButtonType("Discard", ButtonBar.ButtonData.NO);
        var alert = new Alert(Alert.AlertType.CONFIRMATION, "Save changes to the current script?", save, discard, ButtonType.CANCEL);
        alert.initOwner(stage);
        alert.setTitle("Unsaved Python Script");
        return alert.showAndWait().filter(choice -> choice == discard || (choice == save && saveScript(false))).isPresent();
    }

    private String scriptLabel() {
        String label = script == null ? "Untitled.py" : script.getFileName().toString();
        return Objects.equals(savedText, editor.getText()) ? label : label + " (draft)";
    }

    private void updateScriptName() {
        scriptName.setText(scriptLabel());
    }

    private void message(String text) {
        status.setText(text);
    }

    McpSession currentMcp() {
        return mcp;
    }

    javafx.beans.property.ReadOnlyObjectProperty<Project<BufferedImage>> projectProperty() {
        return qupath.projectProperty();
    }

    Path pythonInterpreter() throws IOException {
        return PythonJob.interpreter(PYTHON.get());
    }

    void enableMcp() throws IOException {
        var directory = scriptDirectory();
        if (directory == null)
            throw new IOException("Open a local QuPath project first.");
        if (mcp == null) {
            mcp = new McpSession(directory, () -> capture(false), this::updateMcpControls);
            updateMcpControls();
            message("Local MCP enabled for this project.");
        }
    }

    void disableMcp() {
        if (mcp != null) {
            mcp.close();
            mcp = null;
            updateMcpControls();
            message("Local MCP disabled.");
        }
    }

    private void updateMcpControls() {
        mcpButton.setText(mcp == null ? "Local MCP…" : "Local MCP · On");
        var request = mcp == null ? null : mcp.pending();
        mcpBanner.setVisible(request != null);
        if (request != null)
            mcpNotice.setText((request.runRequested() ? "Run requested for " : "Script proposal for ") + request.name());
    }

    RunScope runScope() {
        if (source.getValue() == InputMode.FILE) {
            return new RunScope(InputMode.FILE, measurementFile, separator.getValue(), false, false, false, List.of(),
                    0, 0, measurementFile == null ? "Choose a measurement file" : measurementFile.getFileName().toString());
        }
        var viewer = qupath.getViewer();
        var image = viewer == null ? null : viewer.getImageData();
        int z = viewer == null ? 0 : viewer.getZPosition();
        int t = viewer == null ? 0 : viewer.getTPosition();
        var selection = image == null || !selected.isSelected() ? List.<UUID>of()
                : image.getHierarchy().getSelectionModel().getSelectedObjects().stream()
                        .map(object -> object.getID()).sorted().toList();
        String description = image == null ? "Open a QuPath image" : qupath.getDisplayedImageName(image)
                + (annotations.isSelected() ? " · Annotations" : "") + (detections.isSelected() ? " · Detections" : "")
                + (selected.isSelected() ? " · Selected objects only (" + selection.size() + ")" : " · All objects")
                + " · Z " + (z + 1) + ", T " + (t + 1);
        return new RunScope(InputMode.CURRENT, image, null, annotations.isSelected(), detections.isSelected(),
                selected.isSelected(), selection, z, t, description);
    }

    void saveMcpProposal(McpSession session, McpSession.Request request) throws IOException {
        requireMcp(session);
        var target = scriptDirectory().resolve(request.name());
        if (target.equals(script) && !Objects.equals(savedText, editor.getText()))
            throw new IOException("Save or discard the current draft before applying changes to this script.");
        var destination = session.save(request);
        if (target.equals(script))
            loadScript(destination, request.source());
        message("Saved " + request.name() + ".");
    }

    void confirmMcpRun(McpSession session, McpSession.Request request, RunScope reviewed) throws IOException {
        requireMcp(session);
        if (!reviewed.equals(runScope()))
            throw new IOException("The run input changed. Close the review and reopen it to confirm the new input.");
        if (!request.runRequested())
            throw new IOException("There is no run request for this script.");
        session.verify(request);
        startScript(request.source(), request.name() + " (MCP)", state -> session.finished(request, state));
        session.started(request);
    }

    private void requireMcp(McpSession session) throws IOException {
        if (mcp != session || closed)
            throw new IOException("This Local MCP session ended. Enable it for the current project to continue.");
    }

    record RunScope(InputMode mode, Object input, DelimitedText.Separator delimiter, boolean annotations,
                    boolean detections, boolean selected, List<UUID> selection, int z, int t, String description) {}

    private void dispose() {
        closed = true;
        disableMcp();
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
        output.clear();
        files.shutdown();
    }

    private static Button button(String label, String id, Runnable action) {
        var button = new Button(label);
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
