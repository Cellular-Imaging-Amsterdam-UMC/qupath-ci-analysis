package qupath.ext.cianalysis;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import qupath.lib.color.ColorMaps;
import qupath.lib.roi.interfaces.ROI;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

final class MeasurementMaps {
    record Sample(ROI roi, String classification, double value) {}

    static void render(InteractiveCharts.Settings settings, AnalysisInput input, String imageName, int imageIndex,
            List<Sample> objects, Path folder, Path root, JsonArray results, ScriptJob job)
            throws IOException, InterruptedException {
        var lut = ColorMaps.getColorMaps().get(settings.lut());
        double start = settings.displayMin() == null
                ? objects.stream().mapToDouble(Sample::value).min().orElseThrow() : settings.displayMin();
        double end = settings.displayMax() == null
                ? objects.stream().mapToDouble(Sample::value).max().orElseThrow() : settings.displayMax();
        if (start == end) {
            double padding = Math.max(0.5, Math.abs(start) * 0.0001);
            start -= padding;
            end += padding;
        }
        var groups = new LinkedHashMap<String, List<Sample>>();
        for (var object : objects) {
            var key = switch (settings.group()) {
                case CLASS, GROUP_CLASS -> object.classification();
                default -> "";
            };
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(object);
        }
        var background = folder.resolve("background-" + imageIndex + ".png");
        var request = new JsonObject();
        var plane = new JsonObject();
        plane.addProperty("z", settings.z() - 1);
        plane.addProperty("t", settings.t() - 1);
        request.add("region", plane);
        request.addProperty("legend", false);
        request.addProperty("scale_bar", false);
        var extent = OverlayRenderer.render(input, request, background, job);
        for (var group : groups.entrySet()) {
            job.checkCancelled();
            var canvas = ImageIO.read(background.toFile());
            double scale = (double)extent.getWidth() / canvas.getWidth();
            var graphics = canvas.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                graphics.scale(canvas.getWidth() / (double)extent.getWidth(), canvas.getHeight() / (double)extent.getHeight());
                graphics.setStroke(new BasicStroke((float)(1.15 * scale)));
                for (var object : group.getValue()) {
                    job.checkCancelled();
                    if (settings.excludeOutside() && (object.value() < Math.min(start, end)
                            || object.value() > Math.max(start, end))) continue;
                    int rgb = lut.getColor(object.value(), start, end);
                    int alpha = (int)Math.round(settings.opacity() * 255);
                    graphics.setColor(new Color((rgb >>> 16) & 255, (rgb >>> 8) & 255, rgb & 255, alpha));
                    var roi = object.roi();
                    if (roi.isPoint()) {
                        for (var point : roi.getAllPoints())
                            graphics.fill(new Ellipse2D.Double(point.getX() - 2*scale, point.getY() - 2*scale, 4*scale, 4*scale));
                    } else if (roi.isArea()) {
                        graphics.fill(roi.getShape());
                    } else {
                        graphics.draw(roi.getShape());
                    }
                }
            } finally {
                graphics.dispose();
            }
            var output = folder.resolve("map-" + (results.size() + 1) + ".png");
            if (!ImageIO.write(canvas, "PNG", output.toFile())) throw new IOException("Could not encode the measurement map.");
            var info = new JsonObject();
            info.addProperty("index", imageIndex);
            info.addProperty("name", imageName);
            info.addProperty("group", group.getKey());
            info.addProperty("width", extent.getWidth());
            info.addProperty("height", extent.getHeight());
            info.addProperty("path", root.relativize(output).toString().replace('\\', '/'));
            info.addProperty("min", start);
            info.addProperty("max", end);
            var palette = new JsonArray();
            for (int color : ColorMaps.getColors(lut, 256, false))
                palette.add(String.format(java.util.Locale.ROOT, "#%06x", color & 0xFFFFFF));
            info.add("palette", palette);
            results.add(info);
        }
    }

    private MeasurementMaps() {}
}
