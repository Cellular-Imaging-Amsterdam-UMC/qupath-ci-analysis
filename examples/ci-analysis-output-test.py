"""Exercise text, tables, plots, PNG images, and native QuPath overlays."""

MAX_OVERLAY_OBJECTS = 12

import csv
import json
from pathlib import Path
import sys

import matplotlib.pyplot as plt
import numpy as np


def main(request_file):
    root = request_file.parent
    request = json.loads(request_file.read_text(encoding="utf-8"))
    output = root / "output"
    name = next(iter(request["sources"]))
    binding = request["sources"][name]
    with (root / binding["path"]).open(encoding=binding["encoding"], newline="") as stream:
        source = csv.DictReader(stream, delimiter=binding["delimiter"])
        header = source.fieldnames or []
        first_rows = [row for _, row in zip(range(MAX_OVERLAY_OBJECTS), source)]
    print(f"CI Analysis output test: {name}, {len(header)} columns, {len(first_rows)} preview rows.")

    columns = [field for field in ("Object ID", "Name", "Classification") if field in header]
    columns += [field for field in header if field.endswith(": Mean")][:2]
    columns = columns or header[:5]
    with (output / "preview.csv").open("w", encoding="utf-8", newline="") as stream:
        table = csv.DictWriter(stream, fieldnames=columns, extrasaction="ignore")
        table.writeheader()
        table.writerows(first_rows)

    figure, axes = plt.subplots(figsize=(5, 3), layout="constrained")
    axes.bar(["Preview rows", "Input columns"], [len(first_rows), len(header)], color=["#237f6a", "#54ba9b"])
    axes.set(title="CI Analysis output test", ylabel="Count")
    figure.savefig(output / "summary.png", dpi=140)
    figure.savefig(output / "summary.svg")
    plt.close(figure)

    mask = np.zeros((128, 128, 3), dtype=np.uint8)
    mask[20:80, 22:72] = (35, 127, 106)
    mask[50:108, 61:106] = (84, 186, 155)
    plt.imsave(output / "generated.png", mask)

    table_spec = {"kind": "table", "path": "preview.csv", "title": "Measurement preview"}
    if name in ("annotations", "detections") and "Object ID" in columns:
        table_spec.update(source=name, object_id_column="Object ID")
    items = [
        table_spec,
        {"kind": "plot", "path": "summary.png", "title": "Input summary"},
        {"kind": "image", "path": "generated.png", "title": "Python-generated image"},
    ]
    if "image" in request and name in ("annotations", "detections"):
        overlays = [{"source": name, "object_id": row["Object ID"], "mode": "outline", "color": "#41D69A"}
                    for row in first_rows if row.get("Object ID")]
        items.append({"kind": "qupath_image", "title": "QuPath image with object overlays", "overlays": overlays})

    (output / "results.json").write_text(
        json.dumps({"version": 1, "items": items}, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
