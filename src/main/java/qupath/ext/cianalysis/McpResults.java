package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

final class McpResults {
    private static final Gson GSON = new Gson();
    private static final int TEXT_LIMIT = 16_384;
    private static final int IMAGE_SIDE = 560;
    private static final int MAX_COLUMNS = 64;

    static void describe(JsonObject result, AnalysisResults output, String messages) {
        result.addProperty("text", messages.length() <= TEXT_LIMIT ? messages
                : "[Earlier text omitted]\n" + messages.substring(messages.length() - TEXT_LIMIT));
        var items = new JsonArray();
        if (output != null) {
            result.addProperty("exit_code", output.exitCode());
            int id = 0;
            for (var item : output.items()) {
                var spec = new JsonObject();
                spec.addProperty("item", ++id);
                spec.addProperty("title", clipped(item.title(), 256));
                spec.addProperty("kind", item.kind().name().toLowerCase(Locale.ROOT));
                if (item.svg() != null)
                    spec.addProperty("svg_available", true);
                if (item.error() != null)
                    spec.addProperty("error", clipped(item.error(), 1024));
                items.add(spec);
            }
        }
        result.add("items", items);
    }

    static JsonObject read(AnalysisResults.Item item, JsonObject args) throws IOException {
        if (item.error() != null)
            throw new IllegalArgumentException(item.error());
        if (item.path() == null || !Files.isRegularFile(item.path(), LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("This run output is no longer available.");
        if (item.svgOnly()) {
            var response = new JsonObject();
            response.addProperty("kind", "plot");
            response.addProperty("title", clipped(item.title(), 256));
            response.addProperty("format", "svg");
            response.addProperty("detail", "Use QuPath to save or copy the SVG plot.");
            return response;
        }
        return item.kind() == AnalysisResults.Kind.TABLE ? table(item, args) : image(item);
    }

    private static JsonObject table(AnalysisResults.Item item, JsonObject args) throws IOException {
        int offset = AnalysisResults.integer(args, "offset", 0);
        int limit = AnalysisResults.integer(args, "limit", 20);
        if (offset < 0 || offset > 1_000_000 || limit < 1 || limit > 50)
            throw new IllegalArgumentException("Use a row offset from 0 to 1,000,000 and a limit from 1 to 50.");
        var rows = new ArrayList<List<String>>();
        try (var reader = new DelimitedText.Reader(item.path(), DelimitedText.outputSeparator(item.path()))) {
            var header = reader.header();
            int shown = Math.min(header.size(), MAX_COLUMNS);
            for (int i = 0; i < offset && reader.next() != null; i++) {
                // Advance to the requested row.
            }
            boolean more = false;
            boolean clippedCells = false;
            for (List<String> row; (row = reader.next()) != null;) {
                if (rows.size() == limit) {
                    more = true;
                    break;
                }
                DelimitedText.requireWidth(header, row, reader.record);
                var cells = row.subList(0, shown);
                clippedCells |= cells.stream().anyMatch(cell -> cell.length() > 256);
                rows.add(cells.stream().map(cell -> clipped(cell, 256)).toList());
            }
            var response = new JsonObject();
            response.addProperty("kind", "table");
            response.add("columns", GSON.toJsonTree(header.subList(0, shown).stream().map(cell -> clipped(cell, 256)).toList()));
            response.add("rows", GSON.toJsonTree(rows));
            response.addProperty("offset", offset);
            response.addProperty("has_more_rows", more);
            response.addProperty("columns_truncated", header.size() > shown);
            response.addProperty("cells_truncated", clippedCells);
            return response;
        }
    }

    private static JsonObject image(AnalysisResults.Item item) throws IOException {
        var original = ImageIO.read(item.path().toFile());
        if (original == null)
            throw new IOException("QuPath could not decode the PNG result.");
        int width = original.getWidth();
        int height = original.getHeight();
        double scale = Math.min(1.0, IMAGE_SIDE / (double) Math.max(width, height));
        var preview = new BufferedImage(Math.max(1, (int)Math.round(width * scale)),
                Math.max(1, (int)Math.round(height * scale)), BufferedImage.TYPE_INT_RGB);
        var graphics = preview.createGraphics();
        try {
            graphics.setColor(java.awt.Color.WHITE);
            graphics.fillRect(0, 0, preview.getWidth(), preview.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(original, 0, 0, preview.getWidth(), preview.getHeight(), null);
        } finally {
            graphics.dispose();
        }
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(preview, "PNG", bytes))
            throw new IOException("QuPath could not encode the PNG preview.");
        var response = new JsonObject();
        response.addProperty("kind", item.kind().name().toLowerCase(Locale.ROOT));
        response.addProperty("title", clipped(item.title(), 256));
        response.addProperty("width", width);
        response.addProperty("height", height);
        response.addProperty("preview_width", preview.getWidth());
        response.addProperty("preview_height", preview.getHeight());
        response.addProperty("image_data", Base64.getEncoder().encodeToString(bytes.toByteArray()));
        return response;
    }

    private static String clipped(String value, int limit) {
        return value.length() > limit ? value.substring(0, limit) + "…" : value;
    }
}
