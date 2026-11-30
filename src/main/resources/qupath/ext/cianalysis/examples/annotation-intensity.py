"""Plot mean intensity for each annotation."""

# Leave empty to use the ROI mean-intensity columns.
MEASUREMENT_COLUMNS = ()

import csv
import json
import math
from pathlib import Path
import re
import sys

import matplotlib.pyplot as plt


def main(request_file):
    root = request_file.parent
    request = json.loads(request_file.read_text(encoding="utf-8"))
    binding = request["sources"].get("annotations")
    if binding is None:
        raise ValueError("Select Annotations under Current Image.")
    with (root / binding["path"]).open(encoding=binding["encoding"], newline="") as stream:
        reader = csv.DictReader(stream, delimiter=binding["delimiter"])
        names = reader.fieldnames or []
        columns = tuple(MEASUREMENT_COLUMNS) or tuple(
            name for name in names if re.fullmatch(r"ROI:.*: Mean", name)
        )
        if not columns or any(name not in names for name in columns):
            raise ValueError("Choose existing ROI mean-intensity columns in MEASUREMENT_COLUMNS.")
        annotations = list(reader)
    output = root / "output"
    with (output / "annotations.csv").open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["Annotation", "Object ID", "Name", *columns])
        for index, row in enumerate(annotations, 1):
            writer.writerow([index, row["Object ID"], row.get("Name", ""), *(row[name] for name in columns)])

    figure, axes = plt.subplots(figsize=(8, 4.5), layout="constrained")
    for column in columns:
        populated = [(index, value) for index, row in enumerate(annotations, 1)
                     if row[column] and math.isfinite(value := float(row[column]))]
        label = column.removeprefix("ROI: ").removesuffix(": Mean")
        axes.scatter([x for x, _ in populated], [y for _, y in populated], s=22, label=label)
        print(f"{label}: {len(populated)} of {len(annotations)} annotations with values")
    axes.set(xlabel="Annotation number", ylabel="Mean intensity", title="Mean intensity by annotation")
    axes.legend()
    figure.savefig(output / "annotation-intensity.png", dpi=160)
    figure.savefig(output / "annotation-intensity.svg")
    plt.close(figure)
    (output / "results.json").write_text(json.dumps({"version": 1, "items": [
        {"kind": "table", "path": "annotations.csv", "title": "Annotation measurements",
         "source": "annotations", "object_id_column": "Object ID"},
        {"kind": "plot", "path": "annotation-intensity.png", "title": "Mean intensity by annotation"},
    ]}), encoding="utf-8")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
