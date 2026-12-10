package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jfree.svg.SVGGraphics2D;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/** Reads the CI Analysis request and writes results from a QuPath Groovy script. */
public final class GroovyResults {
    private static final Color GREEN = new Color(35, 127, 106);
    private static final Color INK = new Color(35, 47, 45);
    private final Path directory;
    private final Path output;
    private final JsonObject request;
    private final List<Map<String, ?>> items = new ArrayList<>();

    public GroovyResults(String requestFile) throws IOException {
        var path = Path.of(requestFile).toAbsolutePath().normalize();
        directory = path.getParent();
        output = directory.resolve("output");
        request = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    public List<String> sources() {
        return List.copyOf(request.getAsJsonObject("sources").keySet());
    }

    public String preferredSource() {
        for (var candidate : List.of("detections", "annotations")) {
            if (request.getAsJsonObject("sources").has(candidate))
                return candidate;
        }
        return sources().getFirst();
    }

    public boolean hasImage() { return request.has("image"); }

    public record Table(List<String> columns, List<Map<String, String>> rows) {}

    public Table readTable(String source) throws IOException, InterruptedException {
        var entry = request.getAsJsonObject("sources").getAsJsonObject(source);
        if (entry == null)
            throw new IOException("Input " + source + " is unavailable. Check Input Preview.");
        var file = directory.resolve(entry.get("path").getAsString()).normalize();
        if (!file.startsWith(directory.resolve("input")))
            throw new IOException("Expected a file from the analysis input folder.");
        var rows = new ArrayList<Map<String, String>>();
        try (var reader = new DelimitedText.Reader(file, entry.get("delimiter").getAsString().charAt(0))) {
            var columns = reader.header();
            for (var values = reader.next(); values != null; values = reader.next()) {
                if (Thread.currentThread().isInterrupted())
                    throw new InterruptedException("Analysis stopped.");
                DelimitedText.requireWidth(columns, values, reader.record);
                var row = new LinkedHashMap<String, String>();
                for (int i = 0; i < columns.size(); i++)
                    row.put(columns.get(i), values.get(i));
                rows.add(row);
            }
            return new Table(List.copyOf(columns), List.copyOf(rows));
        }
    }

    public static double number(String value) {
        try {
            var parsed = Double.parseDouble(Objects.toString(value, ""));
            return Double.isFinite(parsed) ? parsed : Double.NaN;
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    public void table(String stem, String title, List<String> columns, Iterable<? extends List<?>> rows, String source)
            throws IOException {
        var path = stem + ".csv";
        try (var writer = DelimitedText.writer(outputFile(path))) {
            DelimitedText.writeRow(writer, columns, ',');
            long record = 1;
            for (var row : rows) {
                var values = row.stream().map(value -> Objects.toString(value, "")).toList();
                DelimitedText.requireWidth(columns, values, ++record);
                DelimitedText.writeRow(writer, values, ',');
            }
        }
        var result = result("table", title, path);
        if (source != null && columns.contains("Object ID")) {
            result.put("source", source);
            result.put("object_id_column", "Object ID");
        }
    }

    public void bars(String stem, String title, String label, Map<?, ? extends Number> values) throws IOException {
        var entries = values.entrySet().stream().limit(24).toList();
        if (entries.isEmpty())
            throw new IOException("There are no values to plot.");
        int height = 87 + entries.size() * 25;
        double min = Math.min(0, entries.stream().mapToDouble(e -> e.getValue().doubleValue()).min().orElse(0));
        double max = Math.max(0, entries.stream().mapToDouble(e -> e.getValue().doubleValue()).max().orElse(1));
        double range = max == min ? 1 : max - min;
        plot(stem, title, 800, height, g -> {
            int zero = 180 + (int) Math.round(530 * -min / range);
            for (int i = 0; i < entries.size(); i++) {
                int y = 52 + i * 25;
                var entry = entries.get(i);
                double number = entry.getValue().doubleValue();
                int end = 180 + (int) Math.round(530 * ((number - min) / range));
                g.setColor(GREEN);
                g.fillRect(Math.min(zero, end), y - 10, Math.abs(end - zero), 13);
                g.setColor(INK);
                g.drawString(shortLabel(entry.getKey()), 20, y + 1);
                var value = String.format(Locale.ROOT, "%.4g", number);
                int valueX = number < 0 ? Math.max(142, end - g.getFontMetrics().stringWidth(value) - 7) : end + 7;
                g.drawString(value, valueX, y + 1);
            }
            g.drawString(shortLabel(label), 180, height - 23);
        });
    }

    public Map<String, Object> scatter(String stem, String title, String xLabel, String yLabel,
                                       List<? extends Number> x, List<? extends Number> y) throws IOException {
        if (x.isEmpty() || x.size() != y.size())
            throw new IOException("Choose two numeric measurements with paired values.");
        double xMin = x.stream().mapToDouble(Number::doubleValue).min().orElseThrow();
        double yMin = y.stream().mapToDouble(Number::doubleValue).min().orElseThrow();
        double xMax = x.stream().mapToDouble(Number::doubleValue).max().orElseThrow();
        double yMax = y.stream().mapToDouble(Number::doubleValue).max().orElseThrow();
        double xRange = xMax == xMin ? 1 : xMax - xMin;
        double yRange = yMax == yMin ? 1 : yMax - yMin;
        return plot(stem, title, 800, 465, g -> {
            g.setColor(INK);
            g.drawLine(92, 378, 746, 378);
            g.drawLine(92, 55, 92, 378);
            g.drawString(shortLabel(xLabel), 333, 439);
            g.rotate(-Math.PI / 2);
            g.drawString(shortLabel(yLabel), -293, 24);
            g.rotate(Math.PI / 2);
            for (int i = 0; i <= 4; i++) {
                double position = i / 4.0;
                int px = 100 + (int) (634 * position);
                int py = 372 - (int) (310 * position);
                g.drawLine(px, 378, px, 384);
                g.drawString(String.format(Locale.ROOT, "%.3g", xMin + position * xRange), px - 14, 402);
                g.drawLine(86, py, 92, py);
                g.drawString(String.format(Locale.ROOT, "%.3g", yMin + position * yRange), 43, py + 4);
            }
            g.setColor(GREEN);
            for (int i = 0; i < x.size(); i++) {
                int px = 100 + (int) Math.round((x.get(i).doubleValue() - xMin) / xRange * 634);
                int py = 372 - (int) Math.round((y.get(i).doubleValue() - yMin) / yRange * 310);
                g.fillOval(px - 3, py - 3, 6, 6);
            }
        });
    }

    public void addResult(Map<String, ?> item) { items.add(item); }

    public void writeResults() throws IOException {
        Files.writeString(output.resolve("results.json"), new Gson().toJson(Map.of("version", 1, "items", items)));
    }

    private Map<String, Object> plot(String stem, String title, int width, int height, Consumer<Graphics2D> draw)
            throws IOException {
        var raster = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var png = raster.createGraphics();
        var svg = new SVGGraphics2D(width, height);
        try {
            for (var graphics : List.of(png, svg)) {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, width, height);
                graphics.setColor(INK);
                graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 17));
                graphics.drawString(title, 20, 26);
                graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
                draw.accept(graphics);
            }
            ImageIO.write(raster, "PNG", outputFile(stem + ".png").toFile());
            Files.writeString(outputFile(stem + ".svg"), svg.getSVGElement());
        } finally {
            png.dispose();
            svg.dispose();
        }
        var result = result("plot", title, stem + ".png");
        result.put("svg", stem + ".svg");
        return result;
    }

    private Map<String, Object> result(String kind, String title, String path) {
        var result = new LinkedHashMap<String, Object>();
        result.put("kind", kind);
        result.put("title", title);
        result.put("path", path);
        items.add(result);
        return result;
    }

    private Path outputFile(String name) throws IOException {
        var target = output.resolve(name).normalize();
        if (!output.equals(target.getParent()))
            throw new IOException("Use a filename in the analysis output folder.");
        return target;
    }

    private static String shortLabel(Object label) {
        var text = Objects.toString(label, "");
        return text.length() <= 24 ? text : text.substring(0, 23) + "…";
    }
}
