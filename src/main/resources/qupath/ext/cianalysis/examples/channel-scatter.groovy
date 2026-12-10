import qupath.ext.cianalysis.GroovyResults

String sourceName = null
String xMeasurement = null  // Prefer two channel mean-intensity columns when available.
String yMeasurement = null
def results = new GroovyResults(args[0])
def source = sourceName ?: results.preferredSource()
def input = results.readTable(source)
def ignored = ['Object ID', 'Image', 'Project Image', 'Project Entry ID', 'Z-slice', 'Timepoint']
def numeric = input.columns().findAll { name ->
    !ignored.contains(name) && !name.startsWith('Centroid') &&
            input.rows().any { row -> Double.isFinite(GroovyResults.number(row[name])) }
}.sort { name -> name.endsWith(': Mean') ? 0 : 1 }
def columnX = xMeasurement ?: numeric.find { it != yMeasurement }
def columnY = yMeasurement ?: numeric.find { it != columnX }
if (!columnX || !columnY || columnX == columnY || !input.columns().containsAll([columnX, columnY]))
    throw new IllegalArgumentException('Choose two different numeric measurement columns from Input Preview.')
def rows = input.rows().findAll {
    Double.isFinite(GroovyResults.number(it[columnX])) && Double.isFinite(GroovyResults.number(it[columnY]))
}
def headers = ['Project Image', 'Project Entry ID', 'Object ID', columnX, columnY]
        .findAll { input.columns().contains(it) }
results.table('channel-points', 'Paired measurements', headers, rows.collect { row -> headers.collect { row[it] } }, source)
def plot = results.scatter('channel-scatter', 'Two-channel scatter', columnX, columnY,
        rows.collect { GroovyResults.number(it[columnX]) }, rows.collect { GroovyResults.number(it[columnY]) })
if (results.hasImage() && source in ['annotations', 'detections'] && headers.contains('Object ID'))
    plot.scatter = [path: 'channel-points.csv', x_column: columnX, y_column: columnY,
                    source: source, object_id_column: 'Object ID']
println "${rows.size()} objects with paired values"
results.writeResults()
