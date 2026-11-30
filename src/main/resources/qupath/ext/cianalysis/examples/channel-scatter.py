"""Compare two per-object measurements with a linked scatter plot."""

SOURCE = "detections"
X_COLUMN = ""   # Empty uses the first ROI mean-intensity column.
Y_COLUMN = ""   # Empty uses the second ROI mean-intensity column.

import csv
import json
import math
from pathlib import Path
import sys

import matplotlib.pyplot as plt


def finite(cell):
    try:
        value = float(cell)
        return value if math.isfinite(value) else None
    except (ValueError, TypeError):
        return None


def main(request_file):
    root = request_file.parent
    request = json.loads(request_file.read_text(encoding="utf-8"))
    binding = request["sources"].get(SOURCE)
    if binding is None:
        raise ValueError(f"Select {SOURCE!r} as the input source.")
    with (root / binding["path"]).open(encoding=binding["encoding"], newline="") as stream:
        reader = csv.DictReader(stream, delimiter=binding["delimiter"])
        header = reader.fieldnames or []
        mean = [column for column in header if column.endswith(": Mean")]
        x_name = X_COLUMN or (mean[0] if mean else "")
        y_name = Y_COLUMN or (mean[1] if len(mean) > 1 else "")
        if not x_name or not y_name or x_name == y_name or x_name not in header or y_name not in header:
            raise ValueError("Set X_COLUMN and Y_COLUMN to two different measurement names.")
        points = []
        for index, row in enumerate(reader, start=1):
            x = finite(row[x_name])
            y = finite(row[y_name])
            if x is not None and y is not None:
                points.append((row.get("Object ID") or str(index), x, y))
    print(f"{len(points)} objects have both measurements")
    output = root / "output"
    with (output / "points.csv").open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["Object ID", x_name, y_name])
        writer.writerows(points)

    figure, axes = plt.subplots(figsize=(6, 5), layout="constrained")
    axes.scatter([x for _, x, _ in points], [y for _, _, y in points], s=12, alpha=0.6, color="#237f6a")
    axes.set(xlabel=x_name, ylabel=y_name, title="Two-channel scatter")
    figure.savefig(output / "scatter.png", dpi=160)
    figure.savefig(output / "scatter.svg")
    plt.close(figure)
    link = {"source": SOURCE, "object_id_column": "Object ID"} if SOURCE in ("annotations", "detections") else {}
    items = [
        {"kind": "table", "path": "points.csv", "title": "Scatter data", **link},
        {"kind": "plot", "path": "scatter.png", "title": "Two-channel scatter",
         "scatter": {"path": "points.csv", "x_column": x_name, "y_column": y_name, **link}},
    ]
    (output / "results.json").write_text(json.dumps({"version": 1, "items": items}), encoding="utf-8")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
