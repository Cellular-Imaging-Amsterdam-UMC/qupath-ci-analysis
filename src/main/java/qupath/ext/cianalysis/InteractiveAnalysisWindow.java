package qupath.ext.cianalysis;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.images.ImageData;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class InteractiveAnalysisWindow {
    private enum Objects {
        DETECTIONS("Detections"), ANNOTATIONS("Annotations");
        private final String label;
        Objects(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    private final QuPathGUI gui;
    private final Stage stage = new Stage();
    private final ImageData<BufferedImage> workflowImage;
    private final List<ProjectImageEntry<BufferedImage>> workflowInputs;
    private final boolean workflow;
    private final ComboBox<Objects> objects = choices(Objects.values());
    private final ComboBox<InteractiveCharts.Plot> chart = choices(InteractiveCharts.Plot.values());
    private final ComboBox<InteractiveCharts.Group> group = choices(InteractiveCharts.Group.values());
    private final ComboBox<InteractiveCharts.Unit> unit=choices(InteractiveCharts.Unit.values());
    private final ComboBox<InteractiveCharts.Axis> axis=choices(InteractiveCharts.Axis.values());
    private final ComboBox<InteractiveCharts.Comparison> comparison=choices(InteractiveCharts.Comparison.values());
    private final TextField threshold=new TextField("0");
    private final ComboBox<InteractiveCharts.Summary> summary = choices(InteractiveCharts.Summary.values());
    private final ComboBox<String> x = new ComboBox<>();
    private final ComboBox<String> y = new ComboBox<>();
    private final Spinner<Integer> bins = new Spinner<>(5, 150, 25);
    private final Spinner<Integer> z = new Spinner<>(1, Integer.MAX_VALUE, 1);
    private final Spinner<Integer> t = new Spinner<>(1, Integer.MAX_VALUE, 1);
    private final TextField title = new TextField();
    private final ComboBox<String> conditionKey = metadataChoice("Image group");
    private final ComboBox<String> biologicalKey = metadataChoice("Biological replicate");
    private final ComboBox<String> technicalKey = metadataChoice("Technical replicate");
    private java.util.Map<String, InteractiveCharts.Replicate> designRows=java.util.Map.of();
    private final CheckBox allClasses = new CheckBox("All classes");
    private final ListView<String> classes = new ListView<>();
    private final CheckBox allGroups = new CheckBox("All image groups");
    private final ListView<String> imageGroups = new ListView<>();
    private final ListView<InteractiveCharts.Settings> plots = new ListView<>();
    private final ComboBox<String> lut = new ComboBox<>();
    private final TextField displayMin = new TextField();
    private final TextField displayMax = new TextField();
    private final CheckBox excludeOutside = new CheckBox("Exclude outside range");
    private final Slider opacity = new Slider(0, 100, 65);
    private final Label status = new Label();
    private final Label source = new Label();
    private final Button generate = CiUi.button("Generate plot");
    private final Button stop = CiUi.button("Stop");
    private final Button save = CiUi.button("Save step");
    private final ExecutorService executor = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().name("ci-interactive-analysis").factory());
    private final OutputPane output;
    private final ChangeListener<ImageData<BufferedImage>> viewerChanged = (obs, before, after) -> refreshSource();
    private List<ProjectImageEntry<BufferedImage>> selected = List.of();
    private Project<BufferedImage> selectedProject;
    private ScriptJob running;
    private boolean previewStarted;
    private List<JsonElement> displayedPlots = List.of();
    private JsonObject settings;

    static void show(QuPathGUI gui) {
        new InteractiveAnalysisWindow(gui, gui.getStage(), null, List.of(), null, null).stage.show();
    }

    static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample, JsonObject settings) {
        return configure(gui, owner, sample, List.of(), settings, null);
    }

    static JsonObject configure(QuPathGUI gui, Window owner, List<ProjectImageEntry<BufferedImage>> inputs, JsonObject settings) {
        return configure(gui, owner, null, inputs, settings, null);
    }

    static JsonObject configure(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample,
            List<ProjectImageEntry<BufferedImage>> inputs, JsonObject settings, Path archive) {
        var window = new InteractiveAnalysisWindow(gui, owner, sample, inputs, settings, archive);
        window.stage.showAndWait();
        return window.settings;
    }

    private InteractiveAnalysisWindow(QuPathGUI gui, Window owner, ImageData<BufferedImage> sample,
            List<ProjectImageEntry<BufferedImage>> inputs, JsonObject previous, Path archive) {
        this.gui = gui;
        this.workflow = previous != null;
        this.workflowImage = sample;
        this.workflowInputs = List.copyOf(inputs);
        stage.initOwner(owner);
        stage.setTitle(workflow ? "Interactive Analysis · Workflow settings" : "CI Analysis · Interactive Analysis");
        stage.setMinWidth(780);
        stage.setMinHeight(490);
        CIAnalysisExtension.Icon.apply(stage);

        var headerTitle = new Label("Interactive Analysis", CIAnalysisExtension.Icon.view(23));
        headerTitle.getStyleClass().add("analysis-section-title");
        var header = new HBox(10, headerTitle, CiGuide.help("interactive-analysis"));
        header.getStyleClass().add("analysis-pane");
        status.setWrapText(true);
        source.setWrapText(true);
        source.getStyleClass().add("analysis-muted");
        var choose = CiUi.button("Choose project images…");
        choose.setOnAction(event -> chooseImages());
        var current = CiUi.button("Use current image");
        current.setOnAction(event -> {
            selected = List.of();
            selectedProject = null;
            refreshSource();
        });

        chart.setId("interactive-chart");
        objects.setId("interactive-objects");
        x.setId("interactive-x");
        y.setId("interactive-y");
        x.setPromptText("Select or enter a measurement");
        y.setPromptText("Select or enter a measurement");
        x.setEditable(true);
        y.setEditable(true);
        x.setMaxWidth(Double.MAX_VALUE);
        y.setMaxWidth(Double.MAX_VALUE);
        var xField = field("Measurement", x);
        var yField = field("Y measurement", y);
        group.setId("interactive-group-by");
        var grouping = field("Group by", group);
        var observations=field("Observations",unit);
        var designButton=CiUi.button("Edit design…");
        designButton.setId("interactive-design");
        designButton.setOnAction(e -> editDesign());
        var designBox=new VBox(7,field("Condition metadata",conditionKey),
                field("Biological replicate metadata",biologicalKey),
                field("Technical replicate metadata",technicalKey),designButton);
        conditionKey.setId("condition-key");biologicalKey.setId("biological-key");technicalKey.setId("technical-key");
        var scale=field("Y axis",axis);
        var hint=new Label();
        hint.setWrapText(true);
        hint.setMaxWidth(305);
        hint.setStyle("-fx-opacity: 0.85; -fx-font-size: 0.94em;");
        var rule=field("Count as positive when the value is",new HBox(7,comparison,threshold));
        comparison.setPrefWidth(85);
        threshold.setPromptText("Threshold");
        unit.setId("interactive-unit");
        axis.setId("interactive-axis");
        threshold.setId("interactive-threshold");
        var statistic = field("Bar height", summary);
        var binField = field("Bins", bins);
        var classField = filter("Classifications", "classes", allClasses, classes);
        var groupField = filter("Image groups", "groups", allGroups, imageGroups);
        var userLuts = qupath.lib.gui.UserDirectoryManager.getInstance().getColormapsDirectoryPath();
        if (userLuts != null && java.nio.file.Files.isDirectory(userLuts)) qupath.lib.color.ColorMaps.installColorMaps(userLuts);
        lut.getItems().setAll(qupath.lib.color.ColorMaps.getColorMaps().keySet());
        lut.setId("interactive-lut");
        lut.setMaxWidth(Double.MAX_VALUE);
        lut.setValue(qupath.lib.color.ColorMaps.getDefaultColorMap().getName());
        displayMin.setPromptText("Auto");
        displayMax.setPromptText("Auto");
        displayMin.setId("interactive-display-min");
        displayMax.setId("interactive-display-max");
        excludeOutside.setId("interactive-exclude-outside");
        opacity.setShowTickLabels(true);
        opacity.setMajorTickUnit(25);
        var mapOptions = new VBox(8, field("Color LUT", lut),
                new HBox(8, field("Display minimum", displayMin), field("Display maximum", displayMax)),
                excludeOutside, field("Overlay opacity (%)", opacity));
        plots.setPrefHeight(100);
        plots.setId("interactive-plot-list");
        var add = CiUi.button("Add to Plots");
        add.setId("interactive-add-plot");
        var updatePlot = CiUi.button("Update plot");
        var remove = CiUi.button("Remove plot");
        updatePlot.disableProperty().bind(plots.getSelectionModel().selectedItemProperty().isNull());
        remove.disableProperty().bind(plots.getSelectionModel().selectedItemProperty().isNull());
        add.setOnAction(event -> editPlots(false));
        updatePlot.setOnAction(event -> editPlots(true));
        remove.setOnAction(event -> plots.getItems().remove(plots.getSelectionModel().getSelectedIndex()));
        var list = field("Plots to generate", new VBox(6, plots, new FlowPane(6, 6, add, updatePlot, remove)));
        var planes = new HBox(10, field("Z slice", z), field("Timepoint", t));
        var sources = workflow ? new VBox(7, source) : new VBox(7, source, new HBox(7, choose, current));
        var form = new VBox(11, sources, list, field("Objects", objects), field("Plot type", chart),
                observations, statistic, xField, yField, rule, scale, hint, designBox, grouping, classField, groupField, binField, planes, mapOptions, field("Title (optional)", title));
        form.setPadding(new Insets(13));
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setMinWidth(310);

        Runnable update = () -> {
            var plot = chart.getValue();
            ((Label)xField.getChildren().getFirst()).setText(plot.needsY() ? "X measurement" : "Measurement");
            visible(observations,plot.distribution());
            visible(designBox,plot==InteractiveCharts.Plot.SUPERPLOT);
            ((Label)statistic.getChildren().getFirst()).setText(plot==InteractiveCharts.Plot.TIME?"Time series statistic":"Bar height");
            var u=unit.getValue();
            boolean share=plot.positivity() || plot.distribution() && u==InteractiveCharts.Unit.IMAGE_POSITIVE;
            visible(rule,share);
            visible(scale,plot.hasAxis());
            ((Label)scale.getChildren().getFirst()).setText(plot.positivity()?"Display as":"Y axis");
            var choices=share?List.of(InteractiveCharts.Axis.PERCENT,InteractiveCharts.Axis.FRACTION)
                    :plot.distribution() && u==InteractiveCharts.Unit.IMAGE_COUNT?List.of(InteractiveCharts.Axis.LINEAR,InteractiveCharts.Axis.LOG)
                    :List.of(InteractiveCharts.Axis.values());
            if(!axis.getItems().equals(choices)){
                axis.getItems().setAll(choices);
                axis.setValue(choices.getFirst());
            }
            hint.setText(plot==InteractiveCharts.Plot.SUPERPLOT
                    ?"Dots show objects or fields. Diamonds are technical replicates. Large circles are independent replicates. Each level has equal weight. Missing technical IDs use HCS well or image."
                    :plot.distribution() && u==InteractiveCharts.Unit.OBJECT
                    ?"For 0/1 data choose Per image · share meeting threshold. A box can collapse when the quartiles coincide."
                    :plot.distribution()?"Each dot represents one image. Images have equal weight."
                    :plot==InteractiveCharts.Plot.POSITIVE?"Bars pool measured objects. Each dot represents one image."
                    :plot==InteractiveCharts.Plot.HISTOGRAM?"Percentages and fractions use the total within each group."
                    :plot==InteractiveCharts.Plot.BAR && summary.getValue()==InteractiveCharts.Summary.COUNT?"Shares use the total object count across groups."
                    :"Percentage and fraction require values from 0 to 1. Log requires positive values.");
            visible(hint,plot.hasAxis());
            visible(grouping, plot!=InteractiveCharts.Plot.PLATE_POSITIVE && plot!=InteractiveCharts.Plot.AUTOCORRELATION && plot!=InteractiveCharts.Plot.SUPERPLOT);
            visible(xField, InteractiveCharts.Settings.needsX(plot, summary.getValue(),u));
            visible(yField, plot.needsY());
            visible(mapOptions, plot == InteractiveCharts.Plot.SPATIAL);
            visible(statistic, plot == InteractiveCharts.Plot.BAR || plot == InteractiveCharts.Plot.TIME);
            visible(binField, plot.usesBins());
            ((Label)binField.getChildren().getFirst()).setText(plot==InteractiveCharts.Plot.AUTOCORRELATION?"Maximum lag (frames)":"Bins");
            if(plot==InteractiveCharts.Plot.AUTOCORRELATION){
                hint.setText("Uses the frame mean per image and requires a complete, equally spaced series.");
                visible(hint,true);
            }
            visible(planes, plot == InteractiveCharts.Plot.SPATIAL);
        };
        unit.valueProperty().addListener((o,b,v)->update.run());
        chart.valueProperty().addListener((obs, before, after) -> update.run());
        summary.valueProperty().addListener((obs, before, after) -> update.run());
        objects.valueProperty().addListener((obs, before, after) -> refreshSource());

        output = new OutputPane(stage, gui, executor, status::setText);
        output.hideEmptyImages();
        output.begin("Add plots, then generate them to preview and save PNG, SVG and CSV.");
        plots.getSelectionModel().selectedItemProperty().addListener((obs, previousPlot, currentPlot) -> {
            if (currentPlot != null) {
                applyPlot(currentPlot);
                selectPlot(currentPlot);
            }
        });
        if (archive != null) stage.setOnShown(event -> loadWorkflowResults(archive));
        var divided = new SplitPane(scroll, output);
        divided.setDividerPositions(0.35);
        var spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        var buttons = new HBox(8, status, spacer, stop, generate);
        if (workflow) {
            var cancel = CiUi.button("Cancel");
            cancel.setOnAction(event -> stage.hide());
            buttons.getChildren().addAll(cancel, save);
        }
        buttons.setAlignment(Pos.CENTER_RIGHT);
        buttons.setPadding(new Insets(12));
        generate.getStyleClass().add("analysis-run");
        generate.setId("interactive-generate");
        generate.setTooltip(new Tooltip("Preview edited settings or regenerate the saved plot list."));
        stop.setOnAction(event -> { if (running != null) running.cancel(); });
        stop.setDisable(true);
        generate.setOnAction(event -> start());
        save.setOnAction(event -> {
            try {
                settings = new JsonObject();
                settings.add("plots", InteractiveCharts.JSON.toJsonTree(plotsToRun()));
                stage.hide();
            } catch (IllegalArgumentException error) { status.setText(error.getMessage()); }
        });
        var root = new BorderPane(divided, header, null, buttons, null);
        root.getStyleClass().add("ci-analysis");
        var screens = Screen.getScreensForRectangle(owner.getX() + owner.getWidth() / 2,
                owner.getY() + owner.getHeight() / 2, 1, 1);
        var screen = screens.isEmpty() ? Screen.getPrimary() : screens.getFirst();
        var scene = new Scene(root, 1050, Math.min(900, screen.getVisualBounds().getHeight() - 55));
        scene.getStylesheets().add(InteractiveAnalysisWindow.class.getResource("workspace.css").toExternalForm());
        stage.setScene(scene);
        root.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("dark"),
                qupath.lib.gui.prefs.QuPathStyleManager.getStyleColorScheme() == javafx.application.ColorScheme.DARK);
        apply(previous);
        update.run();
        refreshSource();
        gui.imageDataProperty().addListener(viewerChanged);
        stage.setOnHidden(event -> {
            gui.imageDataProperty().removeListener(viewerChanged);
            if (running != null) running.cancel();
            output.clear();
            executor.shutdown();
        });
    }

    private void apply(JsonObject previous) {
        if (previous != null && !previous.isEmpty()) {
            plots.getItems().setAll(InteractiveCharts.settings(previous));
            plots.getSelectionModel().selectFirst();
        } else if (gui.getViewer() != null && gui.getViewer().getImageData() != null) {
            z.getValueFactory().setValue(1 + gui.getViewer().getZPosition());
            t.getValueFactory().setValue(1 + gui.getViewer().getTPosition());
        }
    }

    private void applyPlot(InteractiveCharts.Settings saved) {
            objects.setValue(saved.annotations() ? Objects.ANNOTATIONS : Objects.DETECTIONS);
            chart.setValue(saved.plot());
            group.setValue(saved.group());
            summary.setValue(saved.summary());
            var d=saved.design()==null?InteractiveCharts.Design.defaults():saved.design();
            conditionKey.setValue(d.conditionKey());biologicalKey.setValue(d.biologicalKey());technicalKey.setValue(d.technicalKey());
            designRows=d.rows();
            unit.setValue(saved.unit());
            axis.setValue(saved.axis());
            threshold.setText(saved.threshold().toString());
            comparison.setValue(saved.comparison());
            setMeasurement(x, saved.x());
            setMeasurement(y, saved.y());
            title.setText(saved.title());
            bins.getValueFactory().setValue(saved.bins());
            z.getValueFactory().setValue(saved.z());
            t.getValueFactory().setValue(saved.t());
            lut.setValue(saved.lut());
            displayMin.setText(saved.displayMin() == null ? "" : saved.displayMin().toString());
            displayMax.setText(saved.displayMax() == null ? "" : saved.displayMax().toString());
            opacity.setValue(saved.opacity() * 100);
            excludeOutside.setSelected(saved.excludeOutside());
            allClasses.setSelected(saved.classes().isEmpty());
            setChoices(classes, List.copyOf(classes.getItems()), saved.classes());
            allGroups.setSelected(saved.imageGroups().isEmpty());
            setChoices(imageGroups, List.copyOf(imageGroups.getItems()), saved.imageGroups());
    }

    private void editPlots(boolean update) {
        try {
            var plot = read();
            if (update) plots.getItems().set(plots.getSelectionModel().getSelectedIndex(), plot);
            else {
                if (plots.getItems().size() == InteractiveCharts.MAX_PLOTS)
                    throw new IllegalArgumentException("Use at most " + InteractiveCharts.MAX_PLOTS + " plots.");
                plots.getItems().add(plot);
                plots.getSelectionModel().selectLast();
            }
            status.setText("");
        } catch (IllegalArgumentException error) { status.setText(error.getMessage()); }
    }

    private List<InteractiveCharts.Settings> plotsToRun() {
        return plots.getItems().isEmpty() ? List.of(read()) : List.copyOf(plots.getItems());
    }

    private void chooseImages() {
        var project = gui.getProject();
        if (project == null) {
            status.setText("Open a QuPath project to choose multiple images.");
            return;
        }
        CiUi.chooseImages(gui, stage, project.getImageList(), project == selectedProject ? selected : List.of(),
                "Interactive Analysis", "Move the images to analyze to the right-hand list.").ifPresent(images -> {
                    selectedProject = project;
                    selected = images;
                    refreshSource();
                });
    }

    private void refreshSource() {
        if (!workflow && gui.getProject() != selectedProject) selected = List.of();
        var entries = imageEntries();
        var keys=new java.util.TreeSet<>(List.of("Image group","Biological replicate","Technical replicate","HCS well","HCS plate","HCS replicate"));
        entries.forEach(e->keys.addAll(e.getMetadata().keySet()));
        for(var box:List.of(conditionKey,biologicalKey,technicalKey)){
            var val=box.getEditor().getText(); if(val==null || val.isBlank())val=box.getValue();
            box.getItems().setAll(keys);box.setValue(val);
        }
        var example = workflow ? workflowImage : entries.isEmpty() ? gui.getImageData() : null;
        var project = gui.getProject();
        var availableGroups = entries.isEmpty()
                ? List.of(InteractiveCharts.groupLabel(AnalysisInput.imageGroup(
                        example == null || project == null ? null : project.getEntry(example))))
                : entries.stream().map(AnalysisInput::imageGroup).map(InteractiveCharts::groupLabel).distinct().toList();
        setChoices(imageGroups, availableGroups, List.copyOf(imageGroups.getSelectionModel().getSelectedItems()));
        if (workflow) {
            source.setText(entries.isEmpty() ? "Run the workflow to see the measurements from the connected steps."
                    : entries.size() + (entries.size() == 1 ? " image" : " images") + " from the workflow");
        } else {
            source.setText(entries.isEmpty() ? (example == null ? "Open an image or choose project images."
                    : "Current image · " + gui.getDisplayedImageName(example)) : entries.size() + " saved project image(s)");
        }
        boolean annotations = objects.getValue() == Objects.ANNOTATIONS;
        if (entries.isEmpty()) {
            setColumns(InteractiveCharts.numericNames(example, annotations));
            setChoices(classes, InteractiveCharts.classNames(example, annotations), selectedClasses());
        } else {
            executor.execute(() -> {
                try {
                    var names = new java.util.TreeSet<String>();
                    var labels = new java.util.TreeSet<String>();
                    for (var entry : entries) {
                        try (var data = entry.readImageData()) {
                            names.addAll(InteractiveCharts.numericNames(data, annotations));
                            labels.addAll(InteractiveCharts.classNames(data, annotations));
                        }
                    }
                    javafx.application.Platform.runLater(() -> {
                        if (stage.isShowing() && imageEntries().equals(entries)
                                && annotations == (objects.getValue() == Objects.ANNOTATIONS)) {
                            setColumns(List.copyOf(names));
                            setChoices(classes, List.copyOf(labels), selectedClasses());
                        }
                    });
                } catch (Exception error) {
                    javafx.application.Platform.runLater(() -> { if (stage.isShowing()) status.setText(ScriptJob.describe(error)); });
                }
            });
        }
    }

    private List<ProjectImageEntry<BufferedImage>> imageEntries() {
        return workflow ? workflowInputs : selected;
    }

    private void setColumns(List<String> columns) {
        var oldX = x.getEditor().getText();
        var oldY = y.getEditor().getText();
        x.getItems().setAll(columns);
        y.getItems().setAll(columns);
        setMeasurement(x, oldX.isBlank() && !columns.isEmpty() ? columns.getFirst() : oldX);
        setMeasurement(y, oldY.isBlank() && columns.size() > 1 ? columns.get(1) : oldY);
    }

    private static void setMeasurement(ComboBox<String> axis, String measurement) {
        axis.setValue(measurement);
        axis.getEditor().setText(measurement);
    }

    private List<String> selectedClasses() {
        return List.copyOf(classes.getSelectionModel().getSelectedItems());
    }

    private static VBox filter(String label, String id, CheckBox all, ListView<String> list) {
        list.setId("interactive-" + id);
        all.setId("interactive-all-" + id);
        all.setSelected(true);
        list.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        list.setPrefHeight(90);
        list.setTooltip(new Tooltip("Hold Ctrl or Shift to select multiple items."));
        list.disableProperty().bind(all.selectedProperty());
        return field(label, new VBox(4, all, list));
    }

    private static void setChoices(ListView<String> list, List<String> names, List<String> selected) {
        var combined = new java.util.TreeSet<>(names);
        combined.addAll(selected);
        list.getItems().setAll(combined);
        list.getSelectionModel().clearSelection();
        for (var label : selected) list.getSelectionModel().select(label);
    }

    private InteractiveCharts.Settings read() {
        var picked = allClasses.isSelected() ? List.<String>of() : selectedClasses();
        if (!allClasses.isSelected() && picked.isEmpty())
            throw new IllegalArgumentException("Select classifications or enable All classes.");
        var groups = allGroups.isSelected() ? List.<String>of()
                : List.copyOf(imageGroups.getSelectionModel().getSelectedItems());
        if (!allGroups.isSelected() && groups.isEmpty())
            throw new IllegalArgumentException("Select image groups or enable All image groups.");
        boolean spatial = chart.getValue() == InteractiveCharts.Plot.SPATIAL;
        if (spatial && x.getEditor().getText().isBlank()) throw new IllegalArgumentException("Select a measurement.");
        double cutoff=0;
        if(chart.getValue().positivity() || chart.getValue().distribution() && unit.getValue()==InteractiveCharts.Unit.IMAGE_POSITIVE){
            try{cutoff=Double.parseDouble(threshold.getText().strip().replace(',','.'));}
            catch(NumberFormatException ex){throw new IllegalArgumentException("Enter a numeric threshold.");}
        }
        return new InteractiveCharts.Settings(chart.getValue(), objects.getValue() == Objects.ANNOTATIONS,
                x.getEditor().getText(), y.getEditor().getText(), group.getValue(), summary.getValue(),
                bins.getValue(), title.getText(), z.getValue(), t.getValue(), picked, lut.getValue(),
                spatial ? displayValue(displayMin) : null, spatial ? displayValue(displayMax) : null,
                excludeOutside.isSelected(), opacity.getValue() / 100, groups,unit.getValue(),axis.getValue(),comparison.getValue(),cutoff,chart.getValue()==InteractiveCharts.Plot.SUPERPLOT?design():null);
    }

    private static ComboBox<String> metadataChoice(String value){
        var box=new ComboBox<String>();
        box.setEditable(true);box.setMaxWidth(Double.MAX_VALUE);box.setValue(value);
        box.setPromptText(value);return box;
    }
    private InteractiveCharts.Design design(){
        return new InteractiveCharts.Design(conditionKey.getEditor().getText(),biologicalKey.getEditor().getText(),
                technicalKey.getEditor().getText(),designRows);
    }
    private void editDesign(){
        try{
            var entries=imageEntries();
            if(entries.isEmpty())throw new IllegalArgumentException("Choose project images first or run the workflow to collect field metadata.");
            var design=design();
            var dlg=CiUi.<ButtonType>dialog();
            dlg.initOwner(stage);dlg.setTitle("SuperPlot · Experiment design");
            var pane=dlg.getDialogPane();
            var header=new Label("Experiment design", CIAnalysisExtension.Icon.view(24));
            header.getStyleClass().add("analysis-section-title");
            var head=new HBox(10,header,CiGuide.help("interactive-analysis"));
            head.setPadding(new Insets(10));head.setAlignment(Pos.CENTER_LEFT);pane.setHeader(head);
            pane.getButtonTypes().addAll(ButtonType.CANCEL,ButtonType.OK);
            var grid=new javafx.scene.layout.GridPane();grid.setVgap(6);grid.setHgap(9);grid.setPadding(new Insets(8));
            var nameColumn=new javafx.scene.layout.ColumnConstraints();
            nameColumn.setHgrow(Priority.ALWAYS);grid.getColumnConstraints().add(nameColumn);
            for(int i=0;i<3;i++){
                var column=new javafx.scene.layout.ColumnConstraints(110,150,260);
                column.setHgrow(Priority.ALWAYS);grid.getColumnConstraints().add(column);
            }
            grid.addRow(0,new Label("Project image"),new Label("Condition"),new Label("Biological ID"),new Label("Technical ID"));
            var rows=new java.util.LinkedHashMap<String,List<TextField>>();
            if(entries.size()>500)throw new IllegalArgumentException("Choose metadata columns for more than 500 images.");
            int i=0;
            for(var entry:entries){
                var row=design.resolve(entry,entry.getImageName(),AnalysisInput.imageGroup(entry));
                var label=new Label(row.name());label.setMaxWidth(265);label.setTooltip(new Tooltip(row.name()));
                var controls=List.of(new TextField(row.condition()),new TextField(row.biological()),new TextField(row.technical()));
                rows.put(entry.getID(),controls);
                controls.forEach(input->input.setPrefColumnCount(12));
                grid.addRow(++i,label,controls.get(0),controls.get(1),controls.get(2));
            }
            var help=new Label("Use one biological ID per independent sample. Reuse its technical ID for multiple fields of one well. Changes are saved with this plot only.");
            help.setWrapText(true);help.setMaxWidth(720);
            var reset=CiUi.button("Use metadata");
            reset.setOnAction(e->{
                var clean=new InteractiveCharts.Design(design.conditionKey(),design.biologicalKey(),design.technicalKey(),null);
                entries.forEach(entry->{
                    var val=clean.resolve(entry,entry.getImageName(),AnalysisInput.imageGroup(entry));var row=rows.get(entry.getID());
                    row.get(0).setText(val.condition());row.get(1).setText(val.biological());row.get(2).setText(val.technical());
                });
            });
            var scroller=new ScrollPane(grid);scroller.setFitToWidth(true);scroller.setPrefViewportHeight(Math.min(415,50+34*entries.size()));
            scroller.setPrefViewportWidth(Math.min(770,Screen.getPrimary().getVisualBounds().getWidth()*.75));
            var warn=new Label();warn.setWrapText(true);
            pane.setContent(new VBox(10,help,reset,scroller,warn));
            var ok=(Button)pane.lookupButton(ButtonType.OK);ok.setText("Apply");ok.setGraphic(CiUi.iconFor("Save"));ok.setAccessibleText("Apply");ok.setStyle("-fx-base: #176d64;");
            ok.addEventFilter(javafx.event.ActionEvent.ACTION,e->{
                for(var row:rows.values())if(row.get(0).getText().isBlank()||row.get(1).getText().isBlank()){
                    e.consume();warn.setText("Fill the condition and biological replicate ID for each image.");return;
                }
            });
            dlg.setOnShown(e->((Stage)pane.getScene().getWindow()).getIcons().setAll(stage.getIcons()));
            dlg.setResizable(true);
            if(dlg.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK){
                var overrides=new java.util.LinkedHashMap<String,InteractiveCharts.Replicate>();
                var clean=new InteractiveCharts.Design(design.conditionKey(),design.biologicalKey(),design.technicalKey(),null);
                for(var entry:entries){
                    var row=rows.get(entry.getID());
                    var rep=new InteractiveCharts.Replicate(entry.getImageName(),row.get(0).getText().strip(),row.get(1).getText().strip(),row.get(2).getText().strip());
                    if(!rep.equals(clean.resolve(entry,entry.getImageName(),AnalysisInput.imageGroup(entry)))) overrides.put(entry.getID(),rep);
                }
                designRows=java.util.Map.copyOf(overrides);
                var index=plots.getSelectionModel().getSelectedIndex();
                if(index>=0 && plots.getItems().get(index).plot()==InteractiveCharts.Plot.SUPERPLOT){
                    var old=plots.getItems().get(index);
                    var spec=InteractiveCharts.JSON.toJsonTree(old).getAsJsonObject();
                    spec.add("design",InteractiveCharts.JSON.toJsonTree(design()));
                    plots.getItems().set(index,InteractiveCharts.JSON.fromJson(spec,InteractiveCharts.Settings.class));
                    plots.getSelectionModel().select(index);
                }
            }
        }catch(IllegalArgumentException ex){status.setText(ex.getMessage());}
    }

    private static Double displayValue(TextField field) {
        if (field.getText().isBlank()) return null;
        try { return Double.valueOf(field.getText().strip()); }
        catch (NumberFormatException error) { throw new IllegalArgumentException("Enter numeric display limits or leave them blank."); }
    }

    private void loadWorkflowResults(Path archive) {
        status.setText("Loading the last workflow results…");
        executor.execute(() -> {
            try {
                var loaded = ArchivedResults.load(archive);
                Platform.runLater(() -> {
                    if (!stage.isShowing() || previewStarted) {
                        Thread.ofVirtual().start(loaded.results()::close);
                        return;
                    }
                    display(loaded.results(), loaded.text(), "Last workflow run", plots.getSelectionModel().getSelectedItem());
                    status.setText("");
                });
            } catch (IOException error) {
                Platform.runLater(() -> {
                    if (stage.isShowing() && !previewStarted)
                        status.setText("Could not load workflow results: " + ScriptJob.describe(error));
                });
            }
        });
    }

    private void display(AnalysisResults result, String log, String label, InteractiveCharts.Settings selected) {
        displayedPlots = AnalysisResults.array(result.provenance().request(), "charts").asList().stream()
                .map(chart -> chart.getAsJsonObject().getAsJsonObject("config").deepCopy())
                .map(config -> {
                    if (!config.has("imageGroups")) config.add("imageGroups", new com.google.gson.JsonArray());
                    return (JsonElement)config;
                }).toList();
        output.begin(label);
        output.log(log);
        output.complete(result, label);
        selectPlot(selected);
    }

    private void selectPlot(InteractiveCharts.Settings settings) {
        if (settings == null) return;
        var index = displayedPlots.indexOf(InteractiveCharts.JSON.toJsonTree(settings));
        if (index >= 0) output.selectPlot(String.format(Locale.ROOT, "plot-%02d", index + 1));
    }

    private void start() {
        if (running != null) return;
        try {
            var current = read();
            boolean previewOnly = !plots.getItems().contains(current);
            var config = previewOnly ? List.of(current) : List.copyOf(plots.getItems());
            var project = gui.getProject();
            var entries = List.copyOf(imageEntries());
            AnalysisInput live = null;
            if (entries.isEmpty()) {
                live = workflow ? AnalysisInput.fromExample(project, workflowImage, config.getFirst().annotations())
                        : AnalysisInput.fromViewer(gui, config.stream().anyMatch(InteractiveCharts.Settings::annotations),
                                config.stream().anyMatch(plot -> !plot.annotations()), false, true);
            }
            var preview = live;
            var python = AnalysisWindow.preferredExecutable(ScriptLanguage.PYTHON);
            var job = new ScriptJob();
            running = job;
            previewStarted = true;
            generate.setDisable(true);
            save.setDisable(true);
            stop.setDisable(false);
            status.setText("Generating plot…");
            var task = new Task<AnalysisResults>() {
                @Override protected AnalysisResults call() throws Exception {
                    return InteractiveCharts.generate(config, project, entries, preview, job, python, (ratio, message) -> {});
                }
            };
            task.setOnSucceeded(event -> {
                finish();
                var result = task.getValue();
                if (stage.isShowing()) {
                    display(result, job.logText(), previewOnly ? "Plot preview" : "Interactive analysis", current);
                    var ready = result.items().stream().filter(item -> item.kind() == AnalysisResults.Kind.PLOT).count();
                    status.setText(ready + (ready == 1 ? " plot ready" : " plots ready"));
                } else result.close();
            });
            task.setOnFailed(event -> {
                finish();
                if (stage.isShowing()) status.setText(ScriptJob.describe(task.getException()));
            });
            Thread.ofVirtual().name("ci-interactive-chart-run").start(task);
        } catch (IOException | IllegalArgumentException error) {
            status.setText(error.getMessage());
        }
    }

    private void finish() {
        running = null;
        generate.setDisable(false);
        save.setDisable(false);
        stop.setDisable(true);
    }

    private static <T> ComboBox<T> choices(T[] values) {
        var control = new ComboBox<T>();
        control.getItems().setAll(values);
        control.getSelectionModel().selectFirst();
        control.setMaxWidth(Double.MAX_VALUE);
        return control;
    }

    private static VBox field(String name, javafx.scene.Node input) {
        var label = new Label(name);
        label.setLabelFor(input);
        return new VBox(4, label, input);
    }

    private static void visible(javafx.scene.Node node, boolean value) {
        node.setVisible(value);
        node.setManaged(value);
    }
}
