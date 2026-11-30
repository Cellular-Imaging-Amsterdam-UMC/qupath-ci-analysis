"""Count objects by their QuPath classification."""

SOURCE = "detections"
PLOT_TOP_CLASSES = 30

import csv
from collections import Counter
import json
from pathlib import Path
import sys

import matplotlib.pyplot as plt


def main(request_file):
    root = request_file.parent
    request = json.loads(request_file.read_text(encoding="utf-8"))
    binding = request["sources"].get(SOURCE)
    if binding is None:
        raise ValueError(f"Select the {SOURCE!r} source in CI Analysis.")
    with (root / binding["path"]).open(encoding=binding["encoding"], newline="") as stream:
        table = csv.DictReader(stream, delimiter=binding["delimiter"])
        if "Classification" not in (table.fieldnames or []):
            raise ValueError("The input requires a Classification column.")
        counts = Counter(row["Classification"] or "Unclassified" for row in table)
    rows = counts.most_common()
    print(f"{sum(counts.values())} objects across {len(counts)} classes")
    output = root / "output"
    with (output / "class-counts.csv").open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(["Classification", "Count"])
        writer.writerows(rows)
    selected = rows[:max(1, PLOT_TOP_CLASSES)]
    figure, axes = plt.subplots(figsize=(7, min(15, max(3, 0.3 * len(selected)))), layout="constrained")
    positions = list(range(len(selected)))
    axes.barh(positions, [count for _, count in selected], color="#237f6a")
    axes.set_yticks(positions, labels=[label for label, _ in selected])
    axes.set(xlabel="Objects", title="Counts by classification")
    axes.invert_yaxis()
    figure.savefig(output / "class-counts.png", dpi=160)
    figure.savefig(output / "class-counts.svg")
    plt.close(figure)


if __name__ == "__main__":
    main(Path(sys.argv[1]))
