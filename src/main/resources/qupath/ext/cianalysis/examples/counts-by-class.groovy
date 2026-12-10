import qupath.ext.cianalysis.GroovyResults

String sourceName = null
def results = new GroovyResults(args[0])
def source = sourceName ?: results.preferredSource()
def input = results.readTable(source)
if (!input.columns().contains('Classification'))
    throw new IllegalArgumentException('Choose an input with a Classification column.')
def counts = input.rows().countBy { it['Classification']?.trim() ?: 'Unclassified' }
        .sort { first, second -> second.value <=> first.value ?: first.key <=> second.key }
results.table('counts-by-class', 'Classification counts', ['Classification', 'Count'],
        counts.collect { name, count -> [name, count] }, null)
results.bars('counts-by-class', 'Counts by classification', 'Objects', counts)
counts.each { name, count -> println "${name}: ${count}" }
results.writeResults()
