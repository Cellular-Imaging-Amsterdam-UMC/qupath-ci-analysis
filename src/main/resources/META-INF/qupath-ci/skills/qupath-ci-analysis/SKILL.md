---
name: qupath-ci-analysis
description: Analyze QuPath object measurements with Python, R, or QuPath Groovy and review result tables, plots and overlays.
---

# Analysis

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

For Interactive Analysis, POSITIVE shows the percentage of finite measurements above zero, grouped using group (for example IMAGE_GROUP). PLATE_POSITIVE pools the same counts per HCS plate and well. Set x to the exact measurement, for example Aggregates: Positive. Leave class filters empty to keep both positive and negative targets. Missing values are excluded. The plots and their CSV tables are generated on the analysis step.
