---
name: qupath-ci-analysis
description: Analyze QuPath object measurements with Python and review result tables, plots and overlays.
---

# Analysis

Call `get_context` for the active sources and exact column names. Use `read_script` to obtain the current revision before editing an existing script. Use `write_script`, `request_run`, `get_status` and `get_results` to save and inspect the run. Read individual output items with `read_result`.

In a workflow, `annotations` and `detections` select object sources and `script` contains Python source. A multi-image workflow request contains merged tables with `Project Image` and `Project Entry ID`. Use `request.json` rather than hard-coded measurement paths. For a single-image overlay follow the contract returned by `get_context`.

To export project images, annotations or CSV measurements with a run summary,
use the EXPORT step through workflow tools. Choose at least one of images,
annotations, annotationMeasurements and detectionMeasurements. The same
export is available interactively in CI Analysis.

For script outputs, connect ANALYSIS to SAVE_RESULTS on the RESULTS port.
SAVE_RESULTS can collect several independent analyses into separate source
folders and can generate one PDF (pdf: true). Choose loose text, tables, plots and images independently of the PDF
sections selected with pdfText, pdfTables, pdfPlots and pdfImages.
