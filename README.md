# QuPath CI Analysis

## Run analysis only

CI Analysis 0.5.20 with CI Workflow 0.1.64 can run the current CI Analysis script on the measurement tables archived by the last compatible full run. Use **Run analysis only** in the workflow editor after editing the script. Keep the same source selection, groups, upstream steps and table choices. Connected Results inputs come from their supplying steps. A new archive and connected Save Results outputs are written in a separate run. A script can still read external files or change data. Review the current code before running it. Groovy scripts that need a live viewer or image should use a full run.

## Script progress in CI Analysis 0.5.19

In a CI Analysis workflow step, print a line such as `print("CI_PROGRESS 35 Measuring regions", flush=True)` in Python. Use whole percentages from 0 to 100 in ascending order, followed by a short phase or item count. The editor reserves part of the step for collecting inputs, reading output and saving the archive. Scripts without markers still show these phases. Keep sensitive information out of progress messages and exception text. Use CI Workflow 0.1.62 or newer for the elapsed timer and inline error details.

## Plate Analysis, Track Analysis and SuperPlots

CI Analysis 0.5.16 adds two dedicated reports under Extensions → CI Analysis. Use CI Workflow 0.1.47 or newer for the corresponding workflow steps. Python with NumPy, pandas and Matplotlib is required. Each report has an interactive results window and a standard analysis.zip archive.

- **Plate Analysis** reads saved object measurements with well metadata. In a workflow, use a Measurements connection, for example from Extra Measurements. Select the population, response and reference wells for each plate. Check field counts, object counts and area flags before interpreting well scores. Z prime needs two distinct control populations and enough replicate wells.
- **Track Analysis** opens CI Trackastra Results. Optionally add matching CI Confluence Results to compare cell counts with coverage. For shape or signal plots connect Measurements from the tracked population. Verify frame intervals, distance units and quality flags before comparing speeds.
- **SuperPlot · replicates** in Interactive Analysis accepts metadata keys or per-image overrides through Edit design. Map condition and biological replicate explicitly. Repeated fields of a well share one technical replicate ID. The fallback is the well, then the image. Fields contribute equally within each technical replicate. Technical replicates contribute equally to their biological replicate, and each biological replicate contributes once to the condition. The summary uses biological n and sample SD. Treat a single replicate as descriptive. The dots may be subsampled for display. The summaries use all included observations.
- **Time autocorrelation** uses a varying measurement on at least three evenly spaced frames. Select Frame measurements annotations for the output of Measure Frames. Compare the lag table with the time series before interpreting a periodic signal.

