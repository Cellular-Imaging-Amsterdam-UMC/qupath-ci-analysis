package qupath.ext.cianalysis;

import com.google.gson.JsonObject;
import qupath.lib.display.settings.DisplaySettingUtils;
import qupath.lib.display.settings.ImageDisplaySettings;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.measure.ObservableMeasurementTableData;
import qupath.lib.gui.viewer.QuPathViewer;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.hierarchy.events.PathObjectHierarchyListener;
import qupath.lib.roi.interfaces.ROI;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

final class AnalysisInput implements AutoCloseable {
    private final Path file;
    private final DelimitedText.Separator separator;
    private final List<ObjectTable> tables;
    private final PathObjectHierarchyListener listener;
    private final AtomicBoolean listenerClosed = new AtomicBoolean();
    private final AtomicBoolean changed = new AtomicBoolean();
    final String label;
    final LiveImage image;

    private AnalysisInput(String label, Path file, DelimitedText.Separator separator,
                          LiveImage image, List<ObjectTable> tables, boolean watchChanges) {
        this.label = label;
        this.file = file;
        this.separator = separator;
        this.image = image;
        this.tables = tables;
        listener = watchChanges && image != null ? event -> changed.set(true) : null;
        if (listener != null)
            image.data().getHierarchy().addListener(listener);
    }

    static AnalysisInput fromFile(Path file, DelimitedText.Separator separator) {
        return new AnalysisInput(file.getFileName().toString(), file, separator, null, List.of(), false);
    }

    static AnalysisInput fromViewer(QuPathGUI qupath, boolean annotations, boolean detections,
                                    boolean selected, boolean watchChanges) throws IOException {
        var viewer = qupath.getViewer();
        var data = viewer == null ? null : viewer.getImageData();
        if (data == null)
            throw new IOException("Open an image in QuPath first.");
        if (!annotations && !detections)
            throw new IOException("Choose Annotations, Detections, or both.");

        var hierarchy = data.getHierarchy();
        var selection = selected ? List.copyOf(hierarchy.getSelectionModel().getSelectedObjects()) : List.<PathObject>of();
        var tables = new ArrayList<ObjectTable>();
        if (annotations)
            tables.add(table("annotations", selected ? selection.stream().filter(PathObject::isAnnotation).toList()
                    : hierarchy.getAnnotationObjects(), selected, watchChanges));
        if (detections)
            tables.add(table("detections", selected ? selection.stream().filter(PathObject::isDetection).toList()
                    : hierarchy.getDetectionObjects(), selected, watchChanges));
        var label = qupath.getDisplayedImageName(data);
        var settings = watchChanges ? DisplaySettingUtils.displayToSettings(viewer.getImageDisplay(), "CI Analysis") : null;
        var project = qupath.getProject();
        var entry = project == null ? null : project.getEntry(data);
        var projectPath = project == null ? null : project.getPath();
        var image = new LiveImage(data, label, viewer.getZPosition(), viewer.getTPosition(), settings,
                projectPath, entry == null ? null : entry.getID(), data.getServerPath());
        return new AnalysisInput(label, null, null, image, List.copyOf(tables), watchChanges);
    }

    private static ObjectTable table(String source, Collection<PathObject> objects, boolean selected, boolean captureRois)
            throws IOException {
        if (objects.isEmpty())
            throw new IOException("The current image has no " + (selected ? "selected " : "") + source + ".");
        var geometry = new HashMap<UUID, ROI>();
        if (captureRois) {
            for (var object : objects) {
                if (object.hasROI())
                    geometry.put(object.getID(), object.getROI());
            }
        }
        return new ObjectTable(source, List.copyOf(objects), geometry);
    }

    JsonObject write(Path root, PythonJob job) throws IOException, InterruptedException {
        var input = Files.createDirectory(root.resolve("input"));
        var sources = new JsonObject();
        if (file != null) {
            var original = file.getFileName().toString().toLowerCase(Locale.ROOT);
            var copied = input.resolve(original.endsWith(".csv") ? "measurements.csv" : "measurements.txt");
            var modified = Files.getLastModifiedTime(file);
            var length = Files.size(file);
            try (var in = Files.newInputStream(file); var out = Files.newOutputStream(copied)) {
                var buffer = new byte[256 * 1024];
                for (int count; (count = in.read(buffer)) != -1;) {
                    job.checkCancelled();
                    out.write(buffer, 0, count);
                }
            }
            if (length != Files.size(copied) || !modified.equals(Files.getLastModifiedTime(file)))
                throw new IOException("The measurement file changed while copying it. Run again to read the latest version.");
            var preview = DelimitedText.inspect(copied, separator);
            sources.add("file", sourceReference(copied, root, preview.separator().character, "utf-8-sig"));
        }
        for (var table : tables) {
            var path = input.resolve(table.source() + ".tsv");
            var model = model(table);
            var columns = columns(model);
            try (var out = DelimitedText.writer(path)) {
                DelimitedText.writeRow(out, columns, '\t');
                var row = new ArrayList<String>(columns.size());
                for (var object : table.objects()) {
                    job.checkCancelled();
                    requireStable();
                    for (var column : columns) {
                        if (column.equals(ObservableMeasurementTableData.NAME_OBJECT_ID)) {
                            row.add(object.getID().toString());
                        } else if (model.isNumericMeasurement(column)) {
                            double value = model.getNumericValue(object, column);
                            row.add(Double.isNaN(value) ? "" : Double.toString(value));
                        } else {
                            row.add(model.getStringValue(object, column));
                        }
                    }
                    DelimitedText.writeRow(out, row, '\t');
                    row.clear();
                }
            }
            sources.add(table.source(), sourceReference(path, root, '\t', "utf-8"));
        }
        requireStable();
        var request = new JsonObject();
        request.addProperty("version", 1);
        request.add("sources", sources);
        if (image != null)
            request.add("image", image.describe());
        return request;
    }

