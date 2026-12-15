---
name: qupath-ci-analysis
description: Create, edit, or troubleshoot Python, R, and QuPath Groovy scripts for QuPath CI Analysis measurement tables, plots, and QuPath image overlays.
metadata:
  version: "0.1.0"
---

# QuPath CI Analysis

Use [the version 1 script contract](references/contract.md) and the matching
[Python starter](scripts/new-analysis.py), [R starter](scripts/new-analysis.R), or [QuPath Groovy starter](scripts/new-analysis.groovy).

1. Write a Python, R, or QuPath Groovy script in the requested language. Give it a descriptive
   filename ending in `.py`, `.R`, or `.groovy` and put editable settings at the top.
2. Read the first command-line argument as the path to the JSON request.
3. Use the source keys and exact measurement names supplied by the user.
   Ask for the column name or units when required for the analysis.
4. Handle missing values explicitly. Preserve the input object IDs in
   per-object outputs. A native overlay references objects from a live source.
5. Emit plain text, CSV tables, PNG images, and optional QuPath image requests
   as described in the contract. Save each plot as PNG and SVG with
   the same filename stem.
6. Return the complete script. Point the user to **Extensions → CI Analysis →
   Open Analysis…**, **Import…** and **Run**. For an existing script, explain
   which top-level settings changed. The user can copy the **Text** traceback
   when troubleshooting a run.

Standalone Full provides NumPy, pandas and Matplotlib for Python. Its R
environment provides jsonlite, readr, dplyr, ggplot2, ragg and svglite.
Use synthetic measurements for examples and local trials. Treat the
user's measurement values, images and project names as private context.

Interactive Analysis reports chart images and spatial maps under Plots. Check the returned item kinds when saving. Standalone script results may also contain separate Images.


## Reference

https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/extensions.html#analysis

- INTERACTIVE_ANALYSIS (IMAGES, OBJECTS, MEASUREMENTS → RESULTS) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-interactive-analysis
- ANALYSIS (IMAGES, OBJECTS, MEASUREMENTS, RESULTS → RESULTS) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-analysis
- EXPORT (IMAGES, OBJECTS, MEASUREMENTS → sink) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-export
- SAVE_RESULTS (RESULTS → sink) https://cellular-imaging-amsterdam-umc.github.io/qupath-ci-catalog/workflow.html#step-save-results


## Positive fractions

Use CI Analysis 0.5.13 for threshold charts. POSITIVE and PLATE_POSITIVE pool finite X values. The default comparison is GT with threshold 0. Accept GT, GE, LT or LE and a finite numeric threshold. Include positive and negative targets in the denominator. BOX and VIOLIN accept unit OBJECT, IMAGE_COUNT, IMAGE_MEAN or IMAGE_POSITIVE. For a binary flag choose IMAGE_POSITIVE, axis PERCENT or FRACTION and group IMAGE_GROUP. Use axis LOG only for strictly positive observations. Plot previews page independently of images. Saved run results belong to the selected workflow snapshot. Run deletion requires confirmation in QuPath, including removal of any listed project images.
