"""Render classified objects with a scale bar and a color legend."""

SOURCE = "annotations"
MAX_OBJECTS = 1000
COLORS = ("#00E3AE", "#FFAE52", "#53B6FF", "#F37DDA", "#FFFF6B", "#C0A0FF")

import csv
import json
from pathlib import Path
import sys


def main(request_file):
    root = request_file.parent
    request = json.loads(request_file.read_text(encoding="utf-8"))
    binding = request["sources"].get(SOURCE)
    if binding is None or "image" not in request or SOURCE not in ("annotations", "detections"):
        raise ValueError("Choose a live annotation or detection source.")
    with (root / binding["path"]).open(encoding=binding["encoding"], newline="") as stream:
        objects = csv.DictReader(stream, delimiter=binding["delimiter"])
        palette = {}
        overlays = []
        for _, row in zip(range(MAX_OBJECTS), objects):
            label = row.get("Classification") or "Unclassified"
            color = palette.setdefault(label, COLORS[len(palette) % len(COLORS)])
            overlays.append({"source": SOURCE, "object_id": row["Object ID"],
                             "mode": "outline", "color": color, "label": label})
    print(f"Prepared overlays for {len(overlays)} objects in {len(palette)} classes")
    image = {"kind": "qupath_image", "title": "Classification overlays", "overlays": overlays,
             "scale_bar": True, "legend": True}
    (root / "output" / "results.json").write_text(json.dumps({"version": 1, "items": [image]}), encoding="utf-8")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
