import qupath.ext.cianalysis.GroovyResults

String sourceName = null
int maxObjects = 250
def results = new GroovyResults(args[0])
if (!results.hasImage())
    throw new IllegalArgumentException('Use one QuPath image to render classification overlays.')
def source = sourceName ?: results.preferredSource()
def input = results.readTable(source)
if (!input.columns().containsAll(['Classification', 'Object ID']))
    throw new IllegalArgumentException('Select annotations or detections with classifications.')
def groups = input.rows().findAll { it['Object ID'] }.groupBy { it['Classification']?.trim() ?: 'Unclassified' }
def palette = ['#41D69A', '#E49B48', '#68ACEE', '#CA92E4', '#E47888']
def overlays = []
groups.keySet().sort().eachWithIndex { name, index ->
    String color = palette[index % palette.size()]
    groups[name].take(Math.max(0, maxObjects - overlays.size())).each { row ->
        overlays << [source: source, object_id: row['Object ID'], mode: 'outline', color: color]
    }
}
if (!overlays)
    throw new IllegalArgumentException('No objects available for the overlay.')
results.addResult([kind: 'qupath_image', title: 'Classification overlays', overlays: overlays])
results.table('classification-counts', 'Classification counts', ['Classification', 'Count'],
        groups.collect { name, rows -> [name, rows.size()] }, null)
println "${overlays.size()} objects shown across ${groups.size()} classes"
results.writeResults()
