"""CI Analysis starter for measurements, text, a table, a plot and an overlay."""

# Set an exact measurement column, or leave None to choose a numeric column.
SOURCE = None  # Prefer detections, then annotations, then the first input.
MEASUREMENT = None
MAX_OVERLAYS = 25

import csv
import json
import math
import sys
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt


def number(value):
    try:
        result = float(value)
    except (TypeError, ValueError):
        return math.nan
    return result if math.isfinite(result) else math.nan


# Read the request and its measurement table. Keep the original column names and IDs.
request_path = Path(sys.argv[1])
request = json.loads(request_path.read_text(encoding="utf-8"))
sources = request["sources"]
source = SOURCE or next((key for key in ("detections", "annotations") if key in sources),
                        next(iter(sources), None))
binding = sources[source]
with (request_path.parent / binding["path"]).open(encoding=binding["encoding"], newline="") as stream:
    reader = csv.DictReader(stream, delimiter=binding["delimiter"])
    columns = reader.fieldnames or []
    rows = list(reader)

metadata = {"Image", "Project Image", "Project Entry ID", "Object ID", "Object type",
            "Name", "Classification", "Parent", "ROI", "Z-slice", "Timepoint"}
if MEASUREMENT is not None and MEASUREMENT not in columns:
    raise ValueError(f"Unknown measurement column: {MEASUREMENT}")
candidates = [MEASUREMENT] if MEASUREMENT is not None else sorted(
    (column for column in columns if column not in metadata), key=lambda column: column.startswith("Centroid")
)
for measurement in candidates:
    measured = [(row, number(row[measurement])) for row in rows]
    measured = [(row, value) for row, value in measured if math.isfinite(value)]
    if measured:
        break
else:
    raise ValueError("No finite numeric measurement found. Check Input Preview and set MEASUREMENT.")

# Print a summary for the Text tab and keep Object ID in the results table.
print(f"{source}: {len(rows)} rows; {len(measured)} finite values for {measurement}")
output = request_path.parent / "output"
id_column = "Object ID"
table_columns = [id_column, measurement] if id_column in columns and measurement != id_column else [measurement]
with (output / "measurements.csv").open("w", encoding="utf-8", newline="") as stream:
    writer = csv.DictWriter(stream, fieldnames=table_columns, extrasaction="ignore")
    writer.writeheader()
    writer.writerows(row for row, _ in measured)
table = {"kind": "table", "path": "measurements.csv", "title": "Measurements"}
if source in ("annotations", "detections") and id_column in columns:
    table.update(source=source, object_id_column=id_column)

# Save a PNG preview and a matching SVG vector plot.
fig, ax = plt.subplots(figsize=(7, 4), layout="constrained")
ax.hist([value for _, value in measured], bins=20, color="#237f6a")
ax.set(xlabel=measurement, ylabel="Objects", title="Measurement distribution")
fig.savefig(output / "distribution.png", dpi=180)
fig.savefig(output / "distribution.svg")
plt.close(fig)
items = [table, {"kind": "plot", "path": "distribution.png", "svg": "distribution.svg",
                 "title": "Measurement distribution"}]

# Ask QuPath to render an image with outlines around the highest measurements.
if "image" in request and "source" in table:
    ranked = sorted(measured, key=lambda pair: pair[1], reverse=True)
    ids = [row[id_column] for row, _ in ranked if row[id_column]][:MAX_OVERLAYS]
    if ids:
        overlays = [{"source": source, "object_id": object_id, "mode": "outline", "color": "#41D69A"}
                    for object_id in ids]
        items.append({"kind": "qupath_image", "title": "Highest measurements", "overlays": overlays})

(output / "results.json").write_text(json.dumps({"version": 1, "items": items}), encoding="utf-8")
