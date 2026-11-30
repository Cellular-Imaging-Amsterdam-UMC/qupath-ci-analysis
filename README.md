# QuPath CI Analysis

CI Analysis runs ordinary Python scripts on QuPath measurements and shows
the results beside the script. It is a QuPath 0.7 extension for **Text**,
**Tables**, **Plots**, and **Images**, including source-image crops with
annotation and detection overlays.

## Install

Use QuPath 0.7.0 and enable the extension by copying
`qupath-ci-analysis-0.2.0.jar` into your QuPath extensions directory. Keep one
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
3. Ask the client to read or propose a script. Open **Review MCP Request…** in CI Analysis to inspect
   the proposal. **Save Script** writes a proposal to `pythonscripts/`. For a run request, **Confirm Run**
   executes the reviewed copy on the displayed input. You can save a proposal and run it separately.

| MCP tool | What it returns or requests |
| --- | --- |
| `get_context` | Input source types and column names or types, plus the script contract version. |
| `list_scripts`, `read_script` | Saved Python filenames and, for one script, its source and revision. |
| `propose_script` | A new Python file or an edit awaiting review. Pass the revision from `read_script` for an edit. |
| `request_run` | A QuPath confirmation request for a proposal's `request_id` or a saved script's `name`. |
| `get_status` | The state of a proposal or run by `request_id`. Inspect results in QuPath. |

The adapter uses Python's standard library and a loopback connection to QuPath.
QuPath starts the session on demand and ends it when you disable Local MCP,
switch projects, or close CI Analysis. Enable it again for a new project or
session. Client registration can be reused. Column context contains schema
metadata. The only project files exposed to the client are the scripts in
`pythonscripts/`.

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

The test exercises the actual stdio adapter against QuPath, including proposal
review, revision checks, run confirmation, and invalidation when the project changes.

See [the development plan](PLAN.md) for the runtime and workflow decisions.