Use field-sized XY tiles for small OME-Zarr exports and separate full-resolution instance labels. CI Workflow 0.1.19 finalizes channel and Z grouping. [Storage guide](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#compact-storage)

[QuPath CI catalog and documentation](https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/)

CI Analysis runs Python, R, and native QuPath Groovy scripts on QuPath measurements and shows
the results beside the script. It is a QuPath 0.7 extension for **Text**,
**Tables**, **Plots**, and **Images**, including source-image crops with
annotation and detection overlays.

OME-Zarr exports include `ci-timepoints.json` when explicit time coordinates are available. CI Workflow uses this file to restore irregular or regularly spaced acquisitions.

CI Workflow can route **Results** into CI Analysis to use tables from an earlier step. With CI Workflow 0.1.11 or later, CI Confluence sends field and well coverage tables. The request identifies them under `sources` by the upstream step ID and table filename.

## Interactive positivity plots

Use **Objects meeting threshold** with Group by → Image group for group percentages, or **Plate heatmap · positive objects (%)** for wells. Choose a measurement, for example `Aggregates: Positive`. Choose >, ≥, < or ≤ and a numeric threshold. The default is > 0. The denominator counts finite measurements in the current selection. Wells need HCS well metadata. Keep all classes selected when the classification is itself based on positivity. A point on a group bar represents one image.

## Install

Use QuPath 0.7.0 and enable the extension by copying
a `qupath-ci-analysis` release JAR into your QuPath extensions directory. Keep one
CI Analysis JAR in that directory.
Restart QuPath and choose **Extensions → CI Analysis → Open Analysis…**.

QuPath Standalone Full supplies Python 3.12, NumPy, pandas, and Matplotlib
when started with its launcher. In a separate installation, open
**Settings**, select a Python executable with those packages, and use
**Test Python**. For R, use Standalone Full's bundled runtime or select
`Rscript.exe` in **Settings** and click **Test R**. The starter uses
`jsonlite`, `readr`, `ggplot2`, `ragg` and `svglite`. The bundled R
environment includes those packages and `dplyr`. QuPath Groovy uses the scripting engine already available in QuPath.

## Run a project script

Choose a saved file from **Project Scripts**. CI Analysis remembers the
selected script for that project and restores it when you reopen the window.
Switching images within the project keeps the editor on the same script. If
the saved file is missing, choose a script before running. To try the built-in
summary, choose **Start from Example → Measurement summary**.

Choose **Python**, **R**, or **QuPath Groovy** under **Language**. **New** starts
a script with text, a linked table, a PNG/SVG plot and a QuPath overlay.
**Start from Example** shows scripts for that language. The Groovy menu includes
a measurement summary, mean intensity by annotation, counts by classification,
a two-channel scatter plot, and classification overlays.

Opening a `.py`, `.R`, or `.groovy` file selects its language. The filename also
selects the language for Local MCP and CI Workflow. Groovy receives the request
path in `args[0]` and can use the native QuPath scripting functions. A
multi-image workflow runs the analysis once over the merged tables.

When a run produces both a plot and an image overlay, CI Analysis opens
**Plots** first. The overlay is available in **Images**.

## Export project data

Choose **Export…** in CI Analysis, or **Extensions → CI Analysis → Export
project data…**. Move the desired images to the right-hand list and choose the
file types and destination. CI Analysis creates a new export folder and
writes a subfolder per image with lossless OME-TIFF, QuPath GeoJSON annotations,
annotation measurements CSV and detection measurements CSV as selected. It
also writes summary.json with the outcome, image IDs, object counts and
generated files. QuPath's OME-TIFF writer retains the image time points, and
the summary records their calibrated times when available. Measurement tables
with no matching objects are omitted.
Save any edits to the active image before exporting.

The workflow editor offers the same **Export** settings. Its export folder is
the step folder for the run. Workflow exports use OME-Zarr for pixels and
optional annotation and detection instance labels. The label-index CSVs link
integer labels to QuPath objects. Measurement tables are separate CSVs.
The export also includes workflow-run.json with the run outcome, input images
and status of every step.

### Results in a workflow

Open **Results** on the step whose output you want to inspect. Interactive Analysis, CI Trackastra and Compare Segmentations identify the source in both the title bar and heading. Only a scripted CI Analysis run opens **Script Results**. Plate Analysis and Track Analysis keep their own report viewers.

For object counts over time, connect the detector, filter or tracker **Measurements** output to Interactive Analysis and select **Time series → Object count**. For pixel intensities or thresholded areas and volumes over time, use **Measure Frames** directly on **Images**. It works even without detected objects or tracks.

## Save script results from a workflow

With CI Analysis 0.5.18 or later, Groovy scripts can import
`qupath.ext.cianalysis.GroovyResults` in the analysis editor and on workflow
workers, including runs started through local MCP. The helper is included
in the extension. Start from a bundled Groovy example and pass `args[0]`
to the helper to read the current request.

Connect the Results output on CI Analysis to **Save Results** in CI Workflow.
The step saves complete standard output and error output, CSV tables,
plots (with original SVGs where available), and images in per-analysis folders.
Multiple Analysis steps can share one Save Results node. Select the loose
files and the sections in the optional PDF report independently. The PDF lays out wide
tables in column groups with repeated row numbers. SVG-only plots are rendered
for the report. Their original vector files are saved alongside the report.

For an independent Python installation, run
python -m pip install reportlab==4.4.10 resvg_py==0.5.0 in the interpreter configured under
**CI Analysis → Settings** before using the PDF option. QuPath Standalone Full
installs these dependencies with its Python environment.

## Interactive analysis

For a binary measurement choose a box plot with **Observations → Per image · share meeting threshold** and group by image group. Each dot is one field, so each field contributes equally to quartiles. A violin with fewer than five fields displays dots and the median instead of a density estimate. Use **Objects meeting threshold** to weight every measured object equally. **Y axis** offers percentages and fractions for proportions and histograms, and log scaling for positive values. Tables retain original units for log axes.

Choose **Extensions → CI Analysis → Interactive Analysis…**. Use the current
image or choose a set of project images. Select annotations or detections,
then choose a histogram, box plot, violin plot, bar chart, 2D scatter plot,
2D density plot or **Spatial measurement maps**. Choose measurements and
classification filters in the left panel. **All classes** includes all objects.
Select specific classes to compare them separately with **Group by → Classification**.
Assign conditions in **CI Workflow 0.1.15 → Project images → Choose images**. Select one or more entries in the right list, choose **Assign group**, then **Save step**. In Interactive Analysis, uncheck **All image groups** to filter by condition. Use **Group by → Image group** or **Image group and classification** to compare groups. These filters are saved per plot. Scripts can read the **Image group** text column in both annotation and detection tables. Ungrouped entries have an empty value.

Bar charts can plot counts, means or medians. Spatial measurement maps color
the actual object outlines on the selected Z slice and timepoint with QuPath's
color LUTs, display limits, range filtering and adjustable overlay opacity.

Use **Add to Plots** to queue another chart and **Update plot** to edit a
queued chart. **Generate plot** previews edited settings in the right panel. With a saved plot selected and unchanged, it regenerates the saved list. Save
PNG or SVG from **Plots** and export the plotted values or summaries as
CSV from **Tables**. Use the **Interactive Analysis** workflow step with the same
settings to generate plots in a batch. Use CI Workflow 0.1.12 or later to install the released step. Run the workflow with the step's
settings empty to prepare measurements first. Then open the step's **Settings**
to view the last run's plots and tables beside the settings. Select a saved plot to open its result, or edit the settings and preview the changes. **Save step** stores
the settings directly when the workflow is already saved and has no other
pending edits. Use **Save** for new workflows and graphs with pending edits.
Connect **Results** to **Save Results** for batch export.

## Run an analysis

1. Open a QuPath image and select **Current Image**. Choose **Annotations**,
   **Detections**, or both. Use **Selected Objects Only** to match the current
   QuPath object selection. To use an export, choose **Measurement File** and
   open a UTF-8 CSV, TSV, or QuPath TXT file. Set the delimiter explicitly if
   the preview reports ambiguity.
2. Select a language and click **New**, or use **Import…** for an existing
   `.py`, `.R`, or `.groovy` file. Adjust settings at the top of the script and click
   **Run**. **Save** stores the script under `pythonscripts/` beside the
   current project's `.qpproj` file.
3. Inspect the output in one of the four tabs. **Save…** exports only the
   selected result. **Copy** copies text, selected or visible table rows,
   or the selected image to the clipboard. Save a table to export every row.
   **Show in Viewer** locates a linked object or rendered region in the open
   source image.

Each starter summarizes measurements, produces a linked table and a histogram
when numeric measurements are available, and can render
QuPath object outlines. View the [script contract](src/main/resources/qupath/ext/cianalysis/skill/contract.md)
for custom outputs, including filled overlays, overview images, annotation
crops, and script-generated PNGs.

### Preview, examples, and run archives

- **Input Preview…** shows the selected source, live object counts, and exact
  column names. **Run** uses the current input directly and reports input or
  runtime errors in CI Analysis.
- **Start from Example** opens an editable Python script for annotation intensity,
  classification counts, a linked two-channel scatter, or class overlays.
- **Save Run…** exports a ZIP with the exact script text, the original request,
  runtime version, and the selected results. Select **Include a copy of the input
  measurement tables** to include the captured measurement data.
- In a linked scatter plot, clicking a point selects its row in **Tables** and
  locates the corresponding QuPath object. The **Interactive** toggle switches
  between the point view and the script's PNG. The first 1,000 rows supply points
  for the interactive preview.
- In **Plots**, use **Save SVG…** or **Copy SVG**. A PNG and SVG with the same filename stem appear
  together. The PNG provides the preview, and **Save Run…** includes both files
  when you select that plot. For a PNG-only plot, the SVG actions embed the original PNG.
- A QuPath-rendered PNG includes a scale bar when the source has physical pixel
  calibration and a legend for visible overlays. Use overlay labels to name
  classes. The PNG includes these elements when saved or copied.

### Batch analysis

**Run on Selected Images…** runs the current script once per chosen project
image with its saved annotations or detections. The **Batch status** table and
the Text tab report progress and errors per image. Tables with matching titles
are combined with project image and entry ID columns. Individual outputs are
available in the result menu, and linked results can open their source image.

When CI Analysis runs as a workflow step, its **Results** button opens the same result
views in a dedicated **Script Results** window. Use the per-tab save buttons or
**Save Run…** to export the selected output.

## AI Help

1. Open a local project, open **AI Help**, and select **Claude Code** or **Codex**.
   The top of the window shows the Local MCP status.
2. Review the visible setup command. Use **Copy MCP Command** to paste it into
   PowerShell on Windows or a terminal on macOS/Linux. Run the Claude Code
   command from the directory you use with Claude Code. Setup is only needed
   once per client configuration. [Codex MCP](https://developers.openai.com/codex/mcp) · [Claude Code MCP](https://code.claude.com/docs/en/mcp)
3. Use **Copy Prompt**, paste it into a chat in the selected client, and add
   your analysis request. **Include measurement column names** optionally adds
   source types and column names from the selected QuPath input.

For manual import, use **Download Skill** with the same prompt. Import the
returned script, review it, and click **Run**.

Scripts execute with the current user's permissions.

## Local MCP

Install the separate [CI MCP Server](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-mcp-server) extension to use the local tools. CI Analysis opens the same server controls as CI Workflow.

Local MCP starts when CI Analysis opens with a local project or when you open a
local project with CI Analysis already visible. **Local MCP…** shows the
connection status and activity log. You can keep this window open while
working in QuPath and use it to pause or resume MCP.

| MCP tool | What it returns or does |
| --- | --- |
| `get_context` | The active project name, CI Analysis script contract, and exact column names. |
| `list_scripts`, `read_script` | Saved Python and R filenames and, for one script, its source and revision. |
| `write_script` | Saves a new script or an edit in `pythonscripts/`. Use the revision from `read_script` for an edit. |
| `request_run` | Starts a saved script by `name` or the `request_id` from `write_script`. |
| `get_status` | Returns the state of a run by `request_id`. |
| `get_results`, `read_result` | Read the latest MCP run's text, page through a table, or view a PNG preview of a plot or image. |

`get_context` and `request_run` accept `sources` and `selected_only`. For example,
use `{"sources":["annotations"],"selected_only":false}` to select all annotations
in the current image. Omitting the arguments uses the settings in CI Analysis.
Replacing the current run replaces the results available via MCP. Save an output
in QuPath to keep it.

The adapter uses Python's standard library and a loopback connection to QuPath.
Closing CI Analysis unregisters its tools. Pausing the shared server ends the connection. Switching projects also
stops an active MCP run and starts a new session for the new local project.
The client calls `get_context` to reconnect and check the active project.
After upgrading to 0.5.0, reopen CI Analysis and reconnect the MCP client to load
the updated adapter. The existing client registration can be reused.

Use the [all-output example](examples/ci-analysis-output-test.py) to try text,
a table, a plot with PNG and SVG exports, a Python image, and an overlay on the
active QuPath image.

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
  -Image "C:\path\to\test-image.ome.tif" -Isolated
```

The test exercises the stdio adapter against QuPath, including automatic save
and run, revision checks, result inspection, and project changes. The GUI
checks include both AI Help client choices, SVG saving and clipboard, input
previews, linked scatter points, run archives, calibrated PNG decorations, and a
multi-image batch.

See [the development plan](PLAN.md) for the runtime and workflow decisions.

### Time series and animated results

Histogram is the default. Use Time series in Interactive Analysis to count objects per frame or plot a measurement mean or median. Minutes are available for strictly increasing acquisition timestamps. Otherwise the horizontal axis is the one-based frame number. Spatial measurement maps use the selected Z and T. Select Frame (1-based) or Elapsed time (min) as a numeric axis for other charts.

Write a GIF in output/ to display a Movies tab in Script Results. Declare it as kind movie if you use results.json. Use 2–5000 frames with at most 48 million decoded pixels per GIF. Save GIF preserves the animation. In a workflow, a connected Results archive can supply movies as relative input paths in request.movies. Save Results includes GIFs with image exports. A PDF is static.
