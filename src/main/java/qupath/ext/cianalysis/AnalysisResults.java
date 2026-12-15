package qupath.ext.cianalysis;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import qupath.lib.regions.ImageRegion;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

record AnalysisResults(RunFiles files, AnalysisInput input, List<Item> items, int exitCode,
                       Provenance provenance, List<AnalysisResults> children) implements AutoCloseable {
    private static final int MAX_ITEMS = 64;
    private static final int MAX_MANIFEST_BYTES = 4 * 1024 * 1024;
    private static final int MAX_IMAGE_PIXELS = 24_000_000;

    enum Kind {
        TABLE, PLOT, IMAGE, MOVIE
    }

    record Provenance(String script, JsonObject request, Instant started, ScriptLanguage language, String runtimeVersion) {}

    record Scatter(Path path, String xColumn, String yColumn, String source, String idColumn) {}

    record Item(Kind kind, String title, Path path, String source, String idColumn, ImageRegion region,
                String error, Scatter scatter, AnalysisInput.ImageReference origin, Path svg) {
        Item(Kind kind, String title, Path path, String source, String idColumn, ImageRegion region, String error) {
            this(kind, title, path, source, idColumn, region, error, null, null, null);
        }

        Item forImage(AnalysisInput.ImageReference origin, String prefix) {
            return new Item(kind, prefix + title, path, source, idColumn, region, error, scatter, origin, svg);
        }

        boolean svgOnly() {
            return svg != null && svg.equals(path);
        }
    }

    static AnalysisResults load(RunFiles run, AnalysisInput input, int exit, ScriptJob job, Provenance provenance)
            throws IOException, InterruptedException {
        var items = new ArrayList<Item>();
        var declared = new HashSet<Path>();
        var output = run.path().resolve("output");
        if (!Files.isDirectory(output, LinkOption.NOFOLLOW_LINKS)
                || !output.toRealPath().equals(run.path().toRealPath().resolve("output")))
            throw new IOException("The script must leave its output/ directory in the run folder.");
        var renderFolder = Files.createDirectory(run.path().resolve("rendered"));
        var manifest = output.resolve("results.json");
        if (Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) {
            try {
                manifest = resultPath(output, "results.json");
                if (Files.size(manifest) > MAX_MANIFEST_BYTES)
                    throw new IOException("results.json is larger than 4 MiB.");
                try (var reader = Files.newBufferedReader(manifest, StandardCharsets.UTF_8)) {
                    var json = JsonParser.parseReader(reader).getAsJsonObject();
                    if (integer(json, "version", 1) != 1)
                        throw new IOException("Unsupported results.json version.");
                    loadDeclared(array(json, "items"), items, declared, output, renderFolder, input, job);
                }
            } catch (IOException | RuntimeException error) {
                job.append("Could not read results.json: " + ScriptJob.describe(error) + System.lineSeparator());
            }
        }
        try (var paths = Files.list(output)) {
            for (var path : paths.filter(each -> Files.isRegularFile(each, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.comparing(each -> each.getFileName().toString())).toList()) {
                job.checkCancelled();
                if (items.size() >= MAX_ITEMS) {
                    job.append("The result list is limited to " + MAX_ITEMS + " items." + System.lineSeparator());
                    break;
                }
                var kind = infer(path);
                var realPath = path.toRealPath();
                if (kind != null && !declared.contains(realPath)) {
                    var item = fileItem(kind, path.getFileName().toString(), realPath, null, null, output, null, job);
                    if (item.svg() != null)
                        declared.add(item.svg());
                    if (item.path() != null)
                        declared.add(item.path());
                    items.add(item);
                }
            }
        }
        return new AnalysisResults(run, input, List.copyOf(items), exit, provenance, List.of());
    }

    private static void loadDeclared(JsonArray definitions, List<Item> items, Set<Path> declared, Path output,
                                     Path renderFolder, AnalysisInput input, ScriptJob job) throws InterruptedException {
        for (var definition : definitions) {
            job.checkCancelled();
            if (items.size() >= MAX_ITEMS)
                break;
            String title = "Result " + (items.size() + 1);
            Kind kind = Kind.IMAGE;
            try {
                var json = definition.getAsJsonObject();
                var type = string(json, "kind", "");
                var name = string(json, "path", "");
                if (name.isBlank() && type.equals("plot"))
                    name = string(json, "svg", "");
                title = string(json, "title", name.isBlank() ? title : name);
                if (type.equals("qupath_image")) {
                    job.append("Rendering " + title + " in QuPath…" + System.lineSeparator());
                    var png = renderFolder.resolve("image-" + (items.size() + 1) + ".png");
                    var region = OverlayRenderer.render(input, json, png, job);
                    items.add(new Item(Kind.IMAGE, title, png, null, null, region, null));
                    continue;
                }
                var path = resultPath(output, name);
                declared.add(path);
                var inferred = infer(path);
                kind = switch (type) {
                    case "" -> inferred;
                    case "table" -> Kind.TABLE;
                    case "plot" -> Kind.PLOT;
                    case "image" -> Kind.IMAGE;
                    case "movie" -> Kind.MOVIE;
                    default -> throw new IllegalArgumentException("Unknown result type: " + type);
                };
                if (inferred == null || (kind == Kind.MOVIE) != (inferred == Kind.MOVIE) || (kind == Kind.TABLE) != (inferred == Kind.TABLE) || (kind == Kind.IMAGE && SvgPlot.isSvg(path)))
                    throw new IOException("Use a CSV or TSV table, a PNG or SVG plot, a PNG image or an animated GIF.");
                var source = string(json, "source", null);
                var idColumn = string(json, "object_id_column", null);
                var result = fileItem(kind, title, path, source, idColumn, output, string(json, "svg", null), job);
                if (result.svg() != null)
                    declared.add(result.svg());
                if (result.path() != null)
                    declared.add(result.path());
                if (kind == Kind.PLOT && result.error() == null && json.has("scatter")) {
                    try {
                        var plotSpec = object(json, "scatter");
                        var points = resultPath(output, string(plotSpec, "path", ""));
                        var x = string(plotSpec, "x_column", "");
                        var y = string(plotSpec, "y_column", "");
                        if (infer(points) != Kind.TABLE || x.isBlank() || y.isBlank() || x.equals(y))
                            throw new IOException("Scatter data needs a CSV or TSV file and two different columns.");
                        var scatter = new Scatter(points, x, y, string(plotSpec, "source", null),
                                string(plotSpec, "object_id_column", null));
                        result = new Item(kind, title, result.path(), source, idColumn, null, null, scatter, null, result.svg());
                    } catch (IOException | RuntimeException error) {
                        job.append("Interactive scatter " + title + ": " + ScriptJob.describe(error) + System.lineSeparator());
                    }
                }
                items.add(result);
            } catch (IOException | RuntimeException error) {
                var detail = ScriptJob.describe(error);
                items.add(new Item(kind == null ? Kind.IMAGE : kind, title, null, null, null, null, detail));
                job.append("Could not open " + title + ": " + detail + System.lineSeparator());
            }
        }
    }

    private static Item fileItem(Kind kind, String title, Path path, String source, String idColumn,
                                 Path output, String svgName, ScriptJob job) {
        try {
            if (kind == Kind.PLOT && SvgPlot.isSvg(path)) {
                SvgPlot.validate(path);
                var png = sibling(output, path, ".png");
                if (png != null) {
                    try {
                        validatePng(png);
                    } catch (IOException error) {
                        job.append("PNG preview for " + title + ": " + ScriptJob.describe(error) + System.lineSeparator());
                        png = null;
                    }
                }
                return new Item(kind, title, png == null ? path : png, source, idColumn, null, null, null, null, path);
            }
            if (kind == Kind.MOVIE) validateMovie(path);
            else if (kind != Kind.TABLE) validatePng(path);
            Path svg = null;
            if (kind == Kind.PLOT) {
                try {
                    svg = svgName == null ? sibling(output, path, ".svg") : resultPath(output, svgName);
                    if (svg != null) {
                        if (!SvgPlot.isSvg(svg))
                            throw new IOException("The vector companion must have an .svg extension.");
                        SvgPlot.validate(svg);
                    }
                } catch (IOException | RuntimeException error) {
                    job.append("SVG for " + title + ": " + ScriptJob.describe(error) + System.lineSeparator());
                    svg = null;
                }
            }
            return new Item(kind, title, path, source, idColumn, null, null, null, null, svg);
        } catch (IOException | RuntimeException error) {
            return new Item(kind, title, null, null, null, null, ScriptJob.describe(error));
        }
    }

    private static Path sibling(Path output, Path path, String suffix) throws IOException {
        var filename = path.getFileName().toString();
        var relative = output.toRealPath().relativize(path.resolveSibling(filename.substring(0, filename.lastIndexOf('.')) + suffix));
        var sibling = output.resolve(relative);
        return Files.isRegularFile(sibling, LinkOption.NOFOLLOW_LINKS) ? resultPath(output, relative.toString()) : null;
    }

    private static Path resultPath(Path output, String name) throws IOException {
        var relative = Path.of(name);
        var normalized = output.resolve(relative).normalize();
        if (name.isBlank() || relative.isAbsolute() || !normalized.startsWith(output)
                || !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a file inside output/: " + name);
        var root = output.toRealPath();
        var real = normalized.toRealPath();
        if (!real.startsWith(root))
            throw new IOException("The result points outside output/: " + name);
        return real;
    }

    private static Kind infer(Path path) {
        var name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv") || name.endsWith(".tsv"))
            return Kind.TABLE;
        if (name.endsWith(".gif")) return Kind.MOVIE;
        return name.endsWith(".png") || SvgPlot.isSvg(path) ? Kind.PLOT : null;
    }

    static void validateMovie(Path path) throws IOException {
        try(var stream = ImageIO.createImageInputStream(path.toFile())) {
            var reader=ImageIO.getImageReadersByFormatName("gif").next();
            try {
                reader.setInput(stream);
                int n=reader.getNumImages(true);
                if(n<2 || n>5000) throw new IOException("Use an animated GIF with 2–5000 frames.");
                var screen=reader.getStreamMetadata().getAsTree("javax_imageio_gif_stream_1.0");
                long area=0;
                for(var node=screen.getFirstChild();node!=null;node=node.getNextSibling()){
                    if(node.getNodeName().equals("LogicalScreenDescriptor")){
                        var attrs=node.getAttributes();
                        area=Long.parseLong(attrs.getNamedItem("logicalScreenWidth").getNodeValue())
                                *Long.parseLong(attrs.getNamedItem("logicalScreenHeight").getNodeValue());
                    }
                }
                if(area<=0 || area*n>48_000_000L) throw new IOException("Movie exceeds 48 million decoded pixels. Reduce frame size or count.");
            } finally { reader.dispose(); }
        }
    }

    private static void validatePng(Path path) throws IOException {
        try (var stream = ImageIO.createImageInputStream(path.toFile())) {
            if (stream == null)
                throw new IOException("The result is not a readable PNG.");
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext())
                throw new IOException("The result is not a readable PNG.");
            var reader = readers.next();
            try {
                reader.setInput(stream);
                if (!"png".equalsIgnoreCase(reader.getFormatName()))
                    throw new IOException("Plots and images must be PNG.");
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || width * (long) height > MAX_IMAGE_PIXELS)
                    throw new IOException("The PNG exceeds the 24-megapixel preview limit.");
            } finally {
                reader.dispose();
            }
        }
    }

    static String string(JsonObject object, String key, String fallback) {
        var value = object.get(key);
        if (value == null || value.isJsonNull())
            return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException(key + " must be text.");
        return value.getAsString();
    }

    static int integer(JsonObject object, String key, int fallback) {
        var value = object.get(key);
        if (value == null || value.isJsonNull())
            return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException(key + " must be a whole number.");
        try {
            return value.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException(key + " must be a whole number.", error);
        }
    }

    static JsonArray array(JsonObject object, String key) {
        return object.has(key) ? object.getAsJsonArray(key) : new JsonArray();
    }

    static boolean flag(JsonObject object, String key, boolean fallback) {
        var value = object.get(key);
        if (value == null)
            return fallback;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException(key + " must be true or false.");
        return value.getAsBoolean();
    }

    static JsonObject object(JsonObject object, String key) {
        return object.has(key) ? object.getAsJsonObject(key) : new JsonObject();
    }

    @Override
    public void close() {
        children.forEach(AnalysisResults::close);
        files.close();
    }
}
