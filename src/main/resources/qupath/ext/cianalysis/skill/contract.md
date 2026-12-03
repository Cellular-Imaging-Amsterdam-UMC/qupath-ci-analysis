# QuPath CI Analysis script contract, version 1

CI Analysis runs a Python (`.py`) or R (`.R`) script and passes a UTF-8 JSON request
as its first argument. Read it from `sys.argv[1]` in Python or
`commandArgs(trailingOnly = TRUE)[1]` in R. The request's parent serves as the run directory. Read input assets
relative to that directory. Write results in its existing `output/` folder.

```json
{
  "version": 1,
  "sources": {
    "detections": {"path": "input/detections.tsv", "delimiter": "\t", "encoding": "utf-8"}
  },
  "image": {"width": 2048, "height": 1024, "z": 0, "t": 0, "z_slices": 1, "timepoints": 1}
}
```

Source names are `annotations`, `detections`, or `file`. Check for their presence
and pass each source's delimiter and encoding to the CSV reader. The `image`
field is available for Current Image. In R use `request[["image"]]` to check
for it, because a combined workflow request can contain `image_count`.
QuPath's live tables include `Object ID`.
Keep IDs as text. Object identifiers from a file are ordinary data.

- Text comes from stdout and stderr. Use `print()` for a summary.
- CSV and TSV files directly inside `output/` show as tables.
- PNG files directly inside `output/` show as plots. Use Matplotlib's `Agg` backend in Python or `ragg` in R.
- To offer vector export, save a UTF-8 SVG beside the PNG using the same
  filename stem, or set the plot item's `svg` path explicitly. An SVG can also
  stand alone for save and copy. Supply a PNG for a rendered preview.
- `output/results.json` can name files, link table rows to objects and request
  image rendering. Paths in the manifest are relative to `output/`.
- `kind: "image"` shows a script-generated PNG in Images. `kind: "qupath_image"`
  asks the QuPath renderer for a flattened RGB image of the live input.

```json
{
  "version": 1,
  "items": [
    {"kind": "table", "path": "cells.csv", "title": "Selected cells", "source": "detections", "object_id_column": "Object ID"},
    {"kind": "plot", "path": "histogram.png", "svg": "histogram.svg", "title": "Intensity distribution"},
    {"kind": "image", "path": "mask.png", "title": "Computed mask"},
    {
      "kind": "qupath_image",
      "title": "Selected cells in QuPath",
      "region": {"x": 100, "y": 100, "width": 512, "height": 384},
      "overlays": [
        {"source": "detections", "object_id": "<ID from input>", "mode": "outline", "color": "#41D69A"}
      ]
    }
  ]
}
```

For QuPath images, coordinates use full-resolution pixels and Z/T are zero
based. An omitted region gives an overview. An omitted Z/T uses the plane from
the run, or the annotation's plane for `region: {"annotation_id":"<ID>"}`.
An annotation crop uses an ID from the live annotations input. Overlay modes
are `outline` and `fill`. The requested image is downsampled to at most 2,048 pixels
on its longest side. Specify up to 10,000 overlay objects per image. A render
uses the source image's captured channel and display ranges.

Calibrated QuPath images have a burned-in scale bar by default. Each visible
overlay contributes its color and optional `label` to the legend. The object's
classification or source type supplies a default label. Set `"scale_bar": false` or
`"legend": false` in the image result to switch off that annotation. The
rendered PNG carries the annotations when saved or copied.

A plot manifest item can also point to its numeric data for an interactive
scatter view. The PNG supplies the regular preview and MCP preview. Use the
**Save SVG…** and **Copy SVG** actions use the vector file when available.
For a PNG-only plot, these actions embed the original PNG in an SVG file.

```json
{
  "kind": "plot",
  "path": "scatter.png",
  "title": "Two-channel scatter",
  "scatter": {
    "path": "points.csv",
    "x_column": "Channel 1",
    "y_column": "Channel 2",
    "source": "detections",
    "object_id_column": "Object ID"
  }
}
```

Include `points.csv` as a table result to select its row from the scatter.
Live object linking also requires a source type and the original object ID.
The interactive view uses up to 1,000 data rows. For a batch, each script
invocation receives one project's image in the usual `image` binding.

Results stay in the session until the user saves or copies them. A table's
Save action exports all records. The preview and clipboard selection are
limited to rows and columns available in the table view.
