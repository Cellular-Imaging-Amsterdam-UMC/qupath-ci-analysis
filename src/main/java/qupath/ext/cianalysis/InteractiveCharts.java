package qupath.ext.cianalysis;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import qupath.lib.color.ColorMaps;
import qupath.lib.gui.measure.ObservableMeasurementTableData;
import qupath.lib.images.ImageData;
import qupath.lib.objects.PathObject;
import qupath.lib.projects.Project;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

final class InteractiveCharts {
    static final Gson JSON = new Gson();
    static final int MAX_PLOTS = 24;

    enum Plot {
        HISTOGRAM("Histogram"), TIME("Time series"), AUTOCORRELATION("Time autocorrelation"), SUPERPLOT("SuperPlot · replicates"), BOX("Box plot"), VIOLIN("Violin plot"), BAR("Bar chart"),
        SCATTER("2D scatter plot"), DENSITY("2D density plot"), SPATIAL("Spatial measurement maps"),
        POSITIVE("Objects meeting threshold"), PLATE_POSITIVE("Plate heatmap · positive objects (%)");
        private final String label;
        Plot(String label) { this.label = label; }
        @Override public String toString() { return label; }
        boolean distribution(){return this==BOX || this==VIOLIN || this==SUPERPLOT;}
        boolean hasAxis(){return distribution() || this==BAR || this==SCATTER || this==HISTOGRAM || this==POSITIVE;}
        boolean positivity() {return this==POSITIVE || this==PLATE_POSITIVE;}
        boolean needsY() { return this == SCATTER || this == DENSITY; }
        boolean usesBins() { return this == HISTOGRAM || this == DENSITY || this == AUTOCORRELATION; }
    }

