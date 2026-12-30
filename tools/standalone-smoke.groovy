import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javafx.application.ColorScheme
import javafx.application.Platform
import javafx.embed.swing.SwingFXUtils
import javafx.scene.control.DialogPane
import javafx.scene.input.Clipboard
import javafx.stage.Stage
import javafx.stage.Window
import qupath.lib.gui.QuPathGUI
import qupath.lib.gui.prefs.PathPrefs
import qupath.lib.gui.prefs.QuPathStyleManager
import qupath.lib.images.ImageData
import qupath.lib.images.servers.ImageServers
import qupath.lib.objects.PathObjects
import qupath.lib.objects.classes.PathClass
import qupath.lib.projects.Projects
import qupath.lib.regions.ImagePlane
import qupath.lib.roi.ROIs

def work = Path.of(System.getenv('CI_ANALYSIS_TEST_WORK'))
def imagePath = Path.of(System.getenv('CI_ANALYSIS_TEST_IMAGE'))
def userPath = Path.of(System.getenv('CI_ANALYSIS_TEST_USER_PATH'))
def testR = System.getenv('CI_ANALYSIS_TEST_RSCRIPT') != null
PathPrefs.userPathProperty().set(userPath.toString())

def onFx = { Closure action ->
    def task = new FutureTask(action as Callable)
    Platform.runLater(task)
    task.get(30, TimeUnit.SECONDS)
}
def waitFor = { String name, Closure check ->
    def end = System.nanoTime() + TimeUnit.SECONDS.toNanos(65)
    while (System.nanoTime() < end) {
        def value = onFx(check)
        if (value)
            return value
        Thread.sleep(100)
    }
    throw new IllegalStateException("Timed out waiting for $name")
}
def findStage = { String title ->
    Window.windows.find { it instanceof Stage && it.showing && it.title == title }
}
def field = { Object object, String name ->
    def field = object.class.getDeclaredField(name)
    assert field.trySetAccessible()
    field.get(object)
}

def startup = new FutureTask({
    Platform.setImplicitExit(false)
    QuPathGUI.createInstance(new Stage())
} as Callable)
Platform.startup(startup)
def gui = startup.get(30, TimeUnit.SECONDS)
def previousClipboard = [:]
def clipboardChanged = false

