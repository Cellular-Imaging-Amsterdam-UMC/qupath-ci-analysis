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
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;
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
    static final String IMAGE_GROUP = "Image group";

    static String imageGroup(ProjectImageEntry<?> entry) {
        return entry == null ? "" : entry.getMetadata().getOrDefault(IMAGE_GROUP, "");
    }

    private static final String WORKFLOW_STEP = "CI Workflow step";
    private Snapshot snapshot;
    private final Path file;
    private final DelimitedText.Separator separator;
    private final List<ObjectTable> tables;
    private final boolean selectedOnly;
    private final PathObjectHierarchyListener listener;
    private final AtomicBoolean listenerClosed = new AtomicBoolean();
    private final AtomicBoolean changed = new AtomicBoolean();
    final String label;
    final LiveImage image;
    final Project<BufferedImage> project;

    private AnalysisInput(String label, Path file, DelimitedText.Separator separator,
                          LiveImage image, Project<BufferedImage> project, List<ObjectTable> tables, boolean selectedOnly, boolean watchChanges) {
        this.label = label;
        this.file = file;
        this.separator = separator;
        this.image = image;
        this.project = project;
        this.tables = tables;
        this.selectedOnly = selectedOnly;
        listener = watchChanges && image != null ? event -> changed.set(true) : null;
        if (listener != null)
            image.data().getHierarchy().addListener(listener);
    }

    static AnalysisInput fromFile(Path file, DelimitedText.Separator separator, Project<BufferedImage> project) {
        return new AnalysisInput(file.getFileName().toString(), file, separator, null, project, List.of(), false, false);
    }

    static AnalysisInput fromViewer(QuPathGUI qupath, boolean annotations, boolean detections,
                                    boolean selected, boolean watchChanges) throws IOException {
        var viewer = qupath.getViewer();
        var data = viewer == null ? null : viewer.getImageData();
        if (data == null)
            throw new IOException("Open an image in QuPath first.");
        var label = qupath.getDisplayedImageName(data);
        var settings = watchChanges ? DisplaySettingUtils.displayToSettings(viewer.getImageDisplay(), "CI Analysis") : null;
        var project = qupath.getProject();
        var entry = project == null ? null : project.getEntry(data);
        var projectPath = project == null ? null : project.getPath();
        var image = new LiveImage(data, label, viewer.getZPosition(), viewer.getTPosition(), settings,
                projectPath, entry == null ? null : entry.getID(), data.getServerPath(), imageGroup(entry));
        return fromImage(image, project, annotations, detections, selected, watchChanges, watchChanges);
    }

    static AnalysisInput fromProjectEntry(Project<BufferedImage> project, ProjectImageEntry<BufferedImage> entry,
                                          ImageData<BufferedImage> data, boolean annotations, boolean detections)
            throws IOException {
        var image = new LiveImage(data, entry.getImageName(), 0, 0, null, project.getPath(), entry.getID(), data.getServerPath(), imageGroup(entry));
        return fromImage(image, project, annotations, detections, false, true, false);
    }

    static AnalysisInput fromExample(Project<BufferedImage> project, ImageData<BufferedImage> data, boolean annotations)
            throws IOException {
        if (data == null) throw new IOException("Choose a workflow example image to preview the plot.");
        var entry = project == null ? null : project.getEntry(data);
        var image = new LiveImage(data, entry == null ? data.getServer().getMetadata().getName() : entry.getImageName(),
                0, 0, null, project == null ? null : project.getPath(), entry == null ? null : entry.getID(), data.getServerPath(), imageGroup(entry));
        return fromImage(image, project, annotations, !annotations, false, false, false);
    }

    private static AnalysisInput fromImage(LiveImage image, Project<BufferedImage> project, boolean annotations, boolean detections,
                                           boolean selected, boolean captureRois, boolean watchChanges) throws IOException {
        if (!annotations && !detections)
            throw new IOException("Choose Annotations, Detections, or both.");

        var hierarchy = image.data().getHierarchy();
        var selection = selected ? List.copyOf(hierarchy.getSelectionModel().getSelectedObjects()) : List.<PathObject>of();
        var tables = new ArrayList<ObjectTable>();
        if (annotations)
            tables.add(table("annotations", selected ? selection.stream().filter(PathObject::isAnnotation).toList()
                    : hierarchy.getAnnotationObjects(), selected, captureRois));
        if (detections)
            tables.add(table("detections", selected ? selection.stream().filter(PathObject::isDetection).toList()
                    : hierarchy.getDetectionObjects(), selected, captureRois));
        return new AnalysisInput(image.name(), null, null, image, project, List.copyOf(tables), selected, watchChanges);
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

    @FunctionalInterface
    interface Snapshot {
        JsonObject write(Path root, ScriptJob job) throws IOException, InterruptedException;
    }

    static AnalysisInput snapshot(String label, Project<BufferedImage> project, Snapshot snapshot) {
        var input = new AnalysisInput(label, null, null, null, project, List.of(), false, false);
        input.snapshot = snapshot;
        return input;
    }

    JsonObject write(Path root, ScriptJob job) throws IOException, InterruptedException {
        if (snapshot != null) return snapshot.write(root, job);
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
            var reference = sourceReference(copied, root, preview.separator().character, "utf-8-sig");
            reference.add("columns", new com.google.gson.Gson().toJsonTree(preview.columns()));
            sources.add("file", reference);
        }
        for (var table : tables) {
            var path = input.resolve(table.source() + ".tsv");
            var model = model(table);
            var columns = columns(model, table);
            try (var out = DelimitedText.writer(path)) {
                DelimitedText.writeRow(out, columns, '\t');
                var row = new ArrayList<String>(columns.size());
                for (var object : table.objects()) {
                    job.checkCancelled();
                    requireStable();
                    for (var column : columns) {
                        if (column.equals(ObservableMeasurementTableData.NAME_OBJECT_ID)) {
                            row.add(object.getID().toString());
                        } else if (column.equals(IMAGE_GROUP)) {
                            row.add(image.imageGroup());
                        } else if (column.equals(WORKFLOW_STEP)) {
                            row.add(java.util.Objects.toString(object.getMetadata().get(WORKFLOW_STEP), ""));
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
            var reference = sourceReference(path, root, '\t', "utf-8");
            reference.addProperty("rows", table.objects().size());
            reference.add("columns", new com.google.gson.Gson().toJsonTree(columns));
            sources.add(table.source(), reference);
        }
        requireStable();
        var request = new JsonObject();
        request.addProperty("version", 1);
        request.addProperty("input_label", label);
        request.add("sources", sources);
        if (image != null) {
            var imageInfo = image.describe();
            imageInfo.addProperty("name", image.name());
            imageInfo.addProperty("project_entry_id", image.entryId());
            imageInfo.addProperty("image_group", image.imageGroup());
            imageInfo.addProperty("selected_only", selectedOnly);
            request.add("image", imageInfo);
        }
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
            schema.put(table.source(), columns(model, table).stream()
                    .map(column -> includeTypes ? column + (model.isNumericMeasurement(column) ? " (numeric)" : " (text)") : column)
                    .toList());
        }
        return schema;
    }

    Map<String, Integer> objectCounts() {
        var counts = new LinkedHashMap<String, Integer>();
        for (var table : tables)
            counts.put(table.source(), table.objects().size());
        return counts;
    }

    private ObservableMeasurementTableData model(ObjectTable table) {
        var model = new ObservableMeasurementTableData();
        model.setImageData(image.data(), table.objects());
        return model;
    }

    private static List<String> columns(ObservableMeasurementTableData model, ObjectTable table) {
        var columns = new ArrayList<>(model.getAllNames());
        if (!columns.contains(ObservableMeasurementTableData.NAME_OBJECT_ID))
            columns.add(ObservableMeasurementTableData.NAME_OBJECT_ID);
        if (!columns.contains(IMAGE_GROUP)) columns.add(IMAGE_GROUP);
        if (!columns.contains(WORKFLOW_STEP) && table.objects().stream().anyMatch(o -> o.getMetadata().containsKey(WORKFLOW_STEP)))
            columns.add(WORKFLOW_STEP);
        return columns;
    }

    static JsonObject sourceReference(Path path, Path root, char delimiter, String encoding) {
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

    Map<ObjectKey, String> classifications(Collection<ObjectKey> requested) {
        if (requested.isEmpty())
            return Map.of();
        var keys = java.util.Set.copyOf(requested);
        var values = new HashMap<ObjectKey, String>();
        for (var table : tables) {
            for (var object : table.objects()) {
                var key = new ObjectKey(table.source(), object.getID());
                var classification = object.getPathClass();
                if (classification != null && keys.contains(key))
                    values.put(key, classification.toString());
            }
        }
        return values;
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
                     Path projectPath, String entryId, String serverPath, String imageGroup) {
        JsonObject describe() {
            var server = data.getServer();
            var info = new JsonObject();
            info.addProperty("width", server.getWidth());
            info.addProperty("height", server.getHeight());
            info.addProperty("z", z);
            info.addProperty("t", t);
            info.addProperty("z_slices", server.nZSlices());
            info.addProperty("timepoints", server.nTimepoints());
            var calibration = server.getPixelCalibration();
            if (calibration.hasPixelSizeMicrons()) {
                info.addProperty("pixel_width_um", calibration.getPixelWidthMicrons());
                info.addProperty("pixel_height_um", calibration.getPixelHeightMicrons());
            }
            return info;
        }

        boolean isOpenIn(QuPathGUI qupath, QuPathViewer viewer) {
            var displayed = viewer == null ? null : viewer.getImageData();
            return displayed == data || reference().isOpenIn(qupath, viewer);
        }

        ImageReference reference() {
            return new ImageReference(name, projectPath, entryId, serverPath);
        }
    }

    record ImageReference(String name, Path projectPath, String entryId, String serverPath) {
        boolean isOpenIn(QuPathGUI qupath, QuPathViewer viewer) {
            var displayed = viewer == null ? null : viewer.getImageData();
            var project = qupath.getProject();
            if (displayed == null || project == null || projectPath == null || entryId == null
                    || !projectPath.equals(project.getPath()) || !serverPath.equals(displayed.getServerPath()))
                return false;
            var entry = project.getEntry(displayed);
            return entry != null && entryId.equals(entry.getID());
        }
    }
}
