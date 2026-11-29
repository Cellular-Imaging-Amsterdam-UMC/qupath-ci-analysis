# QuPath CI Analysis

Development plan for a QuPath 0.7 extension that runs Python scripts on measurements. Edit the script on the left and inspect **Text**, **Tables**, **Plots**, or **Images** on the right. Images can show QuPath source pixels with overlays calculated by the script, such as outlines or class colors for selected cells.

**Status** — design with a technical proof of concept in QuPath 0.7.0 Standalone Full. The extension interface and packaging are planned.

## 1. Workflow and interface

Open **Extensions → CI Analysis → Open Analysis…**. Use one wide, resizable, non-modal JavaFX window with a draggable divider. Match CI Denoise, CI Deconvolve, CI DL Segmentation, and CI Tools in spacing, controls, and title-bar treatment. Use a green CI-style icon with a simple table and chart motif. Use English for all extension menus, buttons, status messages, errors, examples, documentation, and AI guidance. Preserve source measurement names, labels, and values as supplied. [CI Tools](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-tools) · [CI Denoise](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-denoise) · [CI Deconvolve](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-deconvolve) · [CI DL Segmentation](https://github.com/Cellular-Imaging-Amsterdam-UMC/qupath-ci-dl-segmentation)

| Area | Behavior |
| --- | --- |
| Input bar | Choose **Current Image** or **Measurement File**. For the current image, select **Annotations**, **Detections**, or both, and choose **All Objects** or **Selected Objects**. Show the source and object count or filename. |
| Script panel | **New**, **Import…**, **Save**, and **Save As…**. Add Python syntax highlighting and line numbers. Editable parameters are ordinary Python variables at the top of the script. |
| Output panel | **Text**, **Tables**, **Plots**, and **Images**. Show a result picker when a tab contains multiple items. Show the source and run time. Tables support sorting and report when the preview shows only part of the result. |
| Run controls | **Run** executes the current editor contents. **Stop** cancels the active run. **AI Help** offers **Copy Prompt** and **Download Skill**. |
| Result controls | **Save…** and **Copy** act on the selected result. Connected table rows and rendered images also offer **Show in Viewer**. |

Project scripts are UTF-8 `.py` files under `pythonscripts/` beside the `.qpproj` file. Create that folder on the first save. Mark unsaved edits and offer **Save**, **Discard**, or **Cancel** before switching or closing. Without an open project, analysis can run with a temporary draft. Saving a script requires opening a project.

Outputs are session-scoped. **Save…** supports TXT for text, CSV or TSV for tables, and PNG for plots and images. **Copy** puts plain text, tab-separated table cells, or an image on the clipboard. A full table remains exportable when its on-screen preview is capped. Temporary run files are cleaned up after the result is discarded.

## 2. Measurement inputs

- **Current Image.** Snapshot the active `ImageData` at run time, including unsaved measurements and object edits. Use `ObservableMeasurementTableData` for QuPath measurement columns, including applicable derived values. Return separate annotation and detection tables when both are selected. Preserve the available `Object ID`, names, units, missing values, and numeric precision. Explain an empty source or selection before running. [QuPath measurement model](https://github.com/qupath/qupath/blob/v0.7.0/qupath-gui-fx/src/main/java/qupath/lib/gui/measure/ObservableMeasurementTableData.java)
- **Measurement File.** Read CSV, TSV, and QuPath's tab-separated TXT, including Measurement Exporter files with multiple images. Support UTF-8 with and without a BOM. Show a column preview and offer comma, tab, or semicolon selection if detection is ambiguous. Report ambiguous headers or unreadable input before starting. [QuPath measurement export](https://qupath.readthedocs.io/en/stable/docs/tutorials/exporting_measurements.html)

## 3. Image outputs and overlays

Use the same division of responsibilities as OMERO.Analysis and ZarrViewer. The script selects what to show. QuPath resolves the image and renders it locally. A script that finds high-intensity cells can return a summary table, a histogram, and an image of the tissue with those cells outlined. The rendered image appears in **Images** immediately and follows the same save and copy behavior as other outputs.

- **Render from QuPath.** A script can request a downsampled overview, an explicit crop in full-resolution pixel coordinates, or a crop around an annotation. Use the source image and viewer display settings captured with the run. The request uses the captured Z/T plane by default and can specify a different valid plane. Start with one image per request and bound the longest side to 2,048 output pixels. Show the source and region alongside the result.
- **Draw overlays.** Support outlines and translucent fills for QuPath annotations and detections identified by source table and `Object ID`. The script can provide colors for analysis groups. QuPath resolves ROI geometry and clips it to the requested region and plane. Composite the overlays in a temporary render layer and export a flattened RGB PNG with `RenderedImageServer`. [QuPath rendered image export](https://qupath.readthedocs.io/en/stable/docs/advanced/exporting_images.html) · [RenderedImageServer.Builder](https://qupath.github.io/javadoc/docs/qupath/lib/gui/images/servers/RenderedImageServer.Builder.html)
- **Display an image supplied by Python.** A script can also declare a PNG it created as an `image` output. This works with both live measurements and a measurement file. An undeclared PNG is treated as a plot. QuPath-rendered images require the verified live-image context in v0.1. Binding an imported export to a project image can follow when it can be verified using more than a filename or object ID.
- **Navigate in QuPath.** For a linked result row, **Show in Viewer** validates the image and selects the object by ID. `centerROI` positions the viewer on the object and its Z/T plane. On a rendered image, the same action opens the corresponding region in the active source viewer. If the source image or object is unavailable, keep the existing result visible and explain why navigation is unavailable. [QuPathViewer 0.7 source](https://github.com/qupath/qupath/blob/v0.7.0/qupath-gui-fx/src/main/java/qupath/lib/gui/viewer/QuPathViewer.java)

## 4. Python runtime and result contract

**Use CPython launched with Java `ProcessBuilder` for v0.1.** Start a clean process for each run. Resolve the configured interpreter first and then use the one supplied by Standalone Full through `QUPATH_FULL_PYTHON`. Use the portable runtime's DLL paths. Add **Test Python** under settings to report the executable, version, and imports for NumPy, pandas, and Matplotlib.

| Option | Assessment |
| --- | --- |
| CPython subprocess | Matches the process approach used in CI Deconvolve and CI Denoise. Standalone Full already includes the needed packages. Temporary files provide a small, inspectable interface between Java and Python. |
| Appose with Pixi | QP-CAT demonstrates that this works within QuPath. Revisit it if profiling identifies repeated process startup or copying as a material cost, or if other CI extensions adopt a managed shared environment. [Appose](https://github.com/apposed/appose) · [QP-CAT](https://github.com/uw-loci/qupath-extension-cell-analysis-tools) |
| uv | A candidate for a one-click setup on standard QuPath installations. It can provision an isolated environment from a lockfile while the runner continues launching the interpreter directly. [uv locking and syncing](https://docs.astral.sh/uv/concepts/projects/sync/) |
| Aptoide or Apptainer | Aptoide distributes Android apps. Apptainer, if that was the reference, is a better fit for Linux/HPC than for Standalone Full on Windows. [Aptoide](https://en.aptoide.com/company/about-us) · [Apptainer installation](https://apptainer.org/docs/admin/latest/installation.html) |

Each run has a temporary folder with `script.py`, `request.json`, `input/`, and `output/`. Pass the path to `request.json` as the first argument. A versioned request describes each available source (`annotations`, `detections`, or `file`), its relative path, delimiter, and encoding. Live-image requests also provide image bounds and current Z/T. QuPath retains the source binding and ROI lookup locally.

- Standard output and standard error appear under **Text**. CSV and TSV files appear under **Tables**. Matplotlib uses the headless `Agg` backend and PNG for **Plots**.
- An optional `output/results.json` supplies titles, viewer links, and image requests. A table item can specify a source and object-ID column. For example, an image item can request a crop and a color overlay as follows.

```json
{
  "version": 1,
  "items": [
    {
      "kind": "qupath_image",
      "title": "High-intensity cells",
      "region": {"x": 100, "y": 200, "width": 512, "height": 512, "z": 0, "t": 0},
      "overlays": [
        {"source": "detections", "object_id": "<ID from input>", "mode": "outline", "color": "#41D69A"}
      ]
    }
  ]
}
```

- Resolve result paths within `output/` and validate image bounds, planes, and IDs. Keep usable text, tables, and plots available if an individual image request fails. Show the image error beside that result.
- Run the subprocess, file parsing, and image rendering off the JavaFX thread. Stream logs with a bounded preview, preserve tracebacks, and terminate child processes on cancellation. Clean up run files after stopping or discarding the result and recover stale extension-owned run folders on restart.
- Imported scripts open in the editor. The user starts them with **Run**. Python executes with the current user's OS permissions. The AI handoff uses explicit copy and download actions.

## 5. AI assistance

**Download Skill** provides a versioned Agent Skill with `SKILL.md`, the request and result contract, and one tested example. The skill explains how to create or edit a script, put parameters at the top, preserve column names and units, and return the requested outputs. Include an example that preserves detection IDs and requests a QuPath overlay image. Document how to import the code, review it, run it, and share a traceback. [Agent Skills specification](https://agentskills.io/specification)

**Copy Prompt** copies the task and contract version. An optional **Include Column Schema** shows the user exactly what will be added. Limit this schema to source types, column names, and known types and units.

> Use the attached QuPath CI Analysis skill to create or edit a Python script for my analysis. Put editable parameters at the top. Use the supplied sources, column names, and units. Include text, a table, a plot, or a QuPath image with overlays as requested. Preserve the original object IDs when returning cell-level or annotation-level results, and use those IDs for any overlays. Return the full Python file for me to review and run in QuPath.

| Route | Decision |
| --- | --- |
| Claude or ChatGPT with prompt and skill | The default in v0.1. The assistant writes or edits code and the user reviews and runs it in QuPath. A local coding client can also edit an authorized script under `pythonscripts/`. QuPath can reload that file while preserving unsaved editor changes. |
| Local MCP for Claude Code or Codex | Evaluate after v0.1 if file handoff adds enough friction. An opt-in local stdio adapter could expose the schema and selected script, submit an edit proposal, or request a run. Reuse the same application functions, scope the adapter to the active project, and confirm the code and run in QuPath. [Claude Code MCP](https://code.claude.com/docs/en/mcp) · [Codex MCP](https://developers.openai.com/codex/mcp) |
| Remote HTTP API or ChatGPT custom MCP | A separate deployment decision requiring connectivity and access management for a local desktop application. Keep the prompt and skill as the standard workflow for ChatGPT. [ChatGPT custom MCP](https://help.openai.com/en/articles/12584461-connecting-custom-mcp-servers-in-chatgpt) |

## 6. Implementation and acceptance

| Step | Acceptance |
| --- | --- |
| 1. Extension shell | QuPath 0.7.0 Standalone Full loads the JAR. Check the CI icon, English UI, layout, focus, and light/dark appearance. Reopen a project and verify that its scripts are available. |
| 2. Inputs and execution | Run the same example with annotations, detections, both sources, and a QuPath export. Test live edits, selected objects, missing values, paths with spaces and Unicode, and a large synthetic table. Measure snapshot time, memory, and interpreter startup. Check errors, cancellation, and cleanup. |
| 3. Four outputs and viewer | One run produces text, a table, a plot, and a source-image crop with a colored overlay. Verify independent save and copy actions, correct pixels and Z/T, result-to-viewer links, and project state after the run. Check a generated PNG, a renamed or deleted object, a switched image, an invalid region, and an unbound export. |
| 4. AI handoff and distribution | Exercise the skill and copied prompt in Claude and ChatGPT with synthetic measurements. Confirm script creation, editing, review, execution, and overlay output. Test the release JAR through the existing CI installation route in Standalone Full. |

### Technical proof of concept

The Windows QuPath 0.7.0 Standalone Full CLI read one synthetic annotation and two detections through QuPath's measurement model. The live TSV preserved Unicode, missing values, and the precision returned by QuPath. The standard TXT export included the same detection IDs and rounded the measurement further. QuPath started bundled CPython 3.12.13 with `ProcessBuilder`. pandas 3.0.3 and Matplotlib 3.11.0 read the inputs and wrote a CSV and a PNG plot.

Python also wrote a crop and overlay request for a detection ID from the live measurements. The QuPath harness resolved the ROI, rendered a PNG through `RenderedImageServer`, and verified that an overlay pixel changed, a background pixel matched the source, and the detection kept its class. These checks exercised the CLI and rendering path. The JavaFX interface, clipboard actions, and AI workflow remain implementation acceptance tests.
