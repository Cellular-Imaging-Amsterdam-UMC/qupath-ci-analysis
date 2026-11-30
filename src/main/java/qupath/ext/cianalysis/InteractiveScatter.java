package qupath.ext.cianalysis;

import javafx.scene.Node;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.ScatterChart;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Tooltip;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class InteractiveScatter {
    private static final int ROW_LIMIT = 1_000;
    record Point(double x, double y, int row, String id) {}
    record Data(List<Point> points, boolean truncated) {}

    static Data read(AnalysisResults.Scatter scatter) throws IOException {
        try (var reader = new DelimitedText.Reader(scatter.path(), DelimitedText.outputSeparator(scatter.path()))) {
            var columns = reader.header();
            int xIndex = columns.indexOf(scatter.xColumn());
            int yIndex = columns.indexOf(scatter.yColumn());
            int idIndex = scatter.idColumn() == null ? -1 : columns.indexOf(scatter.idColumn());
            if (xIndex < 0 || yIndex < 0 || (scatter.idColumn() != null && idIndex < 0))
                throw new IOException("The scatter columns were not found in the result table.");
            var points = new ArrayList<Point>();
            int rowNumber = 0;
            for (List<String> row; (row = reader.next()) != null; rowNumber++) {
                if (rowNumber == ROW_LIMIT)
                    return new Data(List.copyOf(points), true);
                DelimitedText.requireWidth(columns, row, reader.record);
                try {
                    double x = Double.parseDouble(row.get(xIndex));
                    double y = Double.parseDouble(row.get(yIndex));
                    if (Double.isFinite(x) && Double.isFinite(y))
                        points.add(new Point(x, y, rowNumber, idIndex < 0 ? null : row.get(idIndex)));
                } catch (NumberFormatException ignored) {
                    // Missing and non-numeric pairs are absent from the preview.
                }
            }
            return new Data(List.copyOf(points), false);
        }
    }

    static ScatterChart<Number, Number> chart(AnalysisResults.Scatter scatter, Data data, Consumer<Point> clicked) {
        var x = new NumberAxis();
        var y = new NumberAxis();
        x.setForceZeroInRange(false);
        y.setForceZeroInRange(false);
        x.setLabel(scatter.xColumn());
        y.setLabel(scatter.yColumn());
        var chart = new ScatterChart<Number, Number>(x, y);
        chart.setId("analysis-interactive-chart");
        chart.setAnimated(false);
        chart.setLegendVisible(false);
        var series = new XYChart.Series<Number, Number>();
        for (var point : data.points()) {
            var item = new XYChart.Data<Number, Number>(point.x(), point.y());
            item.nodeProperty().addListener((property, before, node) -> {
                if (node != null)
                    connect(node, point, clicked);
            });
            series.getData().add(item);
        }
        chart.getData().add(series);
        return chart;
    }

    private static void connect(Node node, Point point, Consumer<Point> clicked) {
        node.setCursor(javafx.scene.Cursor.HAND);
        var tooltip = new Tooltip("Row " + (point.row() + 1) + "\n" + point.x() + " · " + point.y());
        Tooltip.install(node, tooltip);
        node.setOnMouseClicked(event -> {
            clicked.accept(point);
            event.consume();
        });
    }
}
