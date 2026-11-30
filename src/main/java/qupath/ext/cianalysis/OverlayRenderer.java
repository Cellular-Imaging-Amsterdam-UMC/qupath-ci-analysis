package qupath.ext.cianalysis;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import qupath.lib.gui.images.servers.RenderedImageServer;
import qupath.lib.gui.viewer.overlays.PathOverlay;
import qupath.lib.regions.ImageRegion;
import qupath.lib.regions.RegionRequest;
import qupath.lib.roi.interfaces.ROI;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

final class OverlayRenderer {
    private static final int MAX_SIDE = 2048;
    private static final int MAX_OVERLAYS = 10_000;

    static ImageRegion render(AnalysisInput input, JsonObject request, Path output, PythonJob job)
            throws IOException, InterruptedException {
        var image = input.image;
        if (image == null)
            throw new IOException("A QuPath image requires Current Image as the input source.");
        var crop = AnalysisResults.object(request, "region");
        var overlays = AnalysisResults.array(request, "overlays");
        var styles = readStyles(overlays);
        var keys = new LinkedHashSet<AnalysisInput.ObjectKey>();
        for (var style : styles)
            keys.add(style.key());
        AnalysisInput.ObjectKey annotation = null;
        if (crop.has("annotation_id")) {
            annotation = AnalysisInput.ObjectKey.parse("annotations", AnalysisResults.string(crop, "annotation_id", ""));
            keys.add(annotation);
        }
        var rois = input.regions(keys);
        if (rois.size() != keys.size())
            throw new IOException("An image request refers to an object without a captured ROI. Use IDs from the selected measurement sources.");
        var region = region(image, crop, annotation == null ? null : rois.get(annotation));
        boolean showLegend = AnalysisResults.flag(request, "legend", true);
        var classes = showLegend ? input.classifications(styles.stream().filter(style -> style.label() == null)
                .map(Style::key).toList()) : java.util.Map.<AnalysisInput.ObjectKey, String>of();
        var layers = new ArrayList<Layer>(styles.size());
        for (var style : styles) {
            var roi = rois.get(style.key());
            if (roi.getZ() == region.getZ() && roi.getT() == region.getT()) {
                var label = style.label() == null ? classes.getOrDefault(style.key(),
                        style.key().source().equals("annotations") ? "Annotations" : "Detections") : style.label();
                layers.add(new Layer(roi, style.color(), style.fill(), label));
            }
        }
        if (!styles.isEmpty() && layers.isEmpty())
            throw new IOException("The requested overlays are on a different Z or T plane.");
        job.checkCancelled();

        double downsample = Math.max(1.0, Math.max(region.getWidth(), region.getHeight()) / (double) MAX_SIDE);
        PathOverlay overlay = (graphics, tile, scale, data, complete) -> paint(layers, graphics, tile, scale, job);
        try (var server = new RenderedImageServer.Builder(image.data())
                .settings(image.settings()).layers(overlay).downsamples(downsample).build()) {
            var buffer = server.readRegion(RegionRequest.createInstance(server.getPath(), downsample, region));
            job.checkCancelled();
            if (buffer != null) {
                var calibration = image.data().getServer().getPixelCalibration();
                double pixelSize = AnalysisResults.flag(request, "scale_bar", true) && calibration.hasPixelSizeMicrons()
                        ? calibration.getPixelWidthMicrons() * region.getWidth() / buffer.getWidth() : Double.NaN;
                var legend = showLegend
                        ? layers.stream().filter(layer -> intersects(layer.roi(), region, 0))
                                .map(layer -> new ImageDecorations.Legend(layer.label(), layer.color())).distinct().toList()
                        : List.<ImageDecorations.Legend>of();
                ImageDecorations.draw(buffer, pixelSize, legend);
            }
            if (buffer == null || !ImageIO.write(buffer, "PNG", output.toFile()))
                throw new IOException("QuPath could not render the requested image.");
        } catch (IOException | InterruptedException error) {
            throw error;
        } catch (Exception error) {
            throw new IOException(PythonJob.describe(error), error);
        }
        return region;
    }

