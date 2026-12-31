---
name: qupath-ci-analysis
description: Analyze QuPath object measurements with Python, R, or QuPath Groovy and review result tables, plots and overlays.
---

# Analysis

CI Analysis 0.5.20 with CI Workflow 0.1.64 can run the current CI Analysis script on the measurement tables archived by the last compatible full run. Use **Run analysis only** in the workflow editor after editing the script. Keep the same source selection, groups, upstream steps and table choices. Connected Results inputs come from their supplying steps. A new archive and connected Save Results outputs are written in a separate run. A script can still read external files or change data. Review the current code before running it. Groovy scripts that need a live viewer or image should use a full run.

In a CI Analysis workflow step, print a line such as `print("CI_PROGRESS 35 Measuring regions", flush=True)` in Python. Use whole percentages from 0 to 100 in ascending order, followed by a short phase or item count. The editor reserves part of the step for collecting inputs, reading output and saving the archive. Scripts without markers still show these phases. Keep sensitive information out of progress messages and exception text. Use CI Workflow 0.1.62 or newer for the elapsed timer and inline error details.

Call `get_context` for the active sources and exact column names. Use `read_script` to obtain the current revision before editing an existing script. Use `write_script`, `request_run`, `get_status` and `get_results` to save and inspect the run. Read individual output items with `read_result`.

In a workflow, `annotations` and `detections` select object sources and `script` contains the script source. Annotation and detection tables include the `Image group` text column from project metadata. Empty values mean ungrouped. A multi-image workflow request contains merged tables with `Project Image` and `Project Entry ID`. For Interactive Analysis, use `imageGroups` for exact group-name filters and `group` values `IMAGE_GROUP` or `GROUP_CLASS` for condition comparisons. Read the request path from `sys.argv[1]` in Python, `commandArgs(trailingOnly = TRUE)[1]` in R, or `args[0]` in QuPath Groovy. Resolve all measurement paths relative to that request. For a single-image overlay follow the contract returned by `get_context`.

A Results connection from CI Confluence adds field and well confluence tables to the request. For example, a step named `confluence` supplies the source keys `confluence_confluence_fields` and `confluence_confluence_wells`. Keep the acquisition time and replicate columns when summarizing coverage. Image inputs are optional when there are connected result tables.

Give each new script a descriptive filename ending in `.py` for Python, `.R` for R, or `.groovy` for QuPath Groovy. Use `GroovyResults` from `qupath.ext.cianalysis` for the same table, plot and overlay contract in Groovy.
For `write_script`, use that filename. For a workflow Analysis step, set `settings.scriptName` to it.
For each plot, save PNG and SVG with the same stem, or declare the vector file with `svg` in `results.json`.

To export project images, annotations or CSV measurements with a run summary,
use the EXPORT step through workflow tools. Choose at least one of images,
annotations, annotationMeasurements and detectionMeasurements. The same
export is available interactively in CI Analysis.

For script outputs, connect ANALYSIS to SAVE_RESULTS on the RESULTS port.
SAVE_RESULTS can collect several independent analyses into separate source
folders and can generate one PDF (pdf: true). Choose loose text, tables, plots and images independently of the PDF
sections selected with pdfText, pdfTables, pdfPlots and pdfImages.
Save Results writes all exported tables as comma-separated UTF-8 CSV, including TSV input tables.

Interactive Analysis reports chart images and spatial maps under Plots. Check the returned item kinds when saving. Standalone script results may also contain separate Images.


## Reference

https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/extensions.html#analysis

- INTERACTIVE_ANALYSIS (IMAGES, OBJECTS, MEASUREMENTS → RESULTS) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-interactive-analysis
- ANALYSIS (IMAGES, OBJECTS, MEASUREMENTS, RESULTS → RESULTS) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-analysis
- EXPORT (IMAGES, OBJECTS, MEASUREMENTS → sink) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-export
- SAVE_RESULTS (RESULTS → sink) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-save-results


## Positive fractions

Use CI Analysis 0.5.13 for threshold charts. POSITIVE and PLATE_POSITIVE pool finite X values. The default comparison is GT with threshold 0. Accept GT, GE, LT or LE and a finite numeric threshold. Include positive and negative targets in the denominator. BOX and VIOLIN accept unit OBJECT, IMAGE_COUNT, IMAGE_MEAN or IMAGE_POSITIVE. For a binary flag choose IMAGE_POSITIVE, axis PERCENT or FRACTION and group IMAGE_GROUP. Use axis LOG only for strictly positive observations. Plot previews page independently of images. Saved run results belong to the selected workflow snapshot. Run deletion requires confirmation in QuPath, including removal of any listed project images.

## Time series and animated results

Use plot TIME with summary COUNT, MEAN or MEDIAN. Counts include empty frames. Use Frame (1-based) and Elapsed time (min) as numeric axes when available. Choose the 1-based timepoint for spatial maps. Use linear time, with frame number if physical timing is missing.

An animated GIF in output/ appears under Movies. Use kind movie in results.json. Use 2–5000 frames with at most 48 million decoded pixels in total per movie. Connected movies appear as relative input paths in request.movies. Copy only the requested movies into output/. Save Results exports GIFs with images.

## Plate Analysis, Track Analysis and SuperPlots

CI Analysis 0.5.16 adds two dedicated reports under Extensions → CI Analysis. Use CI Workflow 0.1.47 or newer for the corresponding workflow steps. Python with NumPy, pandas and Matplotlib is required. Each report has an interactive results window and a standard analysis.zip archive.

- **Plate Analysis** reads saved object measurements with well metadata. In a workflow, use a Measurements connection, for example from Extra Measurements. Select the population, response and reference wells for each plate. Check field counts, object counts and area flags before interpreting well scores. Z prime needs two distinct control populations and enough replicate wells.
- **Track Analysis** opens CI Trackastra Results. Optionally add matching CI Confluence Results to compare cell counts with coverage. For shape or signal plots connect Measurements from the tracked population. Verify frame intervals, distance units and quality flags before comparing speeds.
- **SuperPlot · replicates** in Interactive Analysis accepts metadata keys or per-image overrides through Edit design. Map condition and biological replicate explicitly. Repeated fields of a well share one technical replicate ID. The fallback is the well, then the image. Fields contribute equally within each technical replicate. Technical replicates contribute equally to their biological replicate, and each biological replicate contributes once to the condition. The summary uses biological n and sample SD. Treat a single replicate as descriptive. The dots may be subsampled for display. The summaries use all included observations.
- **Time autocorrelation** uses a varying measurement on at least three evenly spaced frames. Select Frame measurements annotations for the output of Measure Frames. Compare the lag table with the time series before interpreting a periodic signal.

Use plots[].plot SUPERPLOT with design.conditionKey, design.biologicalKey and design.technicalKey. Example keys are Image group, Biological replicate and Technical replicate. Choose IMAGE_COUNT for counts, OBJECT for individual measurements or IMAGE_MEAN for field means. Use AUTOCORRELATION with a measurement x for lag analysis. Never create independent replicate IDs from field numbers or make an inference from the number of cells alone. Preserve the existing script when a user only asks for a report.

### Results in a workflow

Open **Results** on the step whose output you want to inspect. Interactive Analysis, CI Trackastra and Compare Segmentations identify the source in both the title bar and heading. Only a scripted CI Analysis run opens **Script Results**. Plate Analysis and Track Analysis keep their own report viewers.

For object counts over time, connect the detector, filter or tracker **Measurements** output to Interactive Analysis and select **Time series → Object count**. For pixel intensities or thresholded areas and volumes over time, use **Measure Frames** directly on **Images**. It works even without detected objects or tracks.
