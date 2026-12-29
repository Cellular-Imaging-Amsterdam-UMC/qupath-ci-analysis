package qupath.ext.cianalysis;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Dialog;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.StringConverter;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.viewer.QuPathViewer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

final class OutputPane extends VBox {
    private final Stage stage;
    private final QuPathGUI qupath;
    private final Executor files;
    private final Consumer<String> status;
    private final Label context = new Label("Results will appear here.");
    private final TextArea text = new TextArea();
    private final Button saveText = CiUi.button("Save…");
    private final Button copyText = CiUi.button("Copy");
    private final Button archive = CiUi.button("Save Run…");
    private final Tab textTab;
    private final TabPane tabs;
    private final ResultView tables;
    private final ResultView plots;
    private final ResultView images;
    private final ResultView movies;
    private AnalysisResults results;

    OutputPane(Stage stage, QuPathGUI qupath, Executor files, Consumer<String> status) {
        this(stage, qupath, files, status, false);
    }

    OutputPane(Stage stage, QuPathGUI qupath, Executor files, Consumer<String> status, boolean resultsWindow) {
        super(9);
        this.stage = stage;
        this.qupath = qupath;
        this.files = files;
        this.status = status;
        setMinWidth(335);
        getStyleClass().add("analysis-pane");
        // The dedicated window already names the step and its results in the header.
        var heading = resultsWindow ? context : new Label("Results");
        if (!resultsWindow) heading.getStyleClass().add("analysis-section-title");
        archive.setId("analysis-save-run");
        archive.setDisable(true);
        archive.setOnAction(event -> saveRun());
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var header = new HBox(8, heading, spacer, archive);
        header.setAlignment(Pos.CENTER_LEFT);
        context.setWrapText(true);
        context.getStyleClass().add("analysis-muted");
        text.setId("analysis-log");
        text.setEditable(false);
        text.setWrapText(false);
        text.getStyleClass().add("analysis-log");
        VBox.setVgrow(text, Priority.ALWAYS);
        saveText.setId("analysis-text-save");
        copyText.setId("analysis-text-copy");
        saveText.disableProperty().bind(text.textProperty().isEmpty());
        copyText.disableProperty().bind(text.textProperty().isEmpty());
        saveText.setOnAction(event -> {
            var value = text.getText();
            save("analysis.txt", "Text file", "*.txt", target -> Files.writeString(target, value, StandardCharsets.UTF_8));
        });
        copyText.setOnAction(event -> copy(text.getSelectedText().isEmpty() ? text.getText() : text.getSelectedText(), null));
        textTab = new Tab("Text", new VBox(8, text, new HBox(6, saveText, copyText)));
        tables = new ResultView("Tables", AnalysisResults.Kind.TABLE);
        plots = new ResultView("Plots", AnalysisResults.Kind.PLOT);
        movies = new ResultView("Movies", AnalysisResults.Kind.MOVIE);
        images = new ResultView("Images", AnalysisResults.Kind.IMAGE);
        tabs = new TabPane(textTab, tables.tab, plots.tab, images.tab);
        tabs.setId("analysis-output-tabs");
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(tabs, Priority.ALWAYS);
        if (resultsWindow) getChildren().addAll(header, tabs);
        else getChildren().addAll(header, context, tabs);
    }

    void begin(String label) {
        clear();
        context.setText(label);
        text.clear();
        tabs.getSelectionModel().select(textTab);
    }

    void hideEmptyImages() {
        if (images.items.getItems().isEmpty()) tabs.getTabs().remove(images.tab);
    }

    void log(String value) {
        if (value == null)
            return;
        text.setText(value);
        text.positionCaret(value.length());
    }

