package qupath.ext.cianalysis;

import com.google.gson.JsonObject;
import qupath.lib.objects.PathObjects;
import qupath.lib.objects.hierarchy.PathObjectHierarchy;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.regions.ImagePlane;
import qupath.lib.roi.ROIs;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Headless checks. Use JDK 25 with the built CI Analysis JAR and QuPath app/* on the
 * class path. Pass the Python executable from the CI environment as argument 1.
 */
public final class ReportAdaptersTest {
    @SuppressWarnings("unchecked")
    private static ProjectImageEntry<BufferedImage> field(String well, int index, int... scores) {
        var hierarchy = new PathObjectHierarchy();
        for (int i = 0; i < scores.length; i++) {
            var object = PathObjects.createDetectionObject(ROIs.createRectangleROI(10*i, 0, 5, 5, ImagePlane.getDefaultPlane()));
            try (var ml = object.getMeasurementList()) { ml.put("Signal", scores[i]); }
            hierarchy.addObject(object);
        }
        var metadata = Map.of("HCS well", well, "HCS plate", "Plate", "HCS replicate", "1",
                "HCS field", well + "/" + index);
        return (ProjectImageEntry<BufferedImage>)Proxy.newProxyInstance(ReportAdaptersTest.class.getClassLoader(),
                new Class<?>[]{ProjectImageEntry.class}, (proxy, method, args) -> switch(method.getName()) {
                    case "getID" -> Integer.toString(index);
                    case "getImageName" -> well + " / " + index;
                    case "getMetadata" -> metadata;
                    case "readHierarchy" -> hierarchy;
                    default -> throw new AssertionError("Unexpected call: " + method.getName());
                });
    }

    private static void write(ZipOutputStream zip, String path, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static Path tracker(Path path) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            write(zip, "run.json", """
                 {"version":1,"exit_code":0,"language":"PYTHON","runtime_version":"Trackastra",
                  "started_at":"2026-01-01T00:00:00Z","artifacts":[
                    {"kind":"table","title":"Counts","path":"results/0/counts.csv"},
                    {"kind":"table","title":"Tracks","path":"results/0/tracks.csv"}]}
                 """);
            write(zip, "script.py", "raise RuntimeError('Input code must never run')\n");
            write(zip, "request.json", """
                 {"tracking":{"jobs":[{"name":"Movie","sx":0.5,"sy":0.5}]}}
                 """);
            write(zip, "results/0/counts.csv", "Frame,Time s,Objects\n1,0,1\n2,10,1\n");
            write(zip, "results/0/tracks.csv", """
                 Index,Track ID,Parent ID,Frame,Time s,X um,Y um,Step um,Speed um per frame,Speed um per min,Direction deg,Track frames,Path um
                 1,1,0,1,0,1,1,nan,nan,nan,nan,2,5
                 2,1,0,2,10,4,5,5,5,30,-53.13,2,5
                 """);
        }
        return path;
    }

    private static double firstNumber(Path output, String table, String column) throws Exception {
        try (var results = ArchivedResults.load(output.resolve("analysis.zip")).results()) {
            var file = results.items().stream().filter(i -> i.path().getFileName().toString().equals(table))
                    .findFirst().orElseThrow().path();
            if (results.items().stream().noneMatch(i -> i.svg() != null && i.error() == null))
                throw new AssertionError("Missing SVG companion");
            try (var reader = new DelimitedText.Reader(file, ',')) {
                int index = reader.header().indexOf(column);
                return Double.parseDouble(reader.next().get(index));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var options = new JsonObject();
        options.addProperty("python", args[0]);
        options.addProperty("measurement", "Signal");
        options.addProperty("threshold", 1.0);
        try (var work = RunFiles.create()) {
            var root = work.path();
            var fields = List.of(field("A01",0,1), field("A01",1,0,0,0), field("A01",2));
            WorkflowPlateAnalysis.validateRunSettings(options);
            WorkflowPlateAnalysis.run(null, null, fields, options, root.resolve("plate"), () -> false, (p, s) -> {});
            if (firstNumber(root.resolve("plate"), "wells.csv", "Positive %") != 25)
                throw new AssertionError("Expected 25 percent");
            if (firstNumber(root.resolve("plate"), "wells.csv", "Field count") != 3)
                throw new AssertionError("Lost empty field");
            var tracks = Map.of("arbitrary_name", tracker(root.resolve("tracking.zip")));
            WorkflowTrackAnalysis.runWithResults(null, null, List.of(), tracks, options, root.resolve("motion"),
                    () -> false, (p, s) -> {});
            if (firstNumber(root.resolve("motion"), "Tracks.csv", "Mean speed um per min") != 30)
                throw new AssertionError("Incorrect calibrated speed");
            try {
                WorkflowTrackAnalysis.run(null, null, List.of(), options, root.resolve("missing"), () -> false, (p, s) -> {});
                throw new AssertionError("Expected missing input to fail");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("Trackastra")) throw expected;
            }
            try {
                WorkflowPlateAnalysis.run(null, null, fields, options, root.resolve("cancel"), () -> true, (p, s) -> {});
                throw new AssertionError("Expected cancellation");
            } catch (InterruptedException expected) {
                if (Files.exists(root.resolve("cancel/analysis.zip"))) throw new AssertionError("Cancelled archive");
            }
        }
        System.out.println("REPORT_ADAPTERS_OK");
    }

    private ReportAdaptersTest() {}
}
