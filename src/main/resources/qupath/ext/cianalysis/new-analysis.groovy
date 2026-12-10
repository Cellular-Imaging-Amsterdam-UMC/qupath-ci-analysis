/** Summarize one numeric measurement and optionally show the highest values on the live image. */
import qupath.ext.cianalysis.GroovyResults

String sourceName = null      // Use detections, annotations, or another input listed in Input Preview.
String measurementName = null // Set an exact column name, or use the first populated measurement.

def results = new GroovyResults(args[0])
def source = sourceName ?: results.preferredSource()
def input = results.readTable(source)
def ignored = ['Object ID', 'Image', 'Project Image', 'Project Entry ID', 'Z-slice', 'Timepoint']
def candidates = input.columns().findAll { !ignored.contains(it) && !it.startsWith('Centroid') }
def column = measurementName ?: candidates.find { name ->
    input.rows().any { row -> Double.isFinite(GroovyResults.number(row[name])) }
}
if (!column || !input.columns().contains(column))
    throw new IllegalArgumentException('Choose a numeric measurement from Input Preview.')

def rows = input.rows().findAll { Double.isFinite(GroovyResults.number(it[column])) }
if (!rows)
    throw new IllegalArgumentException("No finite values for ${column}.")
def headers = ['Project Image', 'Project Entry ID', 'Object ID', column].unique()
        .findAll { input.columns().contains(it) }
results.table('measurements', 'Measurements', headers, rows.collect { row -> headers.collect { row[it] } }, source)

def values = rows.collect { GroovyResults.number(it[column]) }
double low = values.min()
double high = values.max()
int binCount = low == high ? 1 : 12
double step = low == high ? 1 : (high - low) / binCount
int[] counts = new int[binCount]
values.each { value ->
    int bin = Math.min(binCount - 1, (int) Math.floor((value - low) / step))
    counts[bin]++
}
def bars = new LinkedHashMap()
counts.eachWithIndex { count, index ->
    String label = String.format(Locale.ROOT, '%d · %.4g', index + 1, low + index * step)
    bars[label] = count
}
results.bars('distribution', 'Measurement distribution', "Objects per bin · ${column}".toString(), bars)

if (results.hasImage() && source in ['annotations', 'detections'] && headers.contains('Object ID')) {
    def overlays = rows.findAll { it['Object ID'] }.sort(false) { -GroovyResults.number(it[column]) }.take(25).collect {
        [source: source, object_id: it['Object ID'], mode: 'outline', color: '#41D69A']
    }
    if (overlays)
        results.addResult([kind: 'qupath_image', title: 'Highest measurements', overlays: overlays])
}
println "${source}: ${rows.size()} finite values for ${column}"
results.writeResults()
