import qupath.ext.cianalysis.GroovyResults

// Leave empty to use the first populated ROI mean-intensity column.
String measurementName = null
def results = new GroovyResults(args[0])
def input = results.readTable('annotations')
def column = measurementName ?: input.columns().find { name ->
    (name ==~ /ROI:.*: Mean/) && input.rows().any { row -> Double.isFinite(GroovyResults.number(row[name])) }
}
if (!column || !input.columns().contains(column))
    throw new IllegalArgumentException('Choose an existing ROI mean column in Input Preview or set measurementName.')

def values = new LinkedHashMap()
def rows = []
input.rows().eachWithIndex { row, index ->
    double value = GroovyResults.number(row[column])
    if (Double.isFinite(value)) {
        String label = "${index + 1} ${row['Name'] ?: 'Annotation'}"
        values[label] = value
        rows << [row['Object ID'], label, value]
    }
}
results.table('annotation-intensity', 'Annotation measurements', ['Object ID', 'Annotation', column], rows, 'annotations')
results.bars('annotation-intensity', 'Mean intensity by annotation', column, values)
println "${rows.size()} annotations with finite values for ${column}"
results.writeResults()