    enum Group {
        NONE("None"), CLASS("Classification"), IMAGE("Image"), IMAGE_GROUP("Image group"),
        GROUP_CLASS("Image group and classification");
        private final String label;
        Group(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    enum Summary {
        COUNT("Object count"), MEAN("Mean"), MEDIAN("Median");
        private final String label;
        Summary(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    enum Unit {
        OBJECT("Individual objects"), IMAGE_POSITIVE("Per image · share meeting threshold"),
        IMAGE_COUNT("Per image · object count"), IMAGE_MEAN("Per image · mean measurement");
        final String label;
        Unit(String label){this.label=label;}
        public String toString(){return label;}
    }
    enum Axis {
        LINEAR("Linear"), PERCENT("Percentage (%)"), FRACTION("Fraction (0–1)"), LOG("Logarithmic (base 10)");
        final String label;
        Axis(String label){this.label=label;}
        public String toString(){return label;}
    }
    enum Comparison {
        GT(">"), GE("≥"), LT("<"), LE("≤");
        final String label;
        Comparison(String label){this.label=label;}
        public String toString(){return label;}
    }

    record Replicate(String name, String condition, String biological, String technical) {}
    record Design(String conditionKey, String biologicalKey, String technicalKey, java.util.Map<String,Replicate> rows) {
        Design {
            conditionKey = clean(conditionKey, AnalysisInput.IMAGE_GROUP);
            biologicalKey = clean(biologicalKey,"Biological replicate");
            technicalKey = clean(technicalKey,"Technical replicate");
            if(conditionKey.equalsIgnoreCase(biologicalKey) || conditionKey.equalsIgnoreCase(technicalKey)
                    || biologicalKey.equalsIgnoreCase(technicalKey))
                throw new IllegalArgumentException("Use separate metadata keys for condition and both replicate levels.");
            rows = rows==null? java.util.Map.of():java.util.Map.copyOf(rows);
        }
        private static String clean(String key,String fallback){return key==null||key.isBlank()?fallback:key.strip();}
        static Design defaults(){return new Design(null,null,null,null);}
        Replicate resolve(ProjectImageEntry<?> entry,String name,String imageGroup) {
            var meta=entry==null?java.util.Map.<String,String>of():entry.getMetadata();
            var manual=entry==null?null:rows.get(entry.getID());
            if(manual!=null && name.equals(manual.name()))return manual;
            String group=conditionKey.equals(AnalysisInput.IMAGE_GROUP)?imageGroup:meta.getOrDefault(conditionKey,"");
            String sample=meta.getOrDefault(biologicalKey,"");
            String well=meta.getOrDefault(technicalKey,"");
            if(well.isBlank() && technicalKey.equals("Technical replicate") && meta.containsKey("HCS well"))
                well=meta.getOrDefault("HCS plate","")+" / "+meta.get("HCS well");
            return new Replicate(name,group,sample,well);
        }
    }

    record Settings(Plot plot, boolean annotations, String x, String y, Group group, Summary summary,
                    int bins, String title, int z, int t, List<String> classes, String lut,
                    Double displayMin, Double displayMax, boolean excludeOutside, Double opacity, List<String> imageGroups,
                    Unit unit, Axis axis, Comparison comparison, Double threshold, Design design) {
        Settings {
            if (plot == null || group == null || summary == null)
                throw new IllegalArgumentException("Select a plot type, grouping and statistic.");
            if(!plot.distribution() || unit==null)unit=Unit.OBJECT;
            design=plot==Plot.SUPERPLOT ? (design==null?Design.defaults():design) : null;
            if(!plot.hasAxis() || axis==null)axis=Axis.LINEAR;
            boolean share=plot.positivity() || unit==Unit.IMAGE_POSITIVE;
            if(share && axis!=Axis.FRACTION)axis=Axis.PERCENT;
            if(!share || comparison==null)comparison=Comparison.GT;
            if(!share || threshold==null)threshold=0.0;
            if(!Double.isFinite(threshold))throw new IllegalArgumentException("Enter a finite threshold.");
            if(unit==Unit.IMAGE_COUNT && (axis==Axis.PERCENT || axis==Axis.FRACTION))
                throw new IllegalArgumentException("Use a linear or log axis for counts per image.");
            x = x == null ? "" : x.strip();
            y = y == null ? "" : y.strip();
            title = title == null ? "" : title.strip();
            classes = classes == null ? List.of() : List.copyOf(classes);
            imageGroups = imageGroups == null ? List.of() : List.copyOf(imageGroups);
            if (plot == Plot.PLATE_POSITIVE || plot==Plot.SUPERPLOT) group=Group.NONE;
            else if (group == Group.NONE) {
                if (imageGroups.size() > 1) group = classes.size() > 1 ? Group.GROUP_CLASS : Group.IMAGE_GROUP;
                else if (classes.size() > 1) group = Group.CLASS;
            }
            lut = lut == null || lut.isBlank() ? ColorMaps.getDefaultColorMap().getName() : lut;
            if (opacity == null) opacity = 0.65;
            if (bins < 5 || bins > 150) throw new IllegalArgumentException("Choose 5 to 150 bins.");
            if (z < 1 || t < 1) throw new IllegalArgumentException("Z and timepoint start at 1.");
            if (plot != Plot.SPATIAL && needsX(plot, summary,unit) && x.isBlank()) throw new IllegalArgumentException("Select a measurement.");
            if (plot.needsY() && (y.isBlank() || x.equals(y)))
                throw new IllegalArgumentException("Select two different measurements.");
            if (plot == Plot.SPATIAL) {
                if (!ColorMaps.getColorMaps().containsKey(lut)) throw new IllegalArgumentException("Unknown QuPath LUT: " + lut);
                if (displayMin != null && !Double.isFinite(displayMin) || displayMax != null && !Double.isFinite(displayMax)
                        || displayMin != null && displayMax != null && displayMin.doubleValue() == displayMax.doubleValue())
                    throw new IllegalArgumentException("Enter different finite display limits, or leave them blank for automatic scaling.");
                if (!Double.isFinite(opacity) || opacity < 0 || opacity > 1)
                    throw new IllegalArgumentException("Opacity must be between 0 and 100%.");
            }
        }

        static boolean needsX(Plot plot, Summary summary,Unit unit) {
            return !(plot.distribution() && unit==Unit.IMAGE_COUNT) && ((plot!=Plot.BAR && plot!=Plot.TIME) || summary!=Summary.COUNT);
        }
        boolean needsX() { return needsX(plot, summary,unit); }

        @Override public String toString() {
            if (!title.isEmpty()) return title;
            return x.isEmpty() ? plot.toString() : plot + " · " + x + (plot.needsY() ? " × " + y : "");
        }
    }

    static List<Settings> settings(JsonObject config) {
        if (config.isEmpty()) return List.of();
        if (!config.has("plots")) return List.of(JSON.fromJson(config, Settings.class));
        var settings = new ArrayList<Settings>();
        for (var item : config.getAsJsonArray("plots")) settings.add(JSON.fromJson(item, Settings.class));
        if (settings.isEmpty() || settings.size() > MAX_PLOTS)
            throw new IllegalArgumentException("Add 1 to " + MAX_PLOTS + " plots.");
        return List.copyOf(settings);
    }

    static String groupLabel(String value) {
        return value.isBlank() ? "(Ungrouped)" : value;
    }

    static List<String> numericNames(ImageData<BufferedImage> image, boolean annotations) {
        if (image == null) return List.of();
        var model = measurements(image, objects(image, annotations));
        var columns = new java.util.TreeSet<>(model.getAllNames().stream().filter(model::isNumericMeasurement).toList());
        if (image.getServer().nTimepoints()>1) {
            columns.add("Frame (1-based)");
            if (!timeline(image).isEmpty()) columns.add("Elapsed time (min)");
        }
        return List.copyOf(columns);
    }

    static List<String> classNames(ImageData<BufferedImage> image, boolean annotations) {
        return image == null ? List.of() : objects(image, annotations).stream()
                .map(InteractiveCharts::classification).distinct().sorted().toList();
    }

    static String classification(PathObject object) {
        return object.getPathClass() == null ? "Unclassified" : object.getPathClass().toString();
    }

    private static List<PathObject> objects(ImageData<BufferedImage> image, boolean annotations) {
        var hierarchy = image.getHierarchy();
        return List.copyOf(annotations ? hierarchy.getAnnotationObjects() : hierarchy.getDetectionObjects());
    }

    private static ObservableMeasurementTableData measurements(ImageData<BufferedImage> image, List<PathObject> objects) {
        var model = new ObservableMeasurementTableData();
        model.setImageData(image, objects);
        return model;
    }

    static AnalysisResults generate(List<Settings> plots, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> entries, AnalysisInput live, ScriptJob job,
            String python, BiConsumer<Double, String> progress) throws IOException, InterruptedException {
        if (plots.stream().anyMatch(plot -> plot.plot() == Plot.SPATIAL && plot.x().isBlank()))
            throw new IllegalArgumentException("Select a measurement for the spatial measurement map in Settings.");
        var runtime = ScriptLanguage.PYTHON.runtime(python);
        var snapshot = AnalysisInput.snapshot("Interactive analysis", project, (root, active) ->
                capture(plots, project, entries, live, root, active, progress));
        try (live) {
            var result = job.run(runtime, AnalysisAssets.text("interactive-charts.py"), snapshot);
            if (result.exitCode() == 0 && result.items().stream().anyMatch(item -> item.error() == null && item.path() != null))
                return result;
            try (result) {
                var message = result.items().stream().map(AnalysisResults.Item::error).filter(java.util.Objects::nonNull)
                        .findFirst().orElse(job.logText());
                throw new IOException(message.strip());
            }
        }
    }

    private static JsonObject capture(List<Settings> plots, Project<BufferedImage> project,
            List<ProjectImageEntry<BufferedImage>> entries, AnalysisInput live, Path root, ScriptJob job,
            BiConsumer<Double, String> progress) throws IOException, InterruptedException {
        if (live == null && entries.isEmpty()) throw new IOException("Choose project images or open an image in the viewer.");
        var directory = Files.createDirectory(root.resolve("input"));
        var charts = new JsonArray();
        var sources = new JsonObject();
        int number = 0;
        for (var settings : plots) {
            job.checkCancelled();
            progress.accept(0.7 * number / plots.size(), "Reading measurements · plot " + (number + 1));
            String key = "plot-" + (++number);
            var folder = Files.createDirectory(directory.resolve(key));
            var rows = folder.resolve("objects.tsv");
            var maps = new JsonArray();
            try (var writer = Files.newBufferedWriter(rows)) {
                DelimitedText.writeRow(writer, List.of("Image index", "Image", AnalysisInput.IMAGE_GROUP, "Classification", "Object ID", "X", "Y",
                        "Image X (px)", "Image Y (px)", "Plate", "Well", "Frame", "Minutes", "Condition", "Biological replicate", "Technical replicate"), '\t');
                if (live != null) {
                    var group = live.image.imageGroup();
                    if (settings.imageGroups().isEmpty() || settings.imageGroups().contains(groupLabel(group)))
                        writeImage(settings, live.image.data(), live.image.name(), group, project==null?null:project.getEntry(live.image.data()), live, 1, folder, root, writer, maps, job);
                } else {
                    for (int i = 0; i < entries.size(); i++) {
                        job.checkCancelled();
                        var entry = entries.get(i);
                        var group = AnalysisInput.imageGroup(entry);
                        if (!settings.imageGroups().isEmpty() && !settings.imageGroups().contains(groupLabel(group))) continue;
                        var image = entry.readImageData();
                        try (var server = image.getServer()) {
                            try (var input = settings.plot() == Plot.SPATIAL
                                    ? AnalysisInput.fromProjectEntry(project, entry, image, settings.annotations(), !settings.annotations()) : null) {
                                writeImage(settings, image, entry.getImageName(), group, entry, input, i + 1, folder, root, writer, maps, job);
                            }
                        } catch (IOException | InterruptedException error) {
                            throw error;
                        } catch (Exception error) {
                            throw new IOException("Could not read " + entry.getImageName(), error);
                        }
                    }
                }
            }
            var chart = new JsonObject();
            chart.add("config", JSON.toJsonTree(settings));
            chart.addProperty("source", key);
            chart.add("maps", maps);
            charts.add(chart);
            sources.add(key, AnalysisInput.sourceReference(rows, root, '\t', "utf-8"));
        }
        var request = new JsonObject();
        request.addProperty("version", 1);
        request.addProperty("input_label", "Interactive analysis");
        request.add("charts", charts);
        request.add("sources", sources);
        progress.accept(0.75, "Generating charts");
        return request;
    }

    private static List<Double> timeline(ImageData<BufferedImage> image) {
        var cal=image.getServer().getPixelCalibration();
        var times=new ArrayList<Double>();
        for(int t=0;t<image.getServer().nTimepoints();t++){
            double minutes=(cal.getTimepoint(t)-cal.getTimepoint(0))*cal.getTimeUnit().toNanos(1)/60e9;
            if(!Double.isFinite(minutes) || t>0 && minutes<=times.getLast())return List.of();
            times.add(minutes);
        }
        return times;
    }

    private static double timeValue(String name,int t,List<Double> times) {
        if("Frame (1-based)".equals(name))return t+1;
        if("Elapsed time (min)".equals(name) && t>=0 && t<times.size())return times.get(t);
        return Double.NaN;
    }

    private static void writeImage(Settings settings, ImageData<BufferedImage> image, String imageName, String imageGroup,
            ProjectImageEntry<BufferedImage> entry, AnalysisInput background,
            int index, Path directory, Path root, BufferedWriter writer, JsonArray maps, ScriptJob job)
            throws IOException, InterruptedException {
        var metadata=entry==null?java.util.Map.<String,String>of():entry.getMetadata();
        String well=metadata.getOrDefault("HCS well","");
        String plate=metadata.getOrDefault("HCS plate","");
        if(metadata.containsKey("HCS replicate")) plate+=" · "+metadata.get("HCS replicate");
        var objects = objects(image, settings.annotations()).stream()
                .filter(object -> settings.classes().isEmpty() || settings.classes().contains(classification(object))).toList();
        Replicate rep=settings.design()==null ? new Replicate(imageName,"","","") :
                settings.design().resolve(entry,imageName,imageGroup);
        if (settings.design()!=null && (rep.condition()==null || rep.condition().isBlank() ||
                rep.biological()==null || rep.biological().isBlank()))
            throw new IllegalArgumentException("SuperPlot needs a condition and a biological replicate for "+imageName+
                    ". Set project metadata or choose Edit design in the plot settings.");
        String technical=rep.technical()==null || rep.technical().isBlank() ? "Image #"+index : rep.technical();
        var times=timeline(image);
        if (settings.plot()==Plot.TIME || settings.plot()==Plot.AUTOCORRELATION) {
            // Measure Frames may have a user-supplied clock, including irregular times.
            var observed=new java.util.TreeMap<Integer,Double>();
            for(var object:objects) {
                if(!"Frame measurements".equals(classification(object)) || object.getROI()==null)continue;
                var m=object.getMeasurementList();
                double v=m.containsKey("Time (min)") ? m.get("Time (min)") :
                        m.containsKey("Time (s)") ? m.get("Time (s)")/60.0 :
                        m.containsKey("Time (h)") ? m.get("Time (h)")*60.0 : Double.NaN;
                if(Double.isFinite(v)){
                    int frame=object.getROI().getT();
                    var old=observed.putIfAbsent(frame,v);
                    if(old!=null && Double.compare(old,v)!=0)
                        throw new IllegalArgumentException("Select one frame series with a consistent time axis.");
                }
            }
            if(observed.size()==image.getServer().nTimepoints() && observed.firstKey()==0 &&
                    observed.lastKey()==observed.size()-1)
                times=List.copyOf(observed.values());
            // Frame rows keep empty frames in counts. Missing intensities remain gaps.
            for(int t=0;t<image.getServer().nTimepoints();t++)
                DelimitedText.writeRow(writer,List.of(Integer.toString(index),imageName,imageGroup,"","","","","","",plate,well,
                        Integer.toString(t+1),times.isEmpty()?"":times.get(t).toString(),"","",""),'\t');
        }
        if (objects.isEmpty()) {
            if(settings.plot()!=Plot.TIME && !settings.needsX() && settings.group()!=Group.CLASS && settings.group()!=Group.GROUP_CLASS)
                DelimitedText.writeRow(writer,List.of(Integer.toString(index),imageName,imageGroup,"","","","","","",plate,well,"","",rep.condition(),rep.biological(),technical),'\t');
            return;
        }
        var spatial = settings.plot() == Plot.SPATIAL;
        var model = settings.needsX() ? measurements(image, objects) : null;
        boolean xAvailable = model != null && model.isNumericMeasurement(settings.x());
        boolean yAvailable = settings.plot().needsY() && model != null && model.isNumericMeasurement(settings.y());
        var mapped = new ArrayList<MeasurementMaps.Sample>();
        var row = new ArrayList<String>(9);
        for (var object : objects) {
            job.checkCancelled();
            int frame=object.getROI()==null ? 0 : object.getROI().getT();
            double x = xAvailable ? model.getNumericValue(object, settings.x()) : timeValue(settings.x(),frame,times);
            double y = yAvailable ? model.getNumericValue(object, settings.y()) : timeValue(settings.y(),frame,times);
            if (settings.needsX() && !Double.isFinite(x) || settings.plot().needsY() && !Double.isFinite(y)) continue;
            var roi = object.getROI();
            var label = classification(object);
            if (spatial) {
                if (roi == null || roi.isEmpty() || roi.getZ() != settings.z() - 1 || roi.getT() != settings.t() - 1) continue;
                mapped.add(new MeasurementMaps.Sample(roi, label, x));
            }
            row.clear();
            row.add(Integer.toString(index));
            row.add(imageName);
            row.add(imageGroup);
            row.add(label);
            row.add(object.getID().toString());
            row.add(Double.isFinite(x) ? Double.toString(x) : "");
            row.add(Double.isFinite(y) ? Double.toString(y) : "");
            row.add(roi == null ? "" : Double.toString(roi.getCentroidX()));
            row.add(roi == null ? "" : Double.toString(roi.getCentroidY()));
            row.add(plate);
            row.add(well);
            row.add(Integer.toString(frame+1));
            row.add(frame>=0 && frame<times.size()?times.get(frame).toString():"");
            row.add(rep.condition());row.add(rep.biological());row.add(technical);
            DelimitedText.writeRow(writer, row, '\t');
        }
        if (!mapped.isEmpty()) {
            var heading = settings.group() == Group.IMAGE_GROUP || settings.group() == Group.GROUP_CLASS
                    ? groupLabel(imageGroup) + " · " + imageName : imageName;
            if(image.getServer().nTimepoints()>1) {
                heading += " · T " + settings.t();
                if (settings.t()<=times.size())
                    heading += String.format(java.util.Locale.ROOT, " (%.2f min)",times.get(settings.t()-1));
            }
            MeasurementMaps.render(settings, background, heading, index, mapped, directory, root, maps, job);
        }
    }

    private InteractiveCharts() {}
}
