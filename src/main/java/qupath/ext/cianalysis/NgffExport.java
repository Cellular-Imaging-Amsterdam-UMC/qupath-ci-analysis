
package qupath.ext.cianalysis;

import com.google.gson.*;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageServer;
import qupath.lib.images.servers.LabeledImageServer;
import qupath.lib.images.writers.ome.zarr.OMEZarrWriter;
import qupath.lib.objects.PathObject;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

final class NgffExport {
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();

    static void image(ImageServer<BufferedImage> server, Path target, BooleanSupplier cancelled) throws Exception {
        check(cancelled);
        var levels = new java.util.ArrayList<Double>();
        levels.add(1.0);
        int shortAxis = Math.min(server.getWidth(), server.getHeight());
        int longAxis = Math.max(server.getWidth(), server.getHeight());
        for (double scale = 2; longAxis > 2048 && longAxis / (scale / 2) > 1024 && shortAxis / scale >= 1; scale *= 2)
            levels.add(scale);
        new OMEZarrWriter.Builder(server).tileSize(longAxis <= 2048 ? longAxis : 1024)
                .downsamples(levels.stream().mapToDouble(Double::doubleValue).toArray())
                .onTileWritten(tile -> check(cancelled)).build(target.toString()).writeImage();
        var calibration = server.getPixelCalibration();
        if (server.nTimepoints() > 1 && calibration.nTimepoints() == server.nTimepoints()) {
            var times = java.util.stream.IntStream.range(0, server.nTimepoints()).mapToDouble(calibration::getTimepoint).toArray();
            if (java.util.Arrays.stream(times).allMatch(Double::isFinite))
                Files.writeString(target.resolve("ci-timepoints.json"), JSON.toJson(
                        Map.of("unit", calibration.getTimeUnit().name(), "timepoints", times)));
        }
        check(cancelled);
    }

    static List<Path> labels(ImageData<BufferedImage> data, Path folder, Path image,
                             boolean annotations, BooleanSupplier cancelled) throws Exception {
        var kind = annotations ? "annotations" : "detections";
        var staged = folder.resolve(kind + ".ome.zarr");
        Predicate<PathObject> filter = object -> object.hasROI() && (annotations ? object.isAnnotation() : object.isDetection());
        try (var mask = new LabeledImageServer.Builder(data).useFilter(filter).useInstanceLabels()
                .shuffleInstanceLabels(false).downsample(1).tileSize(256).grayscale().build()) {
            check(cancelled);
            // Instance IDs must not be averaged when generating lower-resolution planes.
            int side = Math.max(mask.getWidth(),mask.getHeight());
            new OMEZarrWriter.Builder(mask).tileSize(side <= 2048 ? side : 1024).downsamples(1)
                    .onTileWritten(tile -> check(cancelled)).build(staged.toString()).writeImage();
            var attributes = staged.resolve(".zattrs");
            var meta = JsonParser.parseString(Files.readString(attributes)).getAsJsonObject();
            var label = new JsonObject();
            label.addProperty("version", "0.4");
            if (image != null) {
                var source = new JsonObject();
                source.addProperty("image", "../../");
                label.add("source", source);
            }
            meta.add("image-label", label);
            meta.remove("omero");
            Files.writeString(attributes, JSON.toJson(meta));
            var index = folder.resolve(kind + "-label-index.csv");
            try (var output = Files.newBufferedWriter(index)) {
                output.write("label,object_id,classification\n");
                for (var entry : mask.getInstanceLabels().entrySet().stream()
                        .sorted(Comparator.comparingInt(Map.Entry::getValue)).toList()) {
                    check(cancelled);
                    var object = entry.getKey();
                    String classification = object.getPathClass() == null ? "" : object.getPathClass().toString();
                    output.write(entry.getValue() + "," + object.getID() + ",\"" + classification.replace("\"", "\"\"") + "\"\n");
                }
            }
            if (image == null) return List.of(staged, index);
            var group = Files.createDirectories(image.resolve("labels"));
            if (!Files.exists(group.resolve(".zgroup"))) Files.writeString(group.resolve(".zgroup"), "{\"zarr_format\":2}");
            var groupAttributes = group.resolve(".zattrs");
            var groupMetadata = Files.exists(groupAttributes)
                    ? JsonParser.parseString(Files.readString(groupAttributes)).getAsJsonObject() : new JsonObject();
            var names = groupMetadata.has("labels") ? groupMetadata.getAsJsonArray("labels") : new JsonArray();
            names.add(kind);
            groupMetadata.add("labels", names);
            var target = group.resolve(kind);
            Files.move(staged, target);
            Files.writeString(groupAttributes, JSON.toJson(groupMetadata));
            return List.of(target, index);
        }
    }

    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new CancellationException("OME-Zarr writing was stopped.");
    }

    private NgffExport() {}
}
