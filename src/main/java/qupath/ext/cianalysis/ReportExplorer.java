package qupath.ext.cianalysis;

import javafx.application.Platform;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Stage;
import javafx.stage.Window;
import qupath.lib.gui.QuPathGUI;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Drill down from a well to a field or from a flagged link to its image frame. */
final class ReportExplorer {
    private static final int LIMIT = 50_000;
    private static final String DASH = "–";

    static void show(ReportEngine.Type type, QuPathGUI gui, Window owner, Path archive) {
        show(type, gui, owner, archive, null);
    }

    static void show(ReportEngine.Type type, QuPathGUI gui, Window owner, Path archive, RunFiles temporary) {
        var stage = new Stage();
        stage.initOwner(owner);
        stage.setTitle(type.label + " · Results");
        CIAnalysisExtension.Icon.apply(stage);
        var executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon(true).name("ci-report-reader").factory());
        var status = hint("Opening report…");
        var output = new OutputPane(stage, gui, executor, status::setText);
        var reportTab = new Tab("Plots, tables and files", output);
        var exploreTab = new Tab(type == ReportEngine.Type.PLATE ? "Explore wells" : "Review tracks");
        var tabs = new TabPane(exploreTab, reportTab);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        var close = CiUi.button("Close");
        close.setOnAction(e -> stage.close());
        close.setCancelButton(true);
        var bar = new HBox(10, status, spacer(), close);
        bar.getStyleClass().add("analysis-execution");
        var title = new Label(type.label, CIAnalysisExtension.Icon.view(29));
        title.setGraphicTextGap(9);
        title.getStyleClass().add("analysis-title");
        var header = new HBox(8, title, spacer(), CiGuide.help(type.slug));
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("analysis-header");
        var root = new BorderPane(tabs, header, null, bar, null);
        ReportWindow.layout(stage, owner, root, 1050, 715);
        stage.setOnHidden(event -> {
            output.clear();
            executor.shutdown();
        });
        stage.show();
        executor.execute(() -> {
            try {
                var loaded = ArchivedResults.load(archive);
                var tables = new LinkedHashMap<String, List<Map<String, String>>>();
                String issue = null;
                try {
                    for (var item : loaded.results().items()) {
                        if (item.kind() != AnalysisResults.Kind.TABLE || item.path() == null) continue;
                        var name = item.path().getFileName().toString();
                        if (List.of("wells.csv", "fields-data.csv", "Tracks.csv", "Observations.csv", "Track-quality.csv").contains(name))
                            tables.put(name, rows(item.path()));
                    }
                } catch (Exception e) { issue = ScriptJob.describe(e); }
                String error = issue;
                Platform.runLater(() -> {
                    if (!stage.isShowing()) {
                        Thread.ofVirtual().start(loaded.results()::close);
                        return;
                    }
                    output.log(loaded.text());
                    output.complete(loaded.results(), type.label);
                    try {
                        if (error != null) throw new IOException(error);
                        var main = type == ReportEngine.Type.PLATE ? "wells.csv" : "Tracks.csv";
                        if (!tables.containsKey(main)) throw new IOException("No review table in this report.");
                        var request = loaded.results().provenance().request();
                        var settings = AnalysisResults.object(request, "report_settings");
                        String metric = switch (ReportEngine.string(settings, "statistic", "POSITIVE")) {
                            case "COUNT" -> "Measured";
                            case "MEAN" -> "Mean";
                            case "MEDIAN" -> "Median";
                            default -> "Positive %";
                        };
                        exploreTab.setContent(type == ReportEngine.Type.PLATE
                                ? plate(gui, tables, status::setText, metric)
                                : tracks(gui, tables, status::setText));
                        status.setText(tables.values().stream().anyMatch(t -> t.size() >= LIMIT)
                                ? "Review shows up to 50,000 rows per table. Export the complete tables from Plots, tables and files."
                                : "Ready");
                    } catch (Exception e) {
                        tabs.getTabs().remove(exploreTab);
                        status.setText("Open the output tables to review this run. " + ScriptJob.describe(e));
                    }
                });
            } catch (Exception ex) {
                Platform.runLater(() -> status.setText("Could not open results. " + ScriptJob.describe(ex)));
            } finally {
                if (temporary != null) temporary.close();
            }
        });
    }

    private static List<Map<String, String>> rows(Path file) throws IOException {
        var result = new ArrayList<Map<String, String>>();
        try (var reader = new DelimitedText.Reader(file, ',')) {
            var names = reader.header();
            for (List<String> row; result.size() < LIMIT && (row = reader.next()) != null;) {
                DelimitedText.requireWidth(names, row, reader.record);
                var data = new LinkedHashMap<String, String>();
                for (int i = 0; i < row.size(); i++) data.put(names.get(i), row.get(i));
                result.add(data);
            }
        }
        return result;
    }

    private static Node plate(QuPathGUI gui, Map<String, List<Map<String, String>>> tables,
                              Consumer<String> message, String response) {
        var wells = tables.get("wells.csv");
        var fields = tables.get("fields-data.csv");
        var plates = picker(wells, "Plate");
        var metrics = new ComboBox<String>();
        var candidates = List.of("Response", "Measured", "Response Z", "Count Z", "Reference delta",
                "Control range %", "Area outliers %", "Median marker", "Median area", "Assigned per object");
        for (String metric : candidates)
            if (wells.stream().anyMatch(w -> Double.isFinite(number(w, metric)))) metrics.getItems().add(metric);
        metrics.getSelectionModel().selectFirst();
        var note = hint("Select a well to see the individual fields.");
        var ranking = hint("");
        var qc = new CheckBox("Dim flagged wells and omit them from ranking");
        qc.setSelected(true);
        var grid = new GridPane();
        grid.setHgap(4);
        grid.setVgap(4);
        grid.setPadding(new Insets(10));
        var details = heading("Fields");
        var table = table("Field", "Measured", "Response", "Median marker", "Median area");
        var open = CiUi.button("Open field");
        open.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());
        open.setOnAction(e -> navigate(gui, table.getSelectionModel().getSelectedItem(), message));
        var right = new VBox(10, details, note, table, open);
        right.setPadding(new Insets(12));
        VBox.setVgrow(table, Priority.ALWAYS);
        var scroll = new ScrollPane(grid);
        var selected = new String[]{""};
        Runnable render = () -> {
            String metric = metrics.getValue();
            var records = wells.stream().filter(row -> plates.getValue().equals(row.get("Plate"))).toList();
            var bounds = records.stream().mapToDouble(row -> number(row, metric)).filter(Double::isFinite).summaryStatistics();
            grid.getChildren().clear();
            var highest = records.stream().filter(r -> "Sample".equals(r.get("Role")))
                    .filter(r -> !qc.isSelected() || "Pass".equals(r.get("QC")))
                    .filter(r -> Double.isFinite(number(r, metric)))
                    .sorted(Comparator.comparingDouble((Map<String, String> r) -> number(r, metric)).reversed())
                    .limit(3).map(r -> r.get("Well") + "  " + display(r.get(metric))).toList();
            ranking.setText(highest.isEmpty() ? "No samples to rank." : "Highest samples    " + String.join("     /     ", highest));
            var rowNames = records.stream().map(v -> v.get("Well").replaceAll("\\d+", ""))
                    .distinct().sorted(Comparator.comparingInt(String::length).thenComparing(String::compareTo)).toList();
            var colNames = records.stream().map(v -> Integer.parseInt(v.get("Well").replaceAll("[A-Z]+", ""))).distinct().sorted().toList();
            for (int i = 0; i < rowNames.size(); i++) grid.add(heading(rowNames.get(i)), 0, i + 1);
            for (int i = 0; i < colNames.size(); i++) {
                var label = hint(String.format(Locale.ROOT, "%02d", colNames.get(i)));
                label.setAlignment(Pos.CENTER);
                label.setMaxWidth(Double.MAX_VALUE);
                grid.add(label, i + 1, 0);
            }
            var group = new ToggleGroup();
            ToggleButton select = null;
            for (var row : records) {
                String well = row.get("Well");
                boolean flagged = !"Pass".equals(row.get("QC"));
                double v = number(row, metric);
                double t = bounds.getMax() > bounds.getMin() ? (v - bounds.getMin()) / (bounds.getMax() - bounds.getMin()) : .5;
                String fill = !Double.isFinite(v) || (qc.isSelected() && flagged) ? "#454b51" :
                        String.format(Locale.ROOT, "#%02x%02x%02x", 26, 57 + (int)(78*t), 68 + (int)(48*t));
                var cell = new ToggleButton((flagged ? "! " : "") + display(row.get(metric)));
                cell.setToggleGroup(group);
                cell.setAccessibleText(well + " · " + metric + " · " + display(row.get(metric)));
                cell.setTooltip(new Tooltip(well + " · " + row.get("Role") + "\n" + row.get("QC")));
                cell.setPrefSize(81, 49);
                cell.setMinSize(60, 38);
                String style = "-fx-background-color:" + fill + ";-fx-text-fill:white;-fx-background-radius:6;"
                        + "-fx-border-radius:5;-fx-border-width:2;-fx-border-color:";
                cell.setStyle(style + "transparent;");
                cell.selectedProperty().addListener((o, before, now) -> {
                    cell.setStyle(style + (now ? "#ffc77b;" : "transparent;"));
                    if (!now) return;
                    selected[0] = well;
                    details.setText(well + "   ·   " + row.get("Role") + "   ·   " + row.get("Field count") + " fields");
                    note.setText(response + "   " + display(row.get("Response")) + "     |     "
                            + row.get("Measured") + " measured     |     QC   " + row.get("QC"));
                    table.getItems().setAll(fields.stream().filter(field -> row.get("Plate").equals(field.get("Plate"))
                            && well.equals(field.get("Well"))).sorted(Comparator.comparingLong(ReportExplorer::fieldIndex)).toList());
                    table.getSelectionModel().selectFirst();
                });
                cell.setOnAction(e -> cell.setSelected(true));
                grid.add(cell, colNames.indexOf(Integer.parseInt(well.replaceAll("[A-Z]+", ""))) + 1,
                        rowNames.indexOf(well.replaceAll("\\d+", "")) + 1);
                if (select == null || well.equals(selected[0])) select = cell;
            }
            if (select != null) select.setSelected(true);
        };
        plates.setOnAction(e -> render.run());
        metrics.setOnAction(e -> render.run());
        qc.setOnAction(e -> render.run());
        render.run();
        var top = new FlowPane(10, 7, plates, metrics, qc);
        top.setPadding(new Insets(8, 12, 8, 12));
        var legend = new VBox(4, ranking, hint("Dark to light · low to high. ! indicates a QC flag."));
        legend.setPadding(new Insets(6, 0, 0, 0));
        var left = new BorderPane(scroll, null, null, legend, null);
        left.setPadding(new Insets(9));
        var split = new SplitPane(left, right);
        split.setDividerPositions(.44);
        return new BorderPane(split, top, null, null, null);
    }

    private static Node tracks(QuPathGUI gui, Map<String, List<Map<String, String>>> tables, Consumer<String> message) {
        var summary = tables.get("Tracks.csv");
        var obs = tables.get("Observations.csv");
        var review = tables.get("Track-quality.csv");
        var series = picker(summary, "Series");
        var image = hint("");
        var reviewOnly = new CheckBox("Tracks with review events only");
        var table = table("Track ID", "frames", "parent", "Review events", "Net displacement um", "Straightness");
        var events = table("Track ID", "Frame", "Review", "X um", "Y um");
        var positions = table("Frame", "Time s", "X um", "Y um", "Speed um per min", "Speed um per frame", "Direction deg");
        var caption = heading("Select a track");
        var jump = CiUi.button("Show frame");
        jump.disableProperty().bind(positions.getSelectionModel().selectedItemProperty().isNull());
        jump.setOnAction(e -> navigate(gui, positions.getSelectionModel().getSelectedItem(), message));
        var index = obs.stream().collect(java.util.stream.Collectors.groupingBy(
                row -> List.of(row.get("Series"), row.get("Track ID"))));
        Runnable refresh = () -> {
            String id = series.getValue();
            var items = summary.stream().filter(r -> id.equals(r.get("Series"))).toList();
            image.setText(items.getFirst().get("Image"));
            table.getItems().setAll(items.stream().filter(r -> !reviewOnly.isSelected() || number(r, "Review events") > 0).toList());
            events.getItems().setAll(review.stream().filter(r -> id.equals(r.get("Series")) && Boolean.parseBoolean(r.get("Retained"))).toList());
            table.getSelectionModel().selectFirst();
        };
        table.getSelectionModel().selectedItemProperty().addListener((o, before, row) -> {
            positions.getItems().clear();
            if (row == null) { caption.setText("Select a track"); return; }
            String track = row.get("Track ID");
            caption.setText("Track " + track + "   ·   " + row.get("frames") + " observations   ·   "
                    + display(row.get("path_um")) + " µm travelled");
            positions.getItems().setAll(index.getOrDefault(List.of(row.get("Series"), track), List.of()));
            positions.getSelectionModel().selectFirst();
        });
        events.getSelectionModel().selectedItemProperty().addListener((o, before, event) -> {
            if (event == null) return;
            table.getItems().stream().filter(t -> t.get("Track ID").equals(event.get("Track ID"))).findFirst().ifPresent(t -> {
                table.getSelectionModel().select(t);
                table.scrollTo(t);
            });
            positions.getItems().stream().filter(p -> p.get("Frame").equals(event.get("Frame"))).findFirst().ifPresent(p -> {
                positions.getSelectionModel().select(p);
                positions.scrollTo(p);
            });
        });
        series.setOnAction(e -> refresh.run());
        reviewOnly.setOnAction(e -> refresh.run());
        var left = new VBox(8, heading("Trajectories"), table);
        var right = new VBox(8, heading("Review events"), events, caption, positions, jump);
        left.setPadding(new Insets(10));
        right.setPadding(new Insets(10));
        for (TableView<?> t : List.of(table, events, positions)) {
            t.setPrefHeight(170);
            t.setMinHeight(65);
            VBox.setVgrow(t, Priority.ALWAYS);
        }
        var top = new FlowPane(10, 7, heading("Series"), series, image, reviewOnly);
        top.setPadding(new Insets(10, 12, 8, 12));
        var split = new SplitPane(left, right);
        split.setDividerPositions(.41);
        refresh.run();
        return new BorderPane(split, top, null, null, null);
    }

    private static long fieldIndex(Map<String, String> row) {
        try { return Long.parseLong(row.getOrDefault("Field", "").replaceFirst("^.*?([0-9]+)$", "$1")); }
        catch (NumberFormatException ignored) { return Long.MAX_VALUE; }
    }

    private static Region spacer() {
        var gap = new Region();
        HBox.setHgrow(gap, Priority.ALWAYS);
        return gap;
    }

    private static Label heading(String value) {
        var title = new Label(value);
        title.getStyleClass().add("analysis-section-title");
        title.setWrapText(true);
        return title;
    }

    private static Label hint(String value) {
        var label = new Label(value);
        label.setMinWidth(0);
        label.setWrapText(true);
        label.getStyleClass().add("analysis-muted");
        return label;
    }

    private static ComboBox<String> picker(List<Map<String, String>> data, String key) {
        var box = new ComboBox<String>();
        box.getItems().setAll(data.stream().map(r -> r.get(key)).distinct().toList());
        if (box.getItems().isEmpty()) throw new IllegalArgumentException("The selected report has no rows.");
        box.getSelectionModel().selectFirst();
        box.setMaxWidth(365);
        return box;
    }

    private static double number(Map<String, String> row, String name) {
        try { return Double.parseDouble(row.getOrDefault(name, "")); }
        catch (NumberFormatException ignored) { return Double.NaN; }
    }

    private static String display(String value) {
        if (value == null || value.isBlank()) return DASH;
        try {
            double n = Double.parseDouble(value);
            if (!Double.isFinite(n)) return DASH;
            if (n == Math.rint(n) && Math.abs(n) < 1e9) return Long.toString((long)n);
            return String.format(Locale.ROOT, "%.3g", n);
        } catch (NumberFormatException text) { return value; }
    }

    private static TableView<Map<String, String>> table(String... names) {
        var table = new TableView<Map<String, String>>();
        table.setPlaceholder(hint("No matching rows"));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        for (String name : names) {
            String title = switch (name) {
                case "Net displacement um" -> "Net µm";
                case "Review events" -> "Flags";
                case "Speed um per min" -> "µm/min";
                case "Speed um per frame" -> "µm/frame";
                case "Direction deg" -> "Angle °";
                case "Straightness" -> "Straight";
                default -> Character.toUpperCase(name.charAt(0)) + name.substring(1).replace(" um", " µm");
            };
            var col = new TableColumn<Map<String, String>, String>(title);
            col.setCellValueFactory(value -> new ReadOnlyStringWrapper(value.getValue().get(name)));
            col.setCellFactory(c -> new TableCell<>() {
                @Override protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(empty ? null : display(item));
                    setTooltip(empty || item == null ? null : new Tooltip(item));
                }
            });
            col.setComparator((a, b) -> {
                try { return Double.compare(Double.parseDouble(a), Double.parseDouble(b)); }
                catch (RuntimeException ignored) { return Objects.toString(a, "").compareTo(Objects.toString(b, "")); }
            });
            col.setMinWidth(Math.min(138, Math.max(51, title.length() * 7 + 15)));
            col.setPrefWidth(col.getMinWidth() + 10);
            table.getColumns().add(col);
        }
        return table;
    }

    private static void navigate(QuPathGUI gui, Map<String, String> row, Consumer<String> status) {
        if (row == null) return;
        var name = row.get("Image");
        if (gui.getProject() == null || name == null) {
            status.accept("Open the matching field project in QuPath first.");
            return;
        }
        var matches = gui.getProject().getImageList().stream()
                .filter(e -> name.equals(e.getImageName()))
                .filter(e -> !row.containsKey("Project Entry ID") || e.getID().equals(row.get("Project Entry ID")))
                .toList();
        if (matches.size() != 1) {
            status.accept("Select the original project for " + name + ". The name and ID must match.");
            return;
        }
        if (!gui.openImageEntry(matches.getFirst())) {
            status.accept("Could not open " + name + ".");
            return;
        }
        var viewer = gui.getViewer();
        if (viewer == null || viewer.getImageData() == null) return;
        if (row.containsKey("Frame")) {
            int frame = (int)number(row, "Frame") - 1;
            var server = viewer.getImageData().getServer();
            if (frame < 0 || frame >= server.nTimepoints()) { status.accept("Frame outside image range."); return; }
            viewer.setTPosition(frame);
            var pixel = server.getPixelCalibration();
            double x = number(row, "X um") / pixel.getPixelWidthMicrons();
            double y = number(row, "Y um") / pixel.getPixelHeightMicrons();
            if (Double.isFinite(x) && Double.isFinite(y)) viewer.setCenterPixelLocation(x, y);
        }
        status.accept("Opened " + name);
    }

    private ReportExplorer() {}
}