    Map<String, List<String>> schema() throws IOException {
        return schema(true);
    }

    Map<String, List<String>> schema(boolean includeTypes) throws IOException {
        if (file != null)
            return Map.of("file", DelimitedText.inspect(file, separator).columns());
        var schema = new LinkedHashMap<String, List<String>>();
        for (var table : tables) {
            var model = model(table);
            schema.put(table.source(), columns(model).stream()
                    .map(column -> includeTypes ? column + (model.isNumericMeasurement(column) ? " (numeric)" : " (text)") : column)
                    .toList());
        }
        return schema;
    }

    private ObservableMeasurementTableData model(ObjectTable table) {
        var model = new ObservableMeasurementTableData();
        model.setImageData(image.data(), table.objects());
        return model;
    }

    private static List<String> columns(ObservableMeasurementTableData model) {
        var columns = new ArrayList<>(model.getAllNames());
        if (!columns.contains(ObservableMeasurementTableData.NAME_OBJECT_ID))
            columns.add(ObservableMeasurementTableData.NAME_OBJECT_ID);
        return columns;
    }

    private static JsonObject sourceReference(Path path, Path root, char delimiter, String encoding) {
        var source = new JsonObject();
        source.addProperty("path", root.relativize(path).toString().replace('\\', '/'));
        source.addProperty("delimiter", String.valueOf(delimiter));
        source.addProperty("encoding", encoding);
        return source;
    }

    void requireStable() throws IOException {
        if (changed.get())
            throw new IOException("Objects or measurements changed during export. Run again to capture the updated image.");
    }

    Map<ObjectKey, ROI> regions(Collection<ObjectKey> requested) {
        var regions = new HashMap<ObjectKey, ROI>();
        for (var key : requested) {
            for (var table : tables) {
                if (table.source().equals(key.source())) {
                    var roi = table.geometry().get(key.id());
                    if (roi != null)
                        regions.put(key, roi);
                }
            }
        }
        return regions;
    }

    @Override
    public void close() {
        if (listener != null && listenerClosed.compareAndSet(false, true))
            image.data().getHierarchy().removeListener(listener);
    }

    record ObjectKey(String source, UUID id) {
        ObjectKey {
            if (!"annotations".equals(source) && !"detections".equals(source))
                throw new IllegalArgumentException("Object source must be annotations or detections.");
        }

        static ObjectKey parse(String source, String id) {
            return new ObjectKey(source, UUID.fromString(id));
        }

        boolean matches(PathObject object) {
            return id.equals(object.getID()) && (source.equals("annotations") ? object.isAnnotation() : object.isDetection());
        }
    }

    private record ObjectTable(String source, List<PathObject> objects, Map<UUID, ROI> geometry) {}

    record LiveImage(ImageData<BufferedImage> data, String name, int z, int t, ImageDisplaySettings settings,
                     Path projectPath, String entryId, String serverPath) {
        JsonObject describe() {
            var server = data.getServer();
            var info = new JsonObject();
            info.addProperty("width", server.getWidth());
            info.addProperty("height", server.getHeight());
            info.addProperty("z", z);
            info.addProperty("t", t);
            info.addProperty("z_slices", server.nZSlices());
            info.addProperty("timepoints", server.nTimepoints());
            return info;
        }

        boolean isOpenIn(QuPathGUI qupath, QuPathViewer viewer) {
            var displayed = viewer == null ? null : viewer.getImageData();
            if (displayed == data)
                return true;
            var project = qupath.getProject();
            if (displayed == null || project == null || projectPath == null || entryId == null
                    || !projectPath.equals(project.getPath()) || !serverPath.equals(displayed.getServerPath()))
                return false;
            var entry = project.getEntry(displayed);
            return entry != null && entryId.equals(entry.getID());
        }
    }
}
