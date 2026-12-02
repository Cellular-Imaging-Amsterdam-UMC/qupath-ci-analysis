---
name: qupath-ci-analysis
description: Create, edit, or troubleshoot Python scripts for QuPath CI Analysis measurement tables, plots, and QuPath image overlays.
metadata:
  version: "0.1.0"
---

# QuPath CI Analysis

Use [the version 1 script contract](references/contract.md) and the
[measurement summary example](scripts/measurement-summary.py).

1. Write a standalone Python 3.12 script. Give it a descriptive filename such
   as `channel-1-cell-counts.py` and put editable settings at the top.
2. Read the first command-line argument as the path to the JSON request.
3. Use the source keys and exact measurement names supplied by the user.
   Ask for the column name or units when required for the analysis.
4. Handle missing values explicitly. Preserve the input object IDs in
   per-object outputs. A native overlay references objects from a live source.
5. Emit plain text, CSV tables, PNG images, and optional QuPath image requests
   as described in the contract. Save each Matplotlib plot as PNG and SVG with
   the same filename stem.
6. Return the complete script. Point the user to **Extensions → CI Analysis →
   Open Analysis…**, **Import…** and **Run**. For an existing script, explain
   which top-level settings changed. The user can copy the **Text** traceback
   when troubleshooting a run.

The standard Standalone Full environment provides NumPy, pandas and Matplotlib.
Use it for examples and local trials with synthetic measurements. Treat the
user's measurement values, images and project names as private context.