try {
    def menu = waitFor('CI Analysis extension menu') {
        gui.getMenu('Extensions', false)?.items?.find { it.text == 'CI Analysis' }
    }
    def action = onFx {
        assert menu.graphic != null
        def siblingNames = gui.getMenu('Extensions', false).items*.text
        assert siblingNames.contains('CI Denoise')
        assert siblingNames.contains('CI Deconvolve')
        menu.items.find { it.text == 'Open Analysis…' }
    }
    assert action?.onAction != null
    def installed = Path.of(action.onAction.class.protectionDomain.codeSource.location.toURI())
    assert installed.toRealPath() == userPath.resolve('extensions').resolve(System.getenv('CI_ANALYSIS_TEST_JAR')).toRealPath()
    def ownerField = action.onAction.class.declaredFields.find { it.type.name == 'qupath.ext.cianalysis.CIAnalysisExtension' }
    assert ownerField.trySetAccessible()
    def extension = ownerField.get(action.onAction)
    def loader = extension.class.classLoader

    def projectFolder = Files.createDirectory(work.resolve('Smoke Project'))
    def project = Projects.createProject(projectFolder.toFile(), BufferedImage.class)
    project.syncChanges()
    def scripts = Files.createDirectories(projectFolder.resolve('pythonscripts'))
    def projectScript = scripts.resolve('example.py')
    Files.writeString(projectScript, "print('saved example')\n")

    def server = ImageServers.buildServer(imagePath.toUri())
    assert server.width >= 180 && server.height >= 180
    def data = new ImageData(server, server.isRGB() ? ImageData.ImageType.OTHER : ImageData.ImageType.FLUORESCENCE)
    def plane = ImagePlane.getDefaultPlane()
    def anno = PathObjects.createAnnotationObject(ROIs.createRectangleROI(30, 31, 110, 95, plane))
    def first = PathObjects.createDetectionObject(ROIs.createRectangleROI(45, 49, 23, 20, plane), PathClass.fromString('Positive'))
    def second = PathObjects.createDetectionObject(ROIs.createRectangleROI(92, 70, 16, 15, plane))
    def name = 'Marker µm'
    anno.measurementList.put(name, 4.125)
    first.measurementList.put(name, 12.3456789)
    first.setName('Célula α')
    second.setName('Secondary cell')
    data.hierarchy.addObjects([anno, first, second])

    onFx {
        gui.setProject(project)
        gui.stage.show()
        action.fire()
    }
    def stage = waitFor('Analysis window') { findStage('CI Analysis') }
    def mcpRoot = Path.of(System.getenv('CI_ANALYSIS_TEST_MCP'))
    def descriptor = mcpRoot.resolve('session.json')
    waitFor('automatic MCP startup on open') { Files.isRegularFile(descriptor) }
    def window = field(extension, 'window')
    def control = { String id -> stage.scene.lookup('#' + id) }
    def selectProjectScript = { String filename ->
        def menuButton = control('analysis-project-scripts')
        menuButton.show()
        def item = menuButton.items.find { it.text == filename }
        assert item != null
        item.fire()
        menuButton.hide()
    }
    onFx {
        assert control('analysis-editor').text.isBlank()
        assert control('analysis-run').disabled && control('analysis-run-batch').disabled
        selectProjectScript('example.py')
        assert control('analysis-script-name').text == 'example.py'
        stage.close()
        action.fire()
    }
    stage = waitFor('Reopened Analysis window') { findStage('CI Analysis') }
    onFx {
        assert control('analysis-editor').text == "print('saved example')\n"
        assert !control('analysis-run').disabled
        stage.close()
    }
    Files.move(projectScript, scripts.resolve('different-script.py'))
    onFx { action.fire() }
    stage = waitFor('Analysis window after script was renamed') { findStage('CI Analysis') }
    onFx {
        assert control('analysis-editor').text.isBlank()
        assert control('analysis-status').text.contains('example.py')
        assert control('analysis-run').disabled && control('analysis-run-batch').disabled
    }
    Files.move(scripts.resolve('different-script.py'), projectScript)
    def anotherFolder = Files.createDirectory(work.resolve('Another Project'))
    def anotherProject = Projects.createProject(anotherFolder.toFile(), BufferedImage.class)
    anotherProject.syncChanges()
    def anotherScripts = Files.createDirectories(anotherFolder.resolve('pythonscripts'))
    Files.writeString(anotherScripts.resolve('another.py'), "print('another project')\n")
    onFx {
        gui.setProject(anotherProject)
        assert control('analysis-editor').text.isBlank()
        assert control('analysis-run').disabled
        selectProjectScript('another.py')
        gui.viewer.setImageData(new ImageData(ImageServers.buildServer(imagePath.toUri())))
        gui.viewer.setImageData(new ImageData(ImageServers.buildServer(imagePath.toUri())))
        assert control('analysis-script-name').text == 'another.py'
        gui.setProject(project)
        gui.viewer.setImageData(data)
        assert control('analysis-script-name').text == 'example.py'
    }
    window = field(extension, 'window')
    println 'PASS: editor restores the project script across reopen and image changes and requires a choice if it is missing.'
    def edit = { String script -> control('analysis-editor').load(script) }
    def launch = { onFx { control('analysis-run').fire() } }
    def finished = {
        waitFor('analysis run to finish') { !control('analysis-run').disabled }
    }
    def tabs = { control('analysis-output-tabs') }
    def show = { String text ->
        onFx { tabs().selectionModel.select(tabs().tabs.find { it.text == text }); stage.scene.root.layout() }
    }
    def status = { control('analysis-status').text }
    def log = { control('analysis-log').text }
    onFx {
        assert stage.icons.first().pixelReader.getColor(5, 6).green > stage.icons.first().pixelReader.getColor(5, 6).red
        assert tabs().tabs*.text == ['Text', 'Tables', 'Plots', 'Images']
        assert control('analysis-editor').paragraphGraphicFactory != null
        control('analysis-examples').items.find { it.text == 'Measurement summary' }.fire()
        assert control('analysis-editor').text.contains('TOP_ROWS =')
        control('analysis-annotations').selected = true
    }
    onFx { control('analysis-settings').fire() }
    def settings = waitFor('Python settings') { findStage('CI Analysis Settings') }
    onFx { settings.scene.root.lookupAll('.button').find { it.text == 'Test Python' }.fire() }
    def pythonReport = waitFor('bundled Python import check') {
        def detail = settings.scene.lookup('#analysis-python-status').text
        detail.startsWith('Checking Python') ? null : detail
    }
    assert pythonReport.startsWith('Python is ready.') : pythonReport
    if (testR) {
        onFx {
            assert settings.scene.lookup('#analysis-rscript-path').text.isBlank()
            assert settings.scene.lookup('#analysis-rscript-status').text.contains(System.getenv('CI_ANALYSIS_TEST_RSCRIPT'))
            settings.scene.root.lookupAll('.button').find { it.text == 'Test R' }.fire()
        }
        def rReport = waitFor('bundled R import check') {
            def detail = settings.scene.lookup('#analysis-rscript-status').text
            detail.startsWith('Checking R') ? null : detail
        }
        assert rReport.startsWith('R is ready.') && rReport.contains('svglite:') : rReport
    }
    onFx {
        assert settings.scene.lookup('#analysis-python-status').text.contains('matplotlib:')
        settings.scene.root.lookupAll('.button').find { it.text == 'Cancel' }.fire()
    }
    launch()
    finished()
    onFx {
        assert status() == 'Finished.' : log()
        assert log().contains('Annotations: 1 objects')
        assert log().contains('Detections: 2 objects')
        assert tabs().selectionModel.selectedItem.text == 'Plots'
    }
    show('Images')
    waitFor('starter overlay images') { control('analysis-images-image')?.image != null }
    onFx {
        assert control('analysis-images-items').items*.title() == ['Annotations overlay', 'Detections overlay']
    }
    println 'PASS: shipped starter produced results for both live sources in the installed GUI.'
    def scriptLanguage = loader.loadClass('qupath.ext.cianalysis.ScriptLanguage')
    for (def language : testR ? ['PYTHON', 'R'] : ['PYTHON']) {
        onFx {
            control('analysis-script-language').value = Enum.valueOf(scriptLanguage, language)
            control('analysis-new').fire()
            assert control('analysis-editor').text.contains('distribution.svg')
            assert control('analysis-script-name').text == (language == 'R' ? 'analysis.R' : 'analysis.py')
            if (language == 'R') {
                assert control('analysis-examples').items*.text == ['Measurement summary']
                control('analysis-examples').items.first().fire()
                assert control('analysis-script-language').value.name() == 'R'
                assert control('analysis-script-name').text == 'measurement-summary.R'
                assert control('analysis-editor').text.contains('jsonlite::fromJSON')
            }
            control('analysis-annotations').selected = false
            control('analysis-detections').selected = true
        }
        launch()
        finished()
        onFx {
            assert status() == 'Finished.' : log()
            assert log().contains('detections: 2 rows')
            assert tabs().selectionModel.selectedItem.text == 'Plots'
            def output = field(field(window, 'output'), 'results')
            assert output.provenance().language().name() == language
            assert output.provenance().runtimeVersion() != 'Unavailable'
            assert output.items()*.kind()*.name() == ['TABLE', 'PLOT', 'IMAGE']
            assert output.items().every { it.error() == null }
            assert output.items()[0].idColumn() == 'Object ID'
            assert output.items()[1].svg() != null
        }
    }
    println 'PASS: New creates runnable language templates with the same four output types.'
    def groovy = Enum.valueOf(scriptLanguage, 'GROOVY')
    def extraMeasurements = ['ROI: Channel 1: Mean', 'ROI: Channel 2: Mean']
    onFx {
        anno.measurementList.put(extraMeasurements[0], 4.0)
        first.measurementList.put(extraMeasurements[0], 6.0)
        first.measurementList.put(extraMeasurements[1], 10.0)
        second.measurementList.put(extraMeasurements[0], 12.0)
        second.measurementList.put(extraMeasurements[1], 18.0)
        control('analysis-script-language').value = groovy
        assert control('analysis-script-name').text == 'analysis.groovy'
        assert control('analysis-examples').items*.text == ['Measurement summary', 'Mean intensity by annotation',
                'Counts by classification', 'Two-channel scatter', 'Classification overlays']
    }
    def groovyExamples = [
        'Measurement summary': ['TABLE', 'PLOT', 'IMAGE'],
        'Mean intensity by annotation': ['TABLE', 'PLOT'],
        'Counts by classification': ['TABLE', 'PLOT'],
        'Two-channel scatter': ['TABLE', 'PLOT'],
        'Classification overlays': ['IMAGE', 'TABLE']
    ]
    groovyExamples.each { title, expectedKinds ->
        onFx {
            control('analysis-annotations').selected = true
            control('analysis-detections').selected = true
            control('analysis-examples').items.find { it.text == title }.fire()
            assert control('analysis-script-language').value == groovy
            assert control('analysis-script-name').text.endsWith('.groovy')
        }
        launch()
        finished()
        onFx {
            def output = field(field(window, 'output'), 'results')
            assert status() == 'Finished.' : log()
            assert output.provenance().language() == groovy
            assert output.items()*.kind()*.name() == expectedKinds : title
            assert output.items().every { it.error() == null } : output.items()*.error()
            assert output.items().findAll { it.kind().name() == 'PLOT' }.every { it.svg() != null }
            if (title == 'Two-channel scatter')
                assert output.items().find { it.kind().name() == 'PLOT' }.scatter() != null
        }
    }
    onFx { [anno, first, second].each { object -> extraMeasurements.each { object.measurementList.remove(it) } } }
    println 'PASS: five QuPath Groovy examples produced tables, PNG/SVG plots and overlays in the installed GUI.'
    onFx { edit('println "Groovy interruption test"\nThread.sleep(15000L)') }
    launch()
    waitFor('running Groovy before interruption') { log().contains('Groovy interruption test') }
    onFx { control('analysis-stop').fire() }
    finished()
    onFx {
        assert status() == 'Run stopped.' : log()
        def saved = window.class.getDeclaredField('savedText')
        assert saved.trySetAccessible()
        saved.set(window, control('analysis-editor').text)
    }


    onFx {
        control('analysis-script-language').value = Enum.valueOf(scriptLanguage, 'PYTHON')
        control('analysis-annotations').selected = true
        assert control('analysis-examples').items*.text == ['Measurement summary', 'Mean intensity by annotation', 'Counts by classification',
                'Two-channel scatter', 'Classification overlays']
        control('analysis-examples').items.find { it.text == 'Mean intensity by annotation' }.fire()
        assert control('analysis-editor').text.contains('MEASUREMENT_COLUMNS = ()')
        control('analysis-input-preview').fire()
    }
    def inputPreview = waitFor('optional modeless input preview') { findStage('Input Preview') }
    waitFor('input preview counts and columns') {
        def previewText = inputPreview.scene.lookup('#analysis-input-preview-text').text
        previewText.contains('annotations · 1 object ·') && previewText.contains('Marker µm')
    }
    onFx {
        assert !control('analysis-run').disabled
        inputPreview.hide()
        control('analysis-annotations').selected = false
        control('analysis-detections').selected = false
        control('analysis-run').fire()
        assert !control('analysis-run').disabled
        assert status().contains('Choose Annotations, Detections, or both.')
        control('analysis-annotations').selected = true
        control('analysis-detections').selected = true
    }

    def overlayScript = '''
import json
import pathlib
import shutil
import sys

import matplotlib.pyplot as plt
import pandas as pd

root = pathlib.Path(sys.argv[1]).parent
request = json.loads((root / "request.json").read_text(encoding="utf-8"))
output = root / "output"
d = request["sources"]["detections"]
table = pd.read_csv(root / d["path"], sep=d["delimiter"], encoding=d["encoding"])
assert table["Marker µm"].isna().sum() == 1
hit = table.loc[table["Marker µm"].idxmax()]
assert hit["Name"] == "Célula α"
assert abs(hit["Marker µm"] - 12.3456789) < 1e-5
table = table.sort_values("Marker µm", ascending=False, na_position="last").reset_index(drop=True)
table["Plot X"] = range(1, len(table) + 1)
table["Plot Y"] = range(11, 11 + len(table))
table.to_csv(output / "table.csv", index=False)
plt.plot([0, 1], [1, 0])
plt.savefig(output / "plot.png")
plt.savefig(output / "plot.svg")
shutil.copyfile(output / "plot.png", output / "generated.png")
shutil.copyfile(output / "plot.png", output / "png-only.png")
shutil.copyfile(output / "plot.svg", output / "vector-only.svg")
key = {"source": "detections", "object_id": hit["Object ID"], "mode": "fill", "color": "#ff0000", "label": "Positive"}
r = {"x": 31, "y": 37, "width": 150, "height": 130, "z": 0, "t": 0}
parts = [
    {"kind":"table", "path":"table.csv", "title":"Objects", "source":"detections", "object_id_column":"Object ID"},
    {"kind":"image", "path":"generated.png", "title":"Script image"},
    {"kind":"plot", "path":"plot.png", "title":"Linked scatter", "scatter":
        {"path":"table.csv", "x_column":"Plot X", "y_column":"Plot Y", "source":"detections", "object_id_column":"Object ID"}},
    {"kind":"plot", "svg":"vector-only.svg", "title":"SVG only"},
    {"kind":"plot", "path":"png-only.png", "title":"PNG only"},
    {"kind":"qupath_image", "title":"Overlay", "region":r, "overlays":[key]},
    {"kind":"qupath_image", "title":"Undecorated", "region":r, "overlays":[key], "scale_bar":False, "legend":False},
    {"kind":"qupath_image", "title":"Base", "region":r},
    {"kind":"qupath_image", "title":"Invalid plane", "region":dict(r, z=999)},
]
(output / "results.json").write_text(json.dumps({"version": 1, "items": parts}), encoding="utf-8")
print("Four output types verified")
'''
    onFx { edit(overlayScript) }
    launch()
    finished()
    onFx { assert status() == 'Finished.' : log() }
    show('Images')
    def selectImage = { String title ->
        onFx {
            def box = control('analysis-images-items')
            box.selectionModel.select(box.items.find { it.title() == title })
        }
        waitFor(title + ' displayed') { control('analysis-images-image')?.image }
    }
    def overlay = selectImage('Overlay')
    def base = selectImage('Base')
    def undecorated = selectImage('Undecorated')
    assert overlay.width == 150 && overlay.height == 130
    assert overlay.pixelReader.getArgb(23, 20) != base.pixelReader.getArgb(23, 20)
    assert overlay.pixelReader.getArgb(80, 85) == base.pixelReader.getArgb(80, 85)
    assert data.server.pixelCalibration.hasPixelSizeMicrons()
    assert (100..<126).any { int y -> (3..<69).any { int x ->
        overlay.pixelReader.getArgb(x, y) != undecorated.pixelReader.getArgb(x, y) } }
    assert (100..<126).any { int y -> (80..<147).any { int x ->
        overlay.pixelReader.getArgb(x, y) != undecorated.pixelReader.getArgb(x, y) } }
    assert first.pathClass == PathClass.fromString('Positive')
    assert data.hierarchy.detectionObjects.size() == 2
    assert selectImage('Script image').width > 0
    onFx {
        def box = control('analysis-images-items')
        assert box.items.find { it.title() == 'Invalid plane' }.error().contains('outside the source image')
    }
    selectImage('Overlay')
    onFx {
        def clipboard = Clipboard.systemClipboard
        clipboard.contentTypes.each { flavor ->
            def value = clipboard.getContent(flavor)
            if (value != null)
                previousClipboard.put(flavor, value)
        }
        clipboardChanged = true
        assert !control('analysis-images-save').disabled
        control('analysis-images-copy').fire()
        assert clipboard.hasImage()
        assert clipboard.image.width == 150
        assert clipboard.image.pixelReader.getArgb(23, 20) == overlay.pixelReader.getArgb(23, 20)
        control('analysis-images-viewer').fire()
        assert Math.abs(gui.viewer.getCenterPixelX() - 106.0) < 0.01
        assert gui.viewer.getZPosition() == 0
        assert gui.viewer.getTPosition() == 0
        ImageIO.write(SwingFXUtils.fromFXImage(stage.scene.root.snapshot(null, null), null), 'PNG', work.resolve('images-tab.png').toFile())
    }
    def pane = field(window, 'output')
    def imageResult = field(pane, 'results').items().find { it.title() == 'Overlay' }
    def writer = pane.class.getDeclaredMethod('writeItem', imageResult.class, Path.class)
    assert writer.trySetAccessible()
    def savedImage = work.resolve('rendered-overlay.png')
    writer.invoke(null, imageResult, savedImage)
    assert ImageIO.read(savedImage.toFile()).getRGB(23, 20) == overlay.pixelReader.getArgb(23, 20)
    assert ImageIO.read(savedImage.toFile()).getRGB(26, 111) == overlay.pixelReader.getArgb(26, 111)

    show('Tables')
    waitFor('table rows') { control('analysis-tables-table')?.items?.size() == 2 }
    onFx {
        def table = control('analysis-tables-table')
        def nameColumn = table.columns.findIndexOf { it.text == 'Name' }
        def row = table.items.find { it[nameColumn] == 'Célula α' }
        table.selectionModel.select(row)
        control('analysis-tables-viewer').fire()
        assert gui.viewer.selectedObject == first
        assert !control('analysis-tables-save').disabled
    }
    waitFor('selected table row on the clipboard') {
        control('analysis-tables-copy').fire()
        Clipboard.systemClipboard.string?.contains('Célula α')
    }
    show('Plots')
    waitFor('interactive scatter with points') {
        control('analysis-interactive-chart')?.data?.first()?.data?.first()?.node != null
    }
    onFx {
        gui.viewer.setSelectedObject(null)
        def linkedTable = field(field(pane, 'tables'), 'table')
        linkedTable.selectionModel.clearSelection()
        def chart = control('analysis-interactive-chart')
        def point = chart.data.first().data.first().node
        point.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                0, 0, 0, 0, javafx.scene.input.MouseButton.PRIMARY, 1,
                false, false, false, false, false, false, false, false, false, false, null))
        assert gui.viewer.selectedObject == first
        assert linkedTable.selectionModel.selectedItem.contains(first.ID.toString())
        assert control('analysis-plots-interactive').selected
        control('analysis-plots-interactive').selected = false
    }
    waitFor('plot loaded') { control('analysis-plots-image')?.image }
    waitFor('PNG plot on the clipboard') {
        control('analysis-plots-copy').fire()
        Clipboard.systemClipboard.hasImage()
    }
    onFx {
        assert control('analysis-plots-save-svg').visible
        control('analysis-plots-copy-svg').fire()
    }
    def vectorResult = field(pane, 'results').items().find { it.title() == 'Linked scatter' }
    waitFor('SVG copied as vector and XML') {
        def format = javafx.scene.input.DataFormat.lookupMimeType('image/svg+xml')
        format && Clipboard.systemClipboard.hasContent(format) && Clipboard.systemClipboard.string?.contains('<svg')
    }
    onFx { assert Clipboard.systemClipboard.string == Files.readString(vectorResult.svg()) }
    def vectorExport = loader.loadClass('qupath.ext.cianalysis.SvgPlot')
        .getDeclaredMethod('export', vectorResult.class, int.class, int.class)
    assert vectorExport.trySetAccessible()
    def savedSvg = work.resolve('saved-plot.svg')
    Files.write(savedSvg, (byte[]) vectorExport.invoke(null, vectorResult, 0, 0))
    assert Files.mismatch(savedSvg, vectorResult.svg()) == -1L
    onFx {
        def picker = control('analysis-plots-items')
        assert picker.items*.title() == ['Linked scatter', 'SVG only', 'PNG only']
        picker.value = picker.items[1]
        assert control('analysis-plots-copy').text == 'Copy SVG'
        assert !control('analysis-plots-copy').disabled
        picker.value = picker.items.last()
    }
    waitFor('PNG-only plot loaded') { !control('analysis-plots-copy-svg').disabled }
    onFx { control('analysis-plots-copy-svg').fire() }
    def wrapped = waitFor('PNG-only plot copied as SVG') {
        def contents = Clipboard.systemClipboard.string
        contents?.contains('data:image/png;base64,') ? contents : null
    }
    def png = field(pane, 'results').items().find { it.title() == 'PNG only' }
    def pngBase64 = Base64.encoder.encodeToString(Files.readAllBytes(png.path()))
    assert wrapped.contains(pngBase64)
    show('Text')
    waitFor('analysis text ready to copy') { log().contains('Four output types verified') }
    onFx { control('analysis-text-copy').fire() }
    waitFor('analysis text copied') { Clipboard.systemClipboard.string?.contains('Four output types verified') }
    println 'PASS: Images displays native overlay and Python PNG; pixel, clipboard, and viewer checks passed for the four tabs.'
    onFx { assert !control('analysis-save-run').disabled }
    def runArchive = loader.loadClass('qupath.ext.cianalysis.RunArchive')
    def archiveSelection = loader.loadClass('qupath.ext.cianalysis.RunArchive$Selection')
    def archiveOptions = archiveSelection.getDeclaredConstructor(List.class, boolean.class, boolean.class)
    assert archiveOptions.trySetAccessible()
    def exactRun = field(pane, 'results')
    def archiveWriter = runArchive.getDeclaredMethod('write', Path.class, exactRun.class, archiveSelection, String.class)
    assert archiveWriter.trySetAccessible()
    def chosenArtifacts = exactRun.items().findAll { it.title() in ['Linked scatter', 'Overlay'] }
    def zipPath = work.resolve('saved-run.zip')
    archiveWriter.invoke(null, zipPath, exactRun, archiveOptions.newInstance(chosenArtifacts, true, true), onFx(log))
    new java.util.zip.ZipFile(zipPath.toFile()).withCloseable { zip ->
        assert zip.getInputStream(zip.getEntry('script.py')).getText('UTF-8') == overlayScript
        def zipManifest = new com.google.gson.Gson().fromJson(zip.getInputStream(zip.getEntry('run.json')).getText('UTF-8'), Map)
        assert zipManifest.python_version.startsWith('Python 3.12')
        assert zipManifest.artifacts*.title.toSet() == ['Overlay','Linked scatter'].toSet()
        assert zip.getEntry('input/detections.tsv') && zip.getEntry('text.txt')
        def scatter = zipManifest.artifacts.find { it.title == 'Linked scatter' }
        assert scatter.scatter && zip.getEntry(scatter.svg)
        assert zip.getInputStream(zip.getEntry(scatter.svg)).getText('UTF-8') == Files.readString(savedSvg)
    }
    println 'PASS: linked scatter, SVG save and native clipboard, SVG-only output, PNG decorations, and run archive.'

    def stackServer = ImageServers.buildServer(Path.of(System.getenv('CI_ANALYSIS_TEST_STACK')).toUri())
    assert stackServer.nZSlices() == 2 && stackServer.nTimepoints() == 2
    def stack = new ImageData(stackServer, ImageData.ImageType.FLUORESCENCE)
    def layered = PathObjects.createDetectionObject(ROIs.createRectangleROI(52, 48, 18, 20, ImagePlane.getPlane(1, 1)))
    stack.hierarchy.addObject(layered)
    show('Images')
    selectImage('Overlay')
    onFx {
        gui.viewer.setImageData(stack)
        control('analysis-images-viewer').fire()
        assert status().contains('requires the source image')
        control('analysis-annotations').selected = false
        gui.viewer.setZPosition(1)
        gui.viewer.setTPosition(1)
        def display = gui.viewer.imageDisplay
        def channel = display.availableChannels().getFirst()
        display.setChannelSelected(channel, true)
        display.setUseGrayscaleLuts(true)
        display.setMinMaxDisplay(channel, 0.0f, 255.0f)
        edit('''
import csv
import json
from pathlib import Path
import sys

p = Path(sys.argv[1])
r = json.loads(p.read_text())
d = r["sources"]["detections"]
with (p.parent / d["path"]).open(encoding=d["encoding"], newline="") as stream:
    hit = next(csv.DictReader(stream, delimiter=d["delimiter"]))
assert r["image"]["z"] == r["image"]["t"] == 1
shape = {"object_id": hit["Object ID"], "mode": "fill", "color": "#ff0000"}
result = [
    {"kind":"qupath_image", "title":"Active plane", "overlays":[shape]},
    {"kind":"qupath_image", "title":"Other plane", "region":{"z":0, "t":0}},
]
(p.parent / "output" / "results.json").write_text(json.dumps({"version":1, "items":result}))
''')
    }
    launch()
    finished()
    onFx { assert status() == 'Finished.' : log() }
    def plane1 = selectImage('Active plane')
    assert plane1.pixelReader.getArgb(59, 54) != plane1.pixelReader.getArgb(30, 30)
    def plane0 = selectImage('Other plane')
    assert plane1.pixelReader.getArgb(30, 30) != plane0.pixelReader.getArgb(30, 30)
    selectImage('Active plane')
    onFx {
        gui.viewer.setZPosition(0)
        gui.viewer.setTPosition(0)
        control('analysis-images-viewer').fire()
        assert gui.viewer.getZPosition() == 1 && gui.viewer.getTPosition() == 1
        gui.viewer.setImageData(data)
    }
    println 'PASS: native Z/T rendering, source-binding check, and navigation to a nonzero plane.'

    onFx {
        control('analysis-annotations').selected = false
        control('analysis-selected-only').selected = true
        gui.viewer.setSelectedObject(second)
        edit('''
import json
from pathlib import Path
import sys
import pandas as pd
p = Path(sys.argv[1])
s = json.loads(p.read_text())["sources"]
assert set(s) == {"detections"}
d = s["detections"]
frame = pd.read_csv(p.parent / d["path"], sep=d["delimiter"])
assert list(frame["Name"]) == ["Secondary cell"], frame["Name"]
print("Selected detection passed")
''')
    }
    launch()
    finished()
    onFx { assert log().contains('Selected detection passed') : log() }

    def exported = work.resolve('Measurements µ.txt')
    Files.writeString(exported, '\ufeffImage\tMarker µm\r\nField 01\t2.5\r\nField 02\t3.5\r\n')
    onFx {
        def file = window.class.getDeclaredField('measurementFile')
        assert file.trySetAccessible()
        file.set(window, exported)
        def mode = control('analysis-input-mode')
        mode.value = mode.items.find { it.toString() == 'Measurement File' }
        edit('''
import json
from pathlib import Path
import sys
import pandas as pd
p = Path(sys.argv[1])
req = json.loads(p.read_text())
assert "image" not in req
f = req["sources"]["file"]
frame = pd.read_csv(p.parent / f["path"], sep=f["delimiter"], encoding=f["encoding"])
assert frame["Marker µm"].sum() == 6.0
frame.to_csv(p.parent / "output" / "full.csv", index=False)
print("BOM measurement file passed")
''')
    }
    waitFor('file delimiter preview') { control('analysis-source-info').text.contains('Marker µm') }
    launch()
    finished()
    onFx { assert log().contains('BOM measurement file passed') : log() }
    def activeOutput = field(window, 'output')
    def results = field(activeOutput, 'results')
    def item = results.items().find { it.path()?.fileName?.toString() == 'full.csv' }
    def previewClass = loader.loadClass('qupath.ext.cianalysis.TablePreview')
    def saveTable = previewClass.getDeclaredMethod('save', Path.class, Path.class)
    assert saveTable.trySetAccessible()
    def saved = work.resolve('Full export.tsv')
    saveTable.invoke(null, item.path(), saved)
    assert Files.readAllLines(saved) == ['Image\tMarker µm', 'Field 01\t2.5', 'Field 02\t3.5']
    println 'PASS: selected detection and UTF-8 BOM file input; full table re-exported as TSV.'

    onFx {
        control('analysis-ai').fire()
    }
    def ai = waitFor('AI Help') { findStage('AI Help') }
    def verifyHelpLabels = {
        ai.scene.root.applyCss()
        ai.scene.root.layout()
        for (def id : ['analysis-ai-setup', 'analysis-ai-copy-prompt', 'analysis-ai-download', 'analysis-ai-close']) {
            def button = ai.scene.lookup('#' + id)
            assert button.lookupAll('.text').any { it.text == button.text } && button.graphic != null : button.text
        }
    }
    onFx {
        def currentTheme = QuPathStyleManager.selectedStyleProperty().get()
        for (def scheme : [ColorScheme.LIGHT, ColorScheme.DARK]) {
            def style = QuPathStyleManager.availableStylesProperty().find { it.colorScheme == scheme }
            assert style
            QuPathStyleManager.selectedStyleProperty().set(style)
            verifyHelpLabels()
            assert ai.scene.root.pseudoClassStates*.pseudoClassName.contains('dark') == (scheme == ColorScheme.DARK)
            ImageIO.write(SwingFXUtils.fromFXImage(ai.scene.root.snapshot(null, null), null),
                    'PNG', work.resolve('ai-help-' + scheme.name().toLowerCase() + '.png').toFile())
        }
        QuPathStyleManager.selectedStyleProperty().set(currentTheme)
        ai.width = ai.minWidth
    }
    onFx(verifyHelpLabels)
    onFx { ai.scene.lookup('#analysis-ai-schema').selected = true }
    waitFor('schema-only prompt') { ai.scene.lookup('#analysis-ai-prompt').text.contains('Marker µm') }
    onFx {
        def prompt = ai.scene.lookup('#analysis-ai-prompt').text
        assert !prompt.contains('Field 01')
        assert !prompt.contains(exported.toString())
        assert prompt.stripTrailing().endsWith('My analysis request')
        assert ai.scene.lookup('#analysis-ai-codex').selected
        assert prompt.contains('Codex')
        def command = ai.scene.lookup('#analysis-ai-command')
        assert !command.editable
        assert command.text.startsWith('codex mcp add qupath-ci-analysis -- ')
        assert command.text.contains('ci-analysis-mcp.py') && command.text.contains('--session')
        ai.scene.lookup('#analysis-ai-setup').fire()
        assert Clipboard.systemClipboard.string == command.text
        ai.scene.lookup('#analysis-ai-copy-prompt').fire()
        assert Clipboard.systemClipboard.string?.replace('\r\n', '\n') == prompt.replace('\r\n', '\n')
        ai.scene.lookup('#analysis-ai-claude').fire()
        assert ai.scene.lookup('#analysis-ai-prompt').text.contains('Claude Code')
        assert ai.scene.lookup('#analysis-ai-prompt').text.contains('Marker µm')
        assert command.text.startsWith('claude mcp add --transport stdio --scope local qupath-ci-analysis -- ')
        ai.scene.lookup('#analysis-ai-setup').fire()
        assert Clipboard.systemClipboard.string == command.text
        assert ai.scene.root.lookupAll('.text-area').size() == 2
        assert ai.modality == javafx.stage.Modality.NONE
        control('analysis-ai').fire()
        assert findStage('AI Help') == ai
        ai.scene.lookup('#analysis-ai-close').fire()
    }
    def assets = loader.loadClass('qupath.ext.cianalysis.AnalysisAssets')
    def skill = assets.getDeclaredMethod('saveSkill', Path.class)
    assert skill.trySetAccessible()
    def bundle = work.resolve('skill.zip')
    skill.invoke(null, bundle)
    new java.util.zip.ZipFile(bundle.toFile()).withCloseable { zip ->
        assert zip.getEntry('qupath-ci-analysis/SKILL.md')
        assert zip.getEntry('qupath-ci-analysis/references/contract.md')
        assert zip.getEntry('qupath-ci-analysis/scripts/measurement-summary.py')
    }
    println 'PASS: AI Help light and dark layouts, full button labels, visible MCP command and prompt for both clients, and skill bundle.'

    onFx { edit('raise RuntimeError("expected traceback")') }
    launch()
    finished()
    onFx {
        assert status().contains('Python exited with an error')
        assert log().contains('RuntimeError: expected traceback')
    }
    onFx {
        edit('''
import subprocess, sys, time
child = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"])
print(f"Child PID {child.pid}", flush=True)
time.sleep(60)
''')
    }
    launch()
    def child = waitFor('Python subprocess') {
        def match = log() =~ /Child PID (\d+)/
        match.find() ? match.group(1).toLong() : null
    }
    onFx { control('analysis-stop').fire() }
    finished()
    waitFor('stopped descendant process') { !ProcessHandle.of(child).map { it.alive }.orElse(false) }
    onFx { assert status() == 'Run stopped.' }

    onFx {
        def projectScripts = control('analysis-project-scripts')
        projectScripts.show()
        def entry = projectScripts.items.find { it.text == 'example.py' }
        assert entry != null
        // The test is replacing its own temporary draft.
        def savedText = window.class.getDeclaredField('savedText')
        assert savedText.trySetAccessible()
        savedText.set(window, control('analysis-editor').text)
        entry.fire()
        projectScripts.hide()
        assert control('analysis-editor').text.contains('saved example')
        edit("print('updated example')\n")
        control('analysis-script-save').fire()
        assert Files.readString(projectScript).contains('updated example')
        assert !Files.exists(projectFolder.resolve('output'))
    }
    println 'PASS: traceback, process-tree cancellation, and project-script persistence.'

    assert Files.isRegularFile(descriptor)
    def readEndpoint = { new com.google.gson.Gson().fromJson(Files.readString(descriptor), Map) }
    def firstEndpoint = readEndpoint()
    onFx { control('analysis-mcp').fire() }
    def mcpSettings = waitFor('Local MCP settings') { findStage('CI MCP Server') }
    onFx {
        assert mcpSettings.modality == javafx.stage.Modality.NONE
        assert mcpSettings.scene.lookup('#analysis-mcp-log').text.contains('Local MCP started')
        assert !mcpSettings.scene.root.lookupAll('.button').any { it.text.contains('Setup') || it.text.contains('Prompt') }
        mcpSettings.scene.lookup('#analysis-mcp-toggle').fire()
    }
    assert !Files.exists(descriptor)
    onFx {
        control('analysis-ai').fire()
        def pausedHelp = findStage('AI Help')
        assert pausedHelp.scene.lookup('#analysis-ai-mcp-status').text.contains('paused')
        assert pausedHelp.scene.lookup('#analysis-ai-open-mcp').visible
        assert pausedHelp.scene.lookup('#analysis-ai-command').text.empty
        assert pausedHelp.scene.lookup('#analysis-ai-setup').disabled
        pausedHelp.scene.lookup('#analysis-ai-open-mcp').fire()
        assert findStage('CI MCP Server') == mcpSettings
        mcpSettings.scene.lookup('#analysis-mcp-toggle').fire()
        assert !pausedHelp.scene.lookup('#analysis-ai-open-mcp').visible
        assert !pausedHelp.scene.lookup('#analysis-ai-command').text.empty
        assert !pausedHelp.scene.lookup('#analysis-ai-setup').disabled
        pausedHelp.scene.lookup('#analysis-ai-close').fire()
    }
    waitFor('MCP resume') { Files.isRegularFile(descriptor) }
    def mcpEndpoint = readEndpoint()
    assert mcpEndpoint.version == 2 && mcpEndpoint.token != firstEndpoint.token
    new Socket('127.0.0.1', mcpEndpoint.port.intValue()).withCloseable { socket ->
        socket.soTimeout = 5_000
        byte[] unauthenticated = '{"token":"incorrect","tool":"list_scripts"}'.getBytes(java.nio.charset.StandardCharsets.UTF_8)
        def wire = new DataOutputStream(socket.outputStream)
        wire.writeInt(unauthenticated.length)
        wire.write(unauthenticated)
        wire.flush()
        def reply = new DataInputStream(socket.inputStream)
        assert new String(reply.readNBytes(reply.readInt()), java.nio.charset.StandardCharsets.UTF_8).contains('session has expired')
    }
    def client = new ProcessBuilder(System.getenv('QUPATH_FULL_PYTHON'), '-u',
            mcpRoot.resolve('ci-analysis-mcp.py').toString(), '--session', descriptor.toString())
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
        def gson = new com.google.gson.Gson()
        def output = new BufferedWriter(new OutputStreamWriter(client.outputStream, java.nio.charset.StandardCharsets.UTF_8))
        def input = new BufferedReader(new InputStreamReader(client.inputStream, java.nio.charset.StandardCharsets.UTF_8))
        long sequence = 0
        def send = { Map request ->
            output.write(gson.toJson([jsonrpc: '2.0'] + request))
            output.newLine()
            output.flush()
        }
        def rpc = { String method, Map params ->
            long id = ++sequence
            send([id: id, method: method, params: params])
            def reading = new FutureTask({ input.readLine() } as Callable)
            Thread.ofVirtual().start(reading)
            def line = reading.get(30, TimeUnit.SECONDS)
            assert line != null : 'The MCP adapter ended unexpectedly.'
            def result = gson.fromJson(line, Map)
            assert result.id == id && result.error == null : result
            result.result
        }
        def call = { String toolName, Map arguments ->
            rpc('tools/call', [name: toolName, arguments: arguments])
        }
        def tool = { String toolName, Map arguments, boolean expectError = false ->
            def result = call(toolName, arguments)
            assert (result.isError ?: false) == expectError : result.content[0].text
            expectError ? result.content[0].text : gson.fromJson(result.content[0].text, Map)
        }
        def expectPicture = { Map result, Map imageItem ->
            def response = call('read_result', [request_id: result.request_id, item: imageItem.item.intValue()])
            assert !response.isError : response.content[0].text
            def preview = response.content.find { it.type == 'image' }
            assert preview.mimeType == 'image/png'
            def picture = ImageIO.read(new ByteArrayInputStream(Base64.decoder.decode(preview.data)))
            assert picture.width > 0 && picture.height > 0 && Math.max(picture.width, picture.height) <= 560
        }

        def hello = rpc('initialize', [protocolVersion: '2025-06-18', capabilities: [:],
                clientInfo: [name: 'standalone-smoke', version: '1']])
        assert hello.protocolVersion == '2025-06-18'
        assert hello.serverInfo.name == 'qupath-ci'
        assert hello.serverInfo.version == '0.1.0'
        send([method: 'notifications/initialized'])
        assert rpc('tools/list', [:]).tools*.name.containsAll(['get_context', 'list_scripts', 'read_script',
                'write_script', 'request_run', 'get_status', 'get_results', 'read_result'])
        def context = tool('get_context', [:])
        assert context.project_name == 'Smoke Project'
        assert context.sources.file.columns.contains('Marker µm')
        assert !context.toString().contains('Field 01')
        assert context.script_contract.contains('sys.argv[1]')
        def liveContext = tool('get_context', [sources: ['annotations'], selected_only: false]).sources.annotations
        assert liveContext.columns.contains('Marker µm') && liveContext.rows == 1
        assert tool('list_scripts', [:]).scripts.contains('example.py')
        assert tool('read_script', [name: '../example.py'], true).contains('simple .py, .R, or .groovy filename')

        def exampleSource = Files.readString(Path.of(System.getenv('CI_ANALYSIS_OUTPUT_EXAMPLE')))
        def draft = scripts.resolve('ci-analysis-output-test.py')
        def created = tool('write_script', [name: draft.fileName.toString(), source: exampleSource])
        assert created.status == 'saved' && Files.readString(draft).contains('QuPath image with object overlays')
        def updated = tool('write_script', [name: created.name, revision: created.revision,
                source: exampleSource + '\n# MCP revision test\n'])
        assert updated.status == 'saved' && updated.revision != created.revision
        assert tool('write_script', [name: created.name, revision: created.revision,
                source: 'print("stale edit")'], true).contains('changed')
        assert Files.readString(draft).contains('MCP revision test')
        def run = tool('request_run', [request_id: updated.request_id, sources: ['annotations'], selected_only: false])
        assert run.status == 'running'
        finished()
        def mcpResults = tool('get_results', [request_id: run.request_id])
        assert mcpResults.status == 'finished' && mcpResults.text.contains('CI Analysis output test')
        assert mcpResults.items*.kind == ['table', 'plot', 'image', 'image']
        assert mcpResults.items.every { !it.error }
        assert mcpResults.items.find { it.kind == 'plot' }.svg_available
        def rows = tool('read_result', [request_id: run.request_id, item: 1, limit: 1])
        assert rows.columns.contains('Object ID') && rows.rows.size() == 1
        mcpResults.items.tail().each { expectPicture(mcpResults, it) }
        assert tool('get_status', [request_id: run.request_id]).status == 'finished'
        onFx {
            assert control('analysis-script-name').text == 'ci-analysis-output-test.py'
            assert tabs().selectionModel.selectedItem.text == 'Plots'
            assert mcpSettings.showing
            assert mcpSettings.modality == javafx.stage.Modality.NONE
            assert !stage.scene.root.disabled
            assert findStage('Review MCP Request') == null
            def logText = mcpSettings.scene.lookup('#analysis-mcp-log').text
            assert logText.contains('Saved ci-analysis-output-test.py')
            assert logText.contains('Started ci-analysis-output-test.py')
            assert logText.contains('finished')
            assert logText.contains('read_result')
            ImageIO.write(SwingFXUtils.fromFXImage(mcpSettings.scene.root.snapshot(null, null), null),
                    'PNG', work.resolve('mcp-activity.png').toFile())
        }

        def invalid = tool('write_script', [name: 'failure-example.py', source: 'raise RuntimeError("MCP test error")'])
        def failedRun = tool('request_run', [request_id: invalid.request_id, sources: ['annotations'], selected_only: false])
        finished()
        def failure = tool('get_results', [request_id: failedRun.request_id])
        assert failure.status == 'failed' && failure.text.contains('RuntimeError: MCP test error')
        assert tool('get_results', [request_id: run.request_id]).output_available == false

        onFx {
            def firstEntry = project.getEntry(data)
            def stackEntry = project.getEntry(stack)
            def extra = PathObjects.createAnnotationObject(ROIs.createRectangleROI(27, 28, 40, 34, ImagePlane.getDefaultPlane()))
            extra.measurementList.put('Another measurement', 7.5)
            stack.hierarchy.addObject(extra)
            firstEntry.saveImageData(data)
            stackEntry.saveImageData(stack)
            edit(exampleSource)
            control('analysis-annotations').selected = true
            control('analysis-detections').selected = false
            control('analysis-run-batch').fire()
        }
        def batchPicker = waitFor('batch image picker') { findStage('Run on Selected Images') }
        onFx {
            def list = batchPicker.scene.lookup('#analysis-batch-images')
            assert list.sourceItems.size() >= 2
            list.targetItems.setAll(list.sourceItems.take(2))
            batchPicker.scene.lookup('#analysis-batch-confirm').fire()
        }
        finished()
        onFx { assert status() == 'Finished.' : log() }
        def batchOutput = field(pane, 'results')
        assert batchOutput.children().size() == 2
        assert batchOutput.items().any { it.title() == 'Batch status' }
        def combined = batchOutput.items().find { it.title() == 'Combined · Measurement preview' }
        assert combined != null && combined.error() == null
        def combinedLines = Files.readAllLines(combined.path())
        assert combinedLines.size() == 3
        assert combinedLines.first().startsWith('Project Image,Project Entry ID,')
        assert combinedLines[1] != combinedLines[2]
        assert batchOutput.items().count { it.kind().toString() == 'IMAGE' } == 4
        println 'PASS: batch image picker, per-image status, combined table, and batch PNG rendering.'

        if (testR) {
            def rTemplate = loader.getResourceAsStream('qupath/ext/cianalysis/new-analysis.R').withCloseable {
                new String(it.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
            }
            def rSaved = tool('write_script', [name: 'analysis-test.R', source: rTemplate])
            assert tool('list_scripts', [:]).scripts.contains('analysis-test.R')
            assert tool('read_script', [name: 'analysis-test.R']).revision == rSaved.revision
            def rRequest = tool('request_run', [request_id: rSaved.request_id, sources: ['detections'], selected_only: false])
            finished()
            def rResult = tool('get_results', [request_id: rRequest.request_id])
            assert rResult.status == 'finished' && rResult.text.contains('Running R') : rResult.text
            assert rResult.items*.kind == ['table', 'plot', 'image']
            assert rResult.items[1].svg_available
            rResult.items.tail().each { expectPicture(rResult, it) }

            onFx {
                // Discard the script text used by the earlier Python batch test.
                def savedText = window.class.getDeclaredField('savedText')
                assert savedText.trySetAccessible()
                savedText.set(window, control('analysis-editor').text)
                selectProjectScript('analysis-test.R')
                assert control('analysis-script-language').value.name() == 'R'
                control('analysis-run-batch').fire()
            }
            def rPicker = waitFor('R batch image picker') { findStage('Run on Selected Images') }
            onFx {
                def list = rPicker.scene.lookup('#analysis-batch-images')
                list.targetItems.setAll(list.sourceItems.take(2))
                rPicker.scene.lookup('#analysis-batch-confirm').fire()
            }
            finished()
            onFx { assert status() == 'Finished.' : log() }
            def rBatch = field(pane, 'results')
            assert rBatch.children().size() == 2
            assert rBatch.children().every { it.provenance().language().name() == 'R' }

            def workflowOutput = Files.createDirectory(work.resolve('Workflow R results'))
            def previous = new com.google.gson.JsonObject()
            previous.addProperty('rscript', '')
            previous.addProperty('annotations', true)
            previous.addProperty('detections', false)
            def workflowAnalysis = loader.loadClass('qupath.ext.cianalysis.WorkflowAnalysis')
            def rPreference = window.class.getDeclaredField('RSCRIPT')
            assert rPreference.trySetAccessible()
            def rPath = System.getenv('CI_ANALYSIS_TEST_RSCRIPT')
            onFx { rPreference.get(null).set(rPath) }
            def configure = new FutureTask({ workflowAnalysis.configure(gui, gui.stage, data, previous) } as Callable)
            Platform.runLater(configure)
            def workflowStage = waitFor('CI Analysis workflow settings') { findStage('CI Analysis · Workflow settings') }
            onFx {
                def settingsControl = { id -> workflowStage.scene.lookup('#' + id) }
                settingsControl('analysis-script-language').value = Enum.valueOf(scriptLanguage, 'R')
                settingsControl('analysis-examples').items.first().fire()
                assert settingsControl('analysis-script-language').value.name() == 'R'
                assert settingsControl('analysis-workflow-script-name').text == 'measurement-summary.R'
                assert settingsControl('analysis-editor').text.contains('jsonlite::fromJSON')
                settingsControl('analysis-run').fire()
            }
            def workflowConfig = configure.get(30, TimeUnit.SECONDS)
            assert workflowConfig.get('rscript').asString == rPath
            // An existing step with an explicitly blank path inherits the Analysis preference at run time.
            workflowConfig.addProperty('rscript', '')
            workflowAnalysis.run(gui, project, project.imageList.take(2), workflowConfig, workflowOutput,
                    { false } as java.util.function.BooleanSupplier,
                    { percent, detail -> } as java.util.function.BiConsumer)
            def workflowArchive = workflowOutput.resolve('analysis.zip')
            new java.util.zip.ZipFile(workflowArchive.toFile()).withCloseable { archive ->
                assert archive.getEntry('script.R') != null
                def manifest = archive.getInputStream(archive.getEntry('run.json')).withReader('UTF-8') {
                    new com.google.gson.Gson().fromJson(it, Map)
                }
                assert manifest.language == 'R' && manifest.runtime_version.startsWith('Rscript (R) version')
                assert manifest.artifacts*.kind == ['table', 'plot']
            }
            def archived = loader.loadClass('qupath.ext.cianalysis.ArchivedResults')
            def readArchive = archived.getDeclaredMethod('load', Path.class)
            assert readArchive.trySetAccessible()
            readArchive.invoke(null, workflowArchive).results().withCloseable { result ->
                assert result.provenance().language().name() == 'R'
                assert result.items().size() == 2
            }
            println 'PASS: R works in Local MCP, multi-image batch, and Workflow with archive reopening.'
        }

        def workflowAnalysis = loader.loadClass('qupath.ext.cianalysis.WorkflowAnalysis')
        def previousGroovy = new com.google.gson.JsonObject()
        previousGroovy.addProperty('annotations', true)
        previousGroovy.addProperty('detections', false)
        def configureGroovy = new FutureTask({ workflowAnalysis.configure(gui, gui.stage, data, previousGroovy) } as Callable)
        Platform.runLater(configureGroovy)
        def groovyStage = waitFor('CI Analysis Groovy workflow settings') { findStage('CI Analysis · Workflow settings') }
        onFx {
            def stepControl = { id -> groovyStage.scene.lookup('#' + id) }
            stepControl('analysis-script-language').value = groovy
            stepControl('analysis-examples').items.first().fire()
            assert stepControl('analysis-workflow-script-name').text == 'measurement-summary.groovy'
            stepControl('analysis-run').fire()
        }
        def groovyConfig = configureGroovy.get(30, TimeUnit.SECONDS)
        def groovySource = groovyConfig.get('script').asString
        def nativeSource = groovySource + '''
assert getProject() != null
assert getCurrentImageData() != null
println 'Native QuPath context'
'''
        def groovyRun = tool('write_script', [name: 'analysis-test.groovy', source: nativeSource])
        assert tool('list_scripts', [:]).scripts.contains('analysis-test.groovy')
        def groovyRequest = tool('request_run', [request_id: groovyRun.request_id, sources: ['detections'], selected_only: false])
        finished()
        def groovyResult = tool('get_results', [request_id: groovyRequest.request_id])
        assert groovyResult.status == 'finished' && groovyResult.text.contains('Native QuPath context') : groovyResult.text
        assert groovyResult.items*.kind == ['table', 'plot', 'image']
        assert groovyResult.items[1].svg_available

        def groovyWorkflowOutput = Files.createDirectory(work.resolve('Workflow Groovy results'))
        // Warm engine, fresh workflow worker: the application loader cannot see CI Analysis.
        def worker = new FutureTask({
            def thread = Thread.currentThread()
            def appLoader = QuPathGUI.class.classLoader
            thread.contextClassLoader = appLoader
            assert appLoader != loader
            def execute = { config, folder ->
                try {
                    workflowAnalysis.run(gui, project, project.imageList.take(2), config, folder,
                            { false } as java.util.function.BooleanSupplier,
                            { percent, detail -> } as java.util.function.BiConsumer)
                } finally {
                    assert thread.contextClassLoader.is(appLoader)
                }
            }
            execute(groovyConfig, groovyWorkflowOutput)
            def failing = groovyConfig.deepCopy()
            failing.addProperty('script', "import qupath.ext.cianalysis.GroovyResults\nthrow new IllegalArgumentException('expected failure')")
            try {
                execute(failing, Files.createDirectory(work.resolve('Workflow Groovy error')))
                assert false: 'Expected failure from the script'
            } catch (Exception error) {
                assert error.message.contains('expected failure'): error.message
            }
        } as Callable)
        Thread.ofVirtual().name('ci-workflow-test').start(worker)
        worker.get(60, TimeUnit.SECONDS)
        println 'PASS: GroovyResults visible on a workflow worker, previous loader restored on success and failure.'
        def groovyArchive = groovyWorkflowOutput.resolve('analysis.zip')
        new java.util.zip.ZipFile(groovyArchive.toFile()).withCloseable { archive ->
            assert archive.getEntry('script.groovy') != null
            assert archive.getEntry('script-text.txt') != null
            def manifest = archive.getInputStream(archive.getEntry('run.json')).withReader('UTF-8') {
                new com.google.gson.Gson().fromJson(it, Map)
            }
            assert manifest.language == 'GROOVY' && manifest.runtime_version.contains('Groovy')
            assert manifest.artifacts*.kind == ['table', 'plot']
            assert manifest.artifacts.find { it.kind == 'plot' }.svg
        }
        def groovyArchives = loader.loadClass('qupath.ext.cianalysis.ArchivedResults')
        def readGroovy = groovyArchives.getDeclaredMethod('load', Path.class)
        assert readGroovy.trySetAccessible()
        readGroovy.invoke(null, groovyArchive).results().withCloseable {
            assert it.provenance().language() == groovy && it.items().size() == 2
        }
        def groovyExport = Files.createDirectory(work.resolve('Workflow Groovy saved results'))
        def saveResults = loader.loadClass('qupath.ext.cianalysis.SaveResults')
        saveResults.save([groovy: groovyArchive], new com.google.gson.JsonObject(), groovyExport, 'Groovy example',
                { false } as java.util.function.BooleanSupplier,
                { percent, detail -> } as java.util.function.BiConsumer)
        def outputFiles = Files.walk(groovyExport).withCloseable { paths ->
            paths.filter { Files.isRegularFile(it) }.map { it.fileName.toString() }.toList()
        }
        assert outputFiles.contains('text.txt')
        ['.csv', '.png', '.svg'].each { suffix -> assert outputFiles.any { it.endsWith(suffix) } }
        println 'PASS: Groovy uses native QuPath context via MCP and produces a reopenable Workflow archive and exported results.'

        def realProjectFile = System.getenv('CI_ANALYSIS_SMOKE_PROJECT_COPY')
        if (realProjectFile) {
            def actual = qupath.lib.projects.ProjectIO.loadProject(Path.of(realProjectFile).toUri(), BufferedImage.class)
            def entry = actual.imageList.first()
            def actualImage = entry.readImageData()
            onFx {
                gui.allViewers.each { it.imageData?.setChanged(false) }
                gui.setProject(actual)
                gui.viewer.setImageData(actualImage)
            }
            assert readEndpoint().token != mcpEndpoint.token
            assert tool('list_scripts', [:], true).contains('session changed')
            def actualContext = tool('get_context', [sources: ['annotations'], selected_only: false])
            assert actualContext.project_name == 'Supplied Project'
            assert actualContext.sources.annotations.columns.count { it.startsWith('ROI:') && it.endsWith(': Mean') } == 2
            def meanRun = tool('request_run', [name: 'annotation-mean-intensity.py', sources: ['annotations'], selected_only: false])
            finished()
            def mean = tool('get_results', [request_id: meanRun.request_id])
            assert mean.status == 'finished' : mean.text
            assert mean.items*.kind.toSet() == ['plot', 'table'].toSet()
            assert mean.items.every { !it.error }
            def meanTable = mean.items.find { it.kind == 'table' }
            def meanRows = tool('read_result', [request_id: mean.request_id, item: meanTable.item.intValue()])
            assert meanRows.rows.size() == 7
            assert meanRows.rows.every { it[-1] && it[-2] }
            expectPicture(mean, mean.items.find { it.kind == 'plot' })
            def nativeOutput = field(field(window, 'output'), 'results')
            for (def measurementItem : nativeOutput.items()) {
                def suffix = measurementItem.kind().toString() == 'TABLE' ? '.csv' : '.png'
                Files.copy(measurementItem.path(), work.resolve('real-annotation-mean-intensity' + suffix))
            }
            show('Plots')
            waitFor('real project plot in GUI') { control('analysis-plots-image')?.image }
            show('Tables')
            waitFor('seven real annotation rows in GUI') { control('analysis-tables-table')?.items?.size() == 7 }
            def full = tool('write_script', [name: draft.fileName.toString(), source: exampleSource])
            def fullRun = tool('request_run', [request_id: full.request_id, sources: ['annotations'], selected_only: false])
            finished()
            def all = tool('get_results', [request_id: fullRun.request_id])
            assert all.status == 'finished' && all.items*.kind == ['table', 'plot', 'image', 'image']
            assert all.items.every { !it.error }
            expectPicture(all, all.items.last())
            println 'PASS: supplied project first image, original script plot and seven-row table, and all output types.'
        }

        def secondFolder = Files.createDirectory(work.resolve('Other MCP Project'))
        def secondProject = Projects.createProject(secondFolder.toFile(), BufferedImage.class)
        secondProject.syncChanges()
        onFx {
            gui.allViewers.each { it.imageData?.setChanged(false) }
            gui.setProject(secondProject)
        }
        assert Files.isRegularFile(descriptor)
        assert tool('list_scripts', [:], true).contains('session changed')
        assert tool('get_context', [sources: []]).project_name == 'Other MCP Project'
        assert tool('list_scripts', [:]).scripts.empty
        onFx { gui.setProject(null) }
        assert !Files.exists(descriptor)
        println 'PASS: automatic MCP startup, modeless log, automatic runs, SVG metadata, and project rebinding.'
    } finally {
        client.destroyForcibly()
        client.waitFor(5, TimeUnit.SECONDS)
    }

    def light = onFx { QuPathStyleManager.availableStylesProperty().find { it.colorScheme == ColorScheme.LIGHT } }
    if (light != null) {
        onFx {
            QuPathStyleManager.selectedStyleProperty().set(light)
            stage.scene.root.applyCss()
            assert !stage.scene.root.pseudoClassStates*.pseudoClassName.contains('dark')
            ImageIO.write(SwingFXUtils.fromFXImage(stage.scene.root.snapshot(null, null), null), 'PNG', work.resolve('light-theme.png').toFile())
        }
    }
    def dark = onFx { QuPathStyleManager.availableStylesProperty().find { it.colorScheme == ColorScheme.DARK } }
    if (dark != null) {
        onFx {
            QuPathStyleManager.selectedStyleProperty().set(dark)
            stage.scene.root.applyCss()
            assert stage.scene.root.pseudoClassStates*.pseudoClassName.contains('dark')
            ImageIO.write(SwingFXUtils.fromFXImage(stage.scene.root.snapshot(null, null), null), 'PNG', work.resolve('dark-theme.png').toFile())
        }
    }
    onFx { stage.hide() }
    waitFor('temporary result cleanup') {
        def directories = work.resolve('qupath-ci-analysis')
        if (!Files.isDirectory(directories))
            return true
        Files.list(directories).withCloseable { it.findAny().isEmpty() }
    }
} catch (AssertionError error) {
    throw new IllegalStateException("CI Analysis smoke assertion failed: " + error.message, error)
} finally {
    try {
        onFx {
            if (clipboardChanged)
                Clipboard.systemClipboard.setContent(previousClipboard)
            Window.windows.toList().reverseEach { it.hide() }
        }
    } finally {
        Platform.exit()
    }
}
println 'CI_ANALYSIS_STANDALONE_SMOKE_OK'
