# QuPath CI Analysis

CI Analysis runs ordinary Python scripts on QuPath measurements and shows
the results beside the script. It is a QuPath 0.7 extension for **Text**,
**Tables**, **Plots**, and **Images**, including source-image crops with
annotation and detection overlays.

## Install

Use QuPath 0.7.0 and enable the extension by copying
`qupath-ci-analysis-0.4.0.jar` into your QuPath extensions directory. Keep one
CI Analysis JAR in that directory.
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

### Preview, examples, and run archives

- **Input Preview…** shows the selected source, live object counts, and exact
  column names. **Run** uses the current input directly and reports input or
  Python errors in CI Analysis.
- **Start from Example** opens an editable Python script for annotation intensity,
  classification counts, a linked two-channel scatter, or class overlays.
- **Save Run…** exports a ZIP with the exact script text, the original request,
  Python version, and the selected results. Select **Include a copy of the input
  measurement tables** to include the captured measurement data.
- In a linked scatter plot, clicking a point selects its row in **Tables** and
  locates the corresponding QuPath object. The **Interactive** toggle switches
  between the point view and the script's PNG. The first 1,000 rows supply points
  for the interactive preview.
- A QuPath-rendered PNG includes a scale bar when the source has physical pixel
  calibration and a legend for visible overlays. Use overlay labels to name
  classes. The PNG includes these elements when saved or copied.

### Batch analysis

**Run on Selected Images…** runs the current script once per chosen project
image with its saved annotations or detections. The **Batch status** table and
the Text tab report progress and errors per image. Tables with matching titles
are combined with project image and entry ID columns. Individual outputs are
available in the result menu, and linked results can open their source image.

## AI Help

Use **Download Skill…** and **Copy Prompt** to work with Claude or ChatGPT.
**Include Column Schema** adds only source types and column metadata after
preview. Import the returned script, review its contents, and click **Run**.
Python scripts execute with the current user's permissions.

## Local MCP

1. Open a local project and go to **Extensions → CI Analysis → Open Analysis… → Local MCP…**.
2. Choose **Enable for This Project**. Use **Copy Codex Setup** or **Copy Claude Code Setup** and
   paste the command into PowerShell on Windows or a terminal on macOS/Linux. Run the Claude Code
   command from the directory where you want its local client configuration. The command registers
   a standard stdio MCP server. [Codex MCP](https://developers.openai.com/codex/mcp) · [Claude Code MCP](https://code.claude.com/docs/en/mcp)
3. Ask the client to save, run, and inspect a script. Enabling Local MCP authorizes
   those actions for the active project. **MCP Activity** records saves, runs, result reads,
   and errors in a separate window that can stay open while you work in QuPath.

| MCP tool | What it returns or does |
| --- | --- |
| `get_context` | The CI Analysis script contract and exact column names. |
| `list_scripts`, `read_script` | Saved Python filenames and, for one script, its source and revision. |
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
Disabling Local MCP, switching projects, or closing CI Analysis ends the session.
Switching projects also stops an active MCP run. After upgrading, enable Local MCP
and reconnect the client to load the updated tools. The existing client registration
can be reused. Use the [all-output example](examples/ci-analysis-output-test.py) to
try text, a table, a plot, a Python image, and an overlay on the active QuPath image.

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
checks include input previews, examples, linked scatter points, run archives,
calibrated PNG decorations, and a multi-image batch.

See [the development plan](PLAN.md) for the runtime and workflow decisions.