    void complete(AnalysisResults latest, String label) {
        results = latest;
        archive.setDisable(false);
        context.setText(label);
        tables.fill(latest.items());
        plots.fill(latest.items());
        movies.fill(latest.items());
        tabs.getTabs().remove(movies.tab);
        if (!movies.items.getItems().isEmpty()) tabs.getTabs().add(movies.tab);
        images.fill(latest.items());
        if (!images.items.getItems().isEmpty() && !tabs.getTabs().contains(images.tab))
            tabs.getTabs().add(images.tab);
        if (latest.provenance().request().has("charts")) hideEmptyImages();
        if (latest.provenance().request().has("batch")) {
            tabs.getSelectionModel().select(tables.tab);
        } else if (latest.exitCode() == 0) {
            if (plots.items.getItems().stream().anyMatch(item -> item.error() == null))
                tabs.getSelectionModel().select(plots.tab);
            else if (!movies.items.getItems().isEmpty()) tabs.getSelectionModel().select(movies.tab);
            else if (!images.items.getItems().isEmpty())
                tabs.getSelectionModel().select(images.tab);
            else if (!tables.items.getItems().isEmpty())
                tabs.getSelectionModel().select(tables.tab);
        }
    }

    void selectPlot(String fileStem) {
        plots.items.getItems().stream().filter(item -> item.path() != null).filter(item -> {
            var name = item.path().getFileName().toString();
            return name.startsWith(fileStem + ".") || name.startsWith(fileStem + "-");
        }).findFirst().ifPresent(item -> {
            plots.items.getSelectionModel().select(item);
            tabs.getSelectionModel().select(plots.tab);
        });
    }

    void clear() {
        var previous = results;
        results = null;
        archive.setDisable(true);
        tables.pendingRow = null;
        tables.fill(List.of());
        plots.fill(List.of());
        movies.fill(List.of());
        tabs.getTabs().remove(movies.tab);
        images.fill(List.of());
        if (previous != null)
            files.execute(previous::close);
    }

    private void copy(String value, Image image) {
        var content = new ClipboardContent();
        if (image != null)
            content.putImage(image);
        else
            content.putString(value);
        status.accept(Clipboard.getSystemClipboard().setContent(content)
                ? "Copied to the clipboard." : "Could not copy to the clipboard.");
    }

    private void saveRun() {
        var current = results;
        if (current == null)
            return;
        var dialog = CiUi.<ButtonType>dialog();
        dialog.setTitle("Save Analysis Run");
        dialog.initOwner(stage);
        dialog.setResizable(true);
        var includeText = new CheckBox("Text output and log");
        includeText.setSelected(true);
        var measurements = new CheckBox("Include a copy of the input measurement tables");
        measurements.setId("analysis-archive-measurements");
        var selected = new java.util.LinkedHashMap<AnalysisResults.Item, CheckBox>();
        var options = new VBox(6);
        for (var item : current.items()) {
            if (item.path() != null && item.error() == null) {
                var choice = new CheckBox(item.title());
                choice.setSelected(true);
                choice.setWrapText(true);
                options.getChildren().add(choice);
                selected.put(item, choice);
            }
        }
        var scroll = new ScrollPane(options);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(Math.clamp(selected.size() * 27, 28, 230));
        dialog.getDialogPane().setContent(new VBox(9,
                new Label("The ZIP includes the run settings and runtime information."),
                includeText, scroll, measurements));
        var next = new ButtonType("Choose Location…", javafx.scene.control.ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(next, ButtonType.CANCEL);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != next)
            return;
        if (results != current) {
            status.accept("The current run changed. Open Save Run again.");
            return;
        }
        var items = selected.entrySet().stream().filter(entry -> entry.getValue().isSelected()).map(java.util.Map.Entry::getKey).toList();
        var selection = new RunArchive.Selection(items, includeText.isSelected(), measurements.isSelected());
        var log = text.getText();
        save("ci-analysis-run.zip", "Run archive", "*.zip", target -> RunArchive.write(target, current, selection, log));
    }

