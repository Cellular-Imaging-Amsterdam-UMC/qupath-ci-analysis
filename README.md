# QuPath CI Analysis

CI Analysis runs ordinary Python scripts on QuPath measurements and shows
the results beside the script. It is a QuPath 0.7 extension for **Text**,
**Tables**, **Plots**, and **Images**, including source-image crops with
annotation and detection overlays.

## Install

Use QuPath 0.7.0 and enable the extension by copying
`qupath-ci-analysis-0.1.0.jar` into your QuPath extensions directory.
Restart QuPath and choose **Extensions → CI Analysis → Open Analysis…**.

QuPath Standalone Full supplies Python 3.12, NumPy, pandas, and Matplotlib
when started with its launcher. In a separate installation, open
**Settings**, select a Python executable with those packages, and use
**Test Python**.

## Run an analysis

1. Open a QuPath image and select **Current Image**. Choose **Annotations**,
   **Detections**, or both. Use **Selected Objects Only** to match the current
   QuPath object selection. To use an export, choose **Measurement File** and
   open a UTF-8 CSV, TSV, or QuPath TXT file. Set the delimiter explicitly if
   the preview reports ambiguity.
2. Start with the example already in the editor or use **Import…** for an
   existing `.py` file. Adjust settings at the top of the script and click
   **Run**. **Save** stores the script under `pythonscripts/` beside the
   current project's `.qpproj` file.
3. Inspect the output in one of the four tabs. **Save…** exports only the
   selected result. **Copy** copies text, selected or visible table rows,
   or the selected image to the clipboard. Save a table to export every row.
   **Show in Viewer** locates a linked object or rendered region in the open
   source image.

The starter script summarizes measurements, produces a ranked table and
a histogram when numeric measurements are available, and can render
QuPath object outlines. View the [script contract](src/main/resources/qupath/ext/cianalysis/skill/contract.md)
for custom outputs, including filled overlays, overview images, annotation
crops, and Python-generated PNGs.

## AI Help

Use **Download Skill…** and **Copy Prompt** to work with Claude or ChatGPT.
**Include Column Schema** adds only source types and column metadata after
preview. Import the returned script, review its contents, and click **Run**.
Python scripts execute with the current user's permissions.

## Build and verify

Build with JDK 25 and the Gradle wrapper. QuPath supplies JavaFX and the
extension's other runtime libraries. Gradle builds a thin JAR in
`build/libs/`.

```powershell
.\gradlew.bat build
```

To build against the exact JARs from Standalone Full, use
`-PqupathAppDir="C:\path\to\QuPath7-StandAlone-Full\QuPath-v0.7.0-Windows\app"`.

The Windows integration smoke test loads the built JAR into the actual
Standalone Full application. It uses a separate QuPath preference profile
and writes its reports and images under `.work/`. Give it an image at least
180 × 180 pixels. The test temporarily uses the system clipboard and restores
its previous contents.

```powershell
.\tools\Test-StandaloneFull.ps1 `
  -StandaloneFull "C:\path\to\QuPath7-StandAlone-Full" `
  -Image "C:\path\to\test-image.ome.tif" -Install
```

See [the development plan](PLAN.md) for the runtime and workflow decisions.