    private static List<Style> readStyles(JsonArray items) {
        if (items.size() > MAX_OVERLAYS)
            throw new IllegalArgumentException("An image can contain up to " + MAX_OVERLAYS + " overlay objects.");
        var styles = new ArrayList<Style>();
        for (var item : items) {
            var style = item.getAsJsonObject();
            var key = AnalysisInput.ObjectKey.parse(AnalysisResults.string(style, "source", "detections"),
                    AnalysisResults.string(style, "object_id", ""));
            var mode = AnalysisResults.string(style, "mode", "outline");
            if (!mode.equals("outline") && !mode.equals("fill"))
                throw new IllegalArgumentException("Overlay mode must be outline or fill.");
            var color = AnalysisResults.string(style, "color", "#41D69A");
            if (!color.matches("#[0-9a-fA-F]{6}"))
                throw new IllegalArgumentException("Overlay colors must use #RRGGBB.");
            var label = AnalysisResults.string(style, "label", null);
            if (label != null && label.isBlank())
                throw new IllegalArgumentException("Overlay label must contain text.");
            styles.add(new Style(key, Color.decode(color), mode.equals("fill"),
                    label == null ? null : label.strip().substring(0, Math.min(256, label.strip().length()))));
        }
        return styles;
    }

    private static ImageRegion region(AnalysisInput.LiveImage image, JsonObject crop, ROI roi) {
        var server = image.data().getServer();
        int z = AnalysisResults.integer(crop, "z", roi == null ? image.z() : roi.getZ());
        int t = AnalysisResults.integer(crop, "t", roi == null ? image.t() : roi.getT());
        if (z < 0 || z >= server.nZSlices() || t < 0 || t >= server.nTimepoints())
            throw new IllegalArgumentException("The requested Z or T plane is outside the source image.");
        if (roi != null && (z != roi.getZ() || t != roi.getT()))
            throw new IllegalArgumentException("The crop annotation is on a different Z or T plane.");
        int x = roi == null ? AnalysisResults.integer(crop, "x", 0) : Math.max(0, (int) Math.floor(roi.getBoundsX()));
        int y = roi == null ? AnalysisResults.integer(crop, "y", 0) : Math.max(0, (int) Math.floor(roi.getBoundsY()));
        int width = roi == null ? AnalysisResults.integer(crop, "width", server.getWidth() - x)
                : Math.max(1, Math.min(server.getWidth(), (int) Math.ceil(roi.getBoundsX() + roi.getBoundsWidth())) - x);
        int height = roi == null ? AnalysisResults.integer(crop, "height", server.getHeight() - y)
                : Math.max(1, Math.min(server.getHeight(), (int) Math.ceil(roi.getBoundsY() + roi.getBoundsHeight())) - y);
        if (x < 0 || y < 0 || width < 1 || height < 1
                || x + (long) width > server.getWidth() || y + (long) height > server.getHeight())
            throw new IllegalArgumentException("The requested crop is outside the source image.");
        return ImageRegion.createInstance(x, y, width, height, z, t);
    }

    private static void paint(List<Layer> layers, Graphics2D graphics, ImageRegion tile, double scale, PythonJob job) {
        var copy = (Graphics2D) graphics.create();
        try {
            copy.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            copy.setStroke(new BasicStroke((float) (1.5 * scale)));
            for (var layer : layers) {
                if (job.isCancelled())
                    return;
                var roi = layer.roi();
                double margin = 4 * scale;
                if (!intersects(roi, tile, margin))
                    continue;
                var color = layer.color();
                if (roi.isPoint()) {
                    copy.setColor(color);
                    for (var point : roi.getAllPoints())
                        copy.fill(new Ellipse2D.Double(point.getX() - 2 * scale, point.getY() - 2 * scale, 4 * scale, 4 * scale));
                } else {
                    var shape = roi.getShape();
                    if (layer.fill() && roi.isArea()) {
                        copy.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 92));
                        copy.fill(shape);
                    }
                    copy.setColor(color);
                    copy.draw(shape);
                }
            }
        } finally {
            copy.dispose();
        }
    }

    private static boolean intersects(ROI roi, ImageRegion tile, double margin) {
        return roi.getBoundsX() <= tile.getX() + tile.getWidth() + margin
                && roi.getBoundsY() <= tile.getY() + tile.getHeight() + margin
                && roi.getBoundsX() + roi.getBoundsWidth() >= tile.getX() - margin
                && roi.getBoundsY() + roi.getBoundsHeight() >= tile.getY() - margin;
    }

    private record Style(AnalysisInput.ObjectKey key, Color color, boolean fill, String label) {}
    private record Layer(ROI roi, Color color, boolean fill, String label) {}
}