    private void save(String name, String description, String pattern, FileAction action) {
        var chooser = new FileChooser();
        chooser.setTitle("Save Result");
        chooser.setInitialFileName(name);
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(description, pattern));
        if (pattern.equals("*.csv"))
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Tab-separated table", "*.tsv"));
        var selected = chooser.showSaveDialog(stage);
        if (selected == null)
            return;
        var target = selected.toPath();
        files.execute(() -> {
            try {
                writeAtomically(target, action);
                Platform.runLater(() -> status.accept("Saved " + target.getFileName() + "."));
            } catch (IOException | RuntimeException error) {
                Platform.runLater(() -> status.accept("Could not save the result: " + ScriptJob.describe(error)));
            }
        });
    }

    static void writeAtomically(Path target, FileAction action) throws IOException {
        String name = target.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String suffix = dot < 0 ? ".tmp" : name.substring(dot);
        var temporary = Files.createTempFile(target.toAbsolutePath().getParent(), ".ci-analysis-", suffix);
        try {
            action.write(temporary);
            try {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException error) {
                Files.move(temporary, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static void writeItem(AnalysisResults.Item item, Path destination) throws IOException {
        if (item.kind() == AnalysisResults.Kind.TABLE)
            TablePreview.save(item.path(), destination);
        else
            Files.copy(item.path(), destination, StandardCopyOption.REPLACE_EXISTING);
    }

    @FunctionalInterface
    interface FileAction {
        void write(Path target) throws IOException;
    }

    private final class ResultView {
        final Tab tab;
        final ComboBox<AnalysisResults.Item> items = new ComboBox<>();
        private final AnalysisResults.Kind kind;
        private final Label info = new Label();
        private final StackPane body = new StackPane();
        private final Button save = CiUi.button("Save…");
        private final Button copy = CiUi.button("Copy");
        private final Button navigate = CiUi.button("Show in Viewer");
        private final CheckBox interactive = new CheckBox("Interactive");
        private final Button saveSvg = CiUi.button("Save SVG…");
        private final Button copySvg = CiUi.button("Copy SVG");
        private final Tooltip saveSvgHint = new Tooltip();
        private final Tooltip copySvgHint = new Tooltip();
        private final TableView<List<String>> table = new TableView<>();
        private final ImageView imageView = new ImageView();
        private TablePreview preview;
        private Image image;
        private InteractiveScatter.Data scatterData;
        private String scatterError;
        private RowSelection pendingRow;
        private int loadSequence;

        ResultView(String label, AnalysisResults.Kind kind) {
            this.kind = kind;
            var prefix = "analysis-" + label.toLowerCase(java.util.Locale.ROOT);
            items.setId(prefix + "-items");
            save.setId(prefix + "-save");
            copy.setId(prefix + "-copy");
            navigate.setId(prefix + "-viewer");
            interactive.setId(prefix + "-interactive");
            saveSvg.setId(prefix + "-save-svg");
            copySvg.setId(prefix + "-copy-svg");
            saveSvg.setTooltip(saveSvgHint);
            copySvg.setTooltip(copySvgHint);
            saveSvg.managedProperty().bind(saveSvg.visibleProperty());
            copySvg.managedProperty().bind(copySvg.visibleProperty());
            saveSvg.setOnAction(event -> saveVector(items.getValue()));
            copySvg.setOnAction(event -> copyVector(items.getValue()));
            interactive.setVisible(false);
            interactive.managedProperty().bind(interactive.visibleProperty());
            interactive.selectedProperty().addListener((value, before, after) -> showGraphic());
            table.setId(prefix + "-table");
            imageView.setId(prefix + "-image");
            items.setMaxWidth(Double.MAX_VALUE);
            items.setPromptText("No " + label.toLowerCase(java.util.Locale.ROOT));
            items.setConverter(new StringConverter<>() {
                @Override
                public String toString(AnalysisResults.Item value) {
                    return value == null ? "" : value.title();
                }

                @Override
                public AnalysisResults.Item fromString(String title) {
                    return null;
                }
            });
            info.setWrapText(true);
            info.getStyleClass().add("analysis-muted");
            body.setMinHeight(100);
            body.getStyleClass().add("analysis-output-body");
            VBox.setVgrow(body, Priority.ALWAYS);
            var footer = new FlowPane(6, 6, save, copy, saveSvg, copySvg, navigate, interactive);
            footer.setAlignment(Pos.CENTER_LEFT);
            tab = new Tab(label, new VBox(8, items, info, body, footer));
            items.valueProperty().addListener((value, before, after) -> load(after));
            save.setOnAction(event -> saveSelected());
            copy.setOnAction(event -> {
                var item = items.getValue();
                if (item != null && item.svgOnly()) {
                    copyVector(item);
                    return;
                }
                if (preview == null) {
                    copy(null, image);
                } else {
                    var selection = table.getSelectionModel().getSelectedItems();
                    copy(preview.clipboard(selection.isEmpty() ? table.getItems() : selection), null);
                }
            });
            navigate.setOnAction(event -> navigate());
            table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
            table.getSelectionModel().selectedItemProperty().addListener((value, before, after) -> updateControls());
            table.setPlaceholder(new Label("The table has no rows."));
            table.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !navigate.isDisabled())
                    navigate();
            });
            imageView.setPreserveRatio(true);
            imageView.setSmooth(true);
            imageView.setMouseTransparent(true);
            imageView.fitWidthProperty().bind(body.widthProperty().subtract(12));
            imageView.fitHeightProperty().bind(body.heightProperty().subtract(12));
            load(null);
        }

        void fill(List<AnalysisResults.Item> results) {
            items.getSelectionModel().clearSelection();
            items.setItems(FXCollections.observableArrayList(results.stream().filter(item -> item.kind() == kind).toList()));
            items.setDisable(items.getItems().isEmpty());
            if (items.getItems().isEmpty())
                load(null);
            else
                items.getSelectionModel().select(items.getItems().stream().filter(item -> item.error() == null)
                        .findFirst().orElse(items.getItems().getFirst()));
        }

        private void load(AnalysisResults.Item item) {
            int sequence = ++loadSequence;
            preview = null;
            image = null;
            scatterData = null;
            scatterError = null;
            interactive.setVisible(false);
            imageView.setImage(null);
            table.getItems().clear();
            table.getColumns().clear();
            body.getChildren().clear();
            updateControls();
            if (item == null) {
                info.setText("");
                body.getChildren().add(new Label("No " + tab.getText().toLowerCase(java.util.Locale.ROOT) + " to show."));
                return;
            }
            if (item.error() != null) {
                info.setText("Could not open the result. " + item.error());
                return;
            }
            info.setText("Loading " + item.title() + "…");
            files.execute(() -> {
                try {
                    if (kind == AnalysisResults.Kind.TABLE) {
                        var data = TablePreview.read(item.path());
                        Platform.runLater(() -> {
                            if (sequence == loadSequence)
                                showTable(data);
                        });
                    } else {
                        Image loaded = null;
                        if (!item.svgOnly()) {
                            if (kind == AnalysisResults.Kind.MOVIE) AnalysisResults.validateMovie(item.path());
                            try (var stream = Files.newInputStream(item.path())) {
                                loaded = new Image(stream);
                                if (loaded.isError())
                                    throw new IOException("The PNG could not be decoded.", loaded.getException());
                            }
                        }
                        InteractiveScatter.Data data = null;
                        String detail = null;
                        if (item.scatter() != null) {
                            try {
                                data = InteractiveScatter.read(item.scatter());
                            } catch (IOException | RuntimeException error) {
                                detail = ScriptJob.describe(error);
                            }
                        }
                        var points = data;
                        var error = detail;
                        var bitmap = loaded;
                        Platform.runLater(() -> {
                            if (sequence == loadSequence)
                                showImage(bitmap, points, error);
                        });
                    }
                } catch (IOException | RuntimeException error) {
                    Platform.runLater(() -> {
                        if (sequence == loadSequence)
                            info.setText("Could not open the result. " + ScriptJob.describe(error));
                    });
                }
            });
        }

        private void showTable(TablePreview data) {
            preview = data;
            for (int i = 0; i < data.columns().size(); i++) {
                int index = i;
                var column = new TableColumn<List<String>, String>(data.columns().get(i));
                column.setCellValueFactory(value -> new ReadOnlyStringWrapper(value.getValue().get(index)));
                column.setComparator(OutputPane::compareCells);
                column.setPrefWidth(Math.clamp(data.columns().get(i).length() * 8 + 20, 100, 300));
                table.getColumns().add(column);
            }
            table.setItems(FXCollections.observableArrayList(data.rows()));
            String count = data.moreRows() ? "First " + data.rows().size() + " rows" : data.rows().size() + " rows";
            info.setText(count + " · " + (data.moreColumns() ? "first " : "") + data.columns().size() + " columns"
                    + (data.moreRows() || data.moreColumns() ? " · Save… exports the full table." : ""));
            body.getChildren().setAll(table);
            selectPendingRow();
            updateControls();
        }

        private void showImage(Image loaded, InteractiveScatter.Data data, String error) {
            image = loaded;
            imageView.setImage(image);
            scatterData = data;
            scatterError = error;
            interactive.setVisible(data != null && !data.points().isEmpty());
            interactive.setSelected(interactive.isVisible());
            showGraphic();
            updateControls();
        }

        private void showGraphic() {
            var item = items.getValue();
            if (item == null || (image == null && !item.svgOnly()))
                return;
            if (interactive.isSelected() && scatterData != null && !scatterData.points().isEmpty()) {
                info.setText(scatterData.points().size() + " points"
                        + (scatterData.truncated() ? " from the first 1,000 rows" : "") + " · Click a point to locate its row.");
                body.getChildren().setAll(InteractiveScatter.chart(item.scatter(), scatterData, point -> selectPoint(item, point)));
                return;
            }
            if (item.svgOnly()) {
                info.setText("SVG plot");
                body.getChildren().setAll(new Label("Use Save SVG or Copy SVG to open the vector plot."));
                return;
            }
            var region = item.region();
            String location = region == null ? "" : " · " + imageName(item)
                    + " · X " + region.getX() + ", Y " + region.getY()
                    + " · Z " + (region.getZ() + 1) + ", T " + (region.getT() + 1);
            String warning = scatterError == null ? "" : " · " + scatterError;
            info.setText((int) image.getWidth() + " × " + (int) image.getHeight() + " px" + location + warning);
            body.getChildren().setAll(imageView);
        }

        private void selectPendingRow() {
            var item = items.getValue();
            if (pendingRow == null || preview == null || item == null || !pendingRow.path().equals(item.path()))
                return;
            var selected = pendingRow;
            pendingRow = null;
            if (selected.index() >= preview.rows().size())
                return;
            var row = preview.rows().get(selected.index());
            int index = table.getItems().indexOf(row);
            if (index >= 0) {
                table.getSelectionModel().clearAndSelect(index);
                table.scrollTo(index);
            }
        }

        private void updateControls() {
            var item = items.getValue();
            boolean vector = item != null && item.svgOnly() && item.error() == null;
            boolean available = preview != null || image != null || vector;
            boolean plot = kind == AnalysisResults.Kind.PLOT;
            save.setDisable(!available);
            copy.setDisable(!available);
            save.setText(kind==AnalysisResults.Kind.MOVIE ? "Save GIF…" : vector ? "Save SVG…" : plot ? "Save PNG…" : "Save…");
            copy.setText(kind==AnalysisResults.Kind.MOVIE ? "Copy frame" : vector ? "Copy SVG" : plot ? "Copy PNG" : "Copy");
            saveSvg.setVisible(plot && !vector);
            copySvg.setVisible(plot && !vector);
            var svgAvailable = item != null && item.error() == null && (image != null || item.svg() != null);
            saveSvg.setDisable(!svgAvailable);
            copySvg.setDisable(!svgAvailable);
            var svgDescription = item != null && item.svg() != null ? "Vector SVG" : "SVG with the original PNG embedded";
            saveSvgHint.setText("Save as " + svgDescription);
            copySvgHint.setText("Copy as " + svgDescription);
            boolean linked = item != null && (item.region() != null
                    || (item.idColumn() != null && item.source() != null && hasImage(item)));
            navigate.setVisible(linked);
            navigate.setManaged(linked);
            navigate.setDisable(!available || (preview != null && table.getSelectionModel().getSelectedItem() == null));
        }

        private void saveSelected() {
            var item = items.getValue();
            if (item == null)
                return;
            if (item.svgOnly()) {
                saveVector(item);
                return;
            }
            var filename = resultFilename(item);
            if (kind == AnalysisResults.Kind.TABLE) {
                save(filename + ".csv", "Comma-separated table", "*.csv", target -> writeItem(item, target));
            } else if (kind == AnalysisResults.Kind.MOVIE) {
                save(filename + ".gif", "Animated GIF", "*.gif", target -> writeItem(item, target));
            } else {
                save(filename + ".png", "PNG image", "*.png", target -> writeItem(item, target));
            }
        }

        private String resultFilename(AnalysisResults.Item item) {
            var filename = item.title().replaceAll("[^\\p{L}\\p{N}_. -]", "_").strip();
            if (filename.isEmpty())
                filename = "analysis";
            int dot = filename.lastIndexOf('.');
            if (dot > 0 && filename.substring(dot).matches("(?i)\\.(csv|tsv|png|svg)"))
                filename = filename.substring(0, dot);
            return filename;
        }

        private void saveVector(AnalysisResults.Item item) {
            if (item == null || (item.svg() == null && image == null))
                return;
            int width = image == null ? 0 : (int) image.getWidth();
            int height = image == null ? 0 : (int) image.getHeight();
            save(resultFilename(item) + ".svg", "SVG image", "*.svg",
                    target -> Files.write(target, SvgPlot.export(item, width, height)));
        }

        private void copyVector(AnalysisResults.Item item) {
            if (item == null || (item.svg() == null && image == null))
                return;
            int width = image == null ? 0 : (int) image.getWidth();
            int height = image == null ? 0 : (int) image.getHeight();
            int sequence = loadSequence;
            files.execute(() -> {
                try {
                    var bytes = SvgPlot.export(item, width, height);
                    Platform.runLater(() -> {
                        if (sequence != loadSequence)
                            return;
                        try {
                            status.accept(SvgPlot.copy(bytes) ? "SVG copied to the clipboard." : "Could not copy the SVG.");
                        } catch (RuntimeException error) {
                            status.accept("Could not copy the SVG. " + ScriptJob.describe(error));
                        }
                    });
                } catch (IOException | RuntimeException error) {
                    Platform.runLater(() -> {
                        if (sequence == loadSequence)
                            status.accept("Could not copy the SVG. " + ScriptJob.describe(error));
                    });
                }
            });
        }

        private void navigate() {
            var item = items.getValue();
            if (item == null)
                return;
            if (item.region() != null) {
                var viewer = viewerFor(item);
                if (viewer == null)
                    return;
                var region = item.region();
                viewer.setZPosition(region.getZ());
                viewer.setTPosition(region.getT());
                double fit = Math.max(region.getWidth() / Math.max(1, viewer.getView().getWidth() * 0.82),
                        region.getHeight() / Math.max(1, viewer.getView().getHeight() * 0.82));
                viewer.setDownsampleFactor(Math.max(0.1, fit));
                viewer.setCenterPixelLocation(region.getX() + region.getWidth() / 2.0, region.getY() + region.getHeight() / 2.0);
                showInViewer(viewer);
            } else {
                var row = table.getSelectionModel().getSelectedItem();
                var column = preview.columns().indexOf(item.idColumn());
                if (row == null || column < 0)
                    return;
                showObject(item, item.source(), row.get(column));
            }
        }
    }

    private record RowSelection(Path path, int index) {}

    private void selectPoint(AnalysisResults.Item plot, InteractiveScatter.Point point) {
        var scatter = plot.scatter();
        var table = tables.items.getItems().stream().filter(item -> scatter.path().equals(item.path())).findFirst();
        table.ifPresent(item -> {
            tables.pendingRow = new RowSelection(item.path(), point.row());
            tables.items.getSelectionModel().select(item);
            tables.selectPendingRow();
        });
        if (scatter.source() != null && point.id() != null && !point.id().isBlank() && hasImage(plot)) {
            showObject(plot, scatter.source(), point.id());
        } else if (table.isPresent()) {
            status.accept("Selected row " + (point.row() + 1) + " in Tables.");
        }
    }

    private boolean hasImage(AnalysisResults.Item item) {
        return item.origin() != null || (results != null && results.input() != null && results.input().image != null);
    }

    private String imageName(AnalysisResults.Item item) {
        if (item.origin() != null)
            return item.origin().name();
        return hasImage(item) ? results.input().image.name() : "";
    }

    private QuPathViewer viewerFor(AnalysisResults.Item item) {
        var viewer = qupath.getViewer();
        var origin = item.origin();
        if (origin != null) {
            if (origin.isOpenIn(qupath, viewer))
                return viewer;
            var project = qupath.getProject();
            if (project != null && java.util.Objects.equals(project.getPath(), origin.projectPath())) {
                var entry = project.getImageList().stream().filter(image -> image.getID().equals(origin.entryId())).findFirst();
                if (entry.isPresent() && qupath.openImageEntry(entry.get())) {
                    var active = qupath.getViewer();
                    if (origin.isOpenIn(qupath, active))
                        return active;
                }
            }
        } else if (hasImage(item) && results.input().image.isOpenIn(qupath, viewer)) {
            return viewer;
        }
        status.accept("Show in Viewer requires the source image open in QuPath.");
        return null;
    }

    private void showObject(AnalysisResults.Item item, String source, String id) {
        var viewer = viewerFor(item);
        if (viewer == null)
            return;
        try {
            var key = AnalysisInput.ObjectKey.parse(source, id);
            if (item.origin() == null && !results.input().regions(List.of(key)).containsKey(key))
                throw new IllegalArgumentException("This row has no object in the measurement snapshot.");
            var hierarchy = viewer.getHierarchy();
            var candidates = source.equals("annotations") ? hierarchy.getAnnotationObjects() : hierarchy.getDetectionObjects();
            var object = candidates.stream().filter(key::matches).findFirst().orElse(null);
            if (object == null || !object.hasROI())
                throw new IllegalArgumentException("This object is no longer in the source image.");
            viewer.setSelectedObject(object);
            viewer.centerROI(object.getROI());
            showInViewer(viewer);
        } catch (IllegalArgumentException error) {
            status.accept("Could not locate the result object. " + ScriptJob.describe(error));
        }
    }

    private void showInViewer(QuPathViewer viewer) {
        qupath.getStage().toFront();
        viewer.getView().requestFocus();
        status.accept("Showing the result in the QuPath viewer.");
    }

    private static int compareCells(String first, String second) {
        Double numericFirst = numeric(first);
        Double numericSecond = numeric(second);
        if (numericFirst != null && numericSecond != null)
            return Double.compare(numericFirst, numericSecond);
        if ((numericFirst == null) != (numericSecond == null))
            return numericFirst == null ? 1 : -1;
        return String.CASE_INSENSITIVE_ORDER.compare(first, second);
    }

    private static Double numeric(String value) {
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
