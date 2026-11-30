"""Summarize QuPath measurements and highlight selected objects in an image."""

# Settings you can edit
SOURCE = "all"       # all, annotations, detections, or file
MEASUREMENT = ""     # Exact column name. Empty means choose a numeric column.
TOP_ROWS = 40
MAKE_IMAGE = True
OVERLAY_COLOR = "#42F5A8"
CROP = None          # (x, y, width, height) in source pixels, or None for the image overview.

import json
from pathlib import Path
import sys

import matplotlib.pyplot as plt
import pandas as pd


OBJECT_ID = "Object ID"


def choose_measurement(frame):
    if MEASUREMENT:
        if MEASUREMENT not in frame.columns:
            raise ValueError(f"Unknown measurement {MEASUREMENT!r}. Available columns: {list(frame.columns)}")
        return MEASUREMENT
    numeric = frame.select_dtypes("number").columns
    preferred = [name for name in numeric if not name.lower().startswith(("centroid", "roi:", "object id"))]
    return next(iter(preferred or [name for name in numeric if name != OBJECT_ID]), None)


def main(request_path):
    request = json.loads(request_path.read_text(encoding="utf-8"))
    work = request_path.parent
    output = work / "output"
    items = []
    sources = request["sources"]
    if SOURCE != "all":
        if SOURCE not in sources:
            raise ValueError(f"Source {SOURCE!r} is unavailable. Choose from: {list(sources)}")
        sources = {SOURCE: sources[SOURCE]}

    if not 1 <= TOP_ROWS <= 10_000:
        raise ValueError("TOP_ROWS must be between 1 and 10,000.")
    for name, binding in sources.items():
        frame = pd.read_csv(work / binding["path"], sep=binding["delimiter"], encoding=binding["encoding"],
                            dtype={OBJECT_ID: "string"}, keep_default_na=False, na_values=[""])
        measurement = choose_measurement(frame)
        print(f"{name.capitalize()}: {len(frame):,} objects, {len(frame.columns):,} columns")
        chosen = frame.head(TOP_ROWS)
        if measurement is not None:
            numeric = pd.to_numeric(frame[measurement], errors="coerce")
            finite = numeric[numeric.notna() & ~numeric.isin([float("inf"), float("-inf")])]
            if not finite.empty:
                chosen = frame.loc[finite.nlargest(TOP_ROWS).index]
                print(f"  {measurement}: {len(finite):,} finite values, median {finite.median():.5g}")
                figure, axes = plt.subplots(figsize=(6.4, 3.8), layout="constrained")
                axes.hist(finite, bins=24, color="#237f6a", edgecolor="white")
                axes.set(xlabel=measurement, ylabel="Objects", title=name.capitalize())
                plot_path = f"{name}-histogram.png"
                figure.savefig(output / plot_path, dpi=140)
                figure.savefig(output / f"{name}-histogram.svg")
                plt.close(figure)
                items.append({"kind": "plot", "path": plot_path, "title": f"{name.capitalize()} histogram"})
        columns = [column for column in (OBJECT_ID, "Name", "Classification", measurement) if column in chosen]
        table_path = f"{name}-selected.csv"
        (chosen[columns] if columns else chosen).to_csv(output / table_path, index=False)
        table = {"kind": "table", "path": table_path, "title": f"{name.capitalize()} selected rows"}
        if name != "file" and OBJECT_ID in chosen:
            table.update(source=name, object_id_column=OBJECT_ID)
        items.append(table)

        if MAKE_IMAGE and "image" in request and name != "file" and OBJECT_ID in chosen:
            overlays = [{"source": name, "object_id": str(object_id), "mode": "outline", "color": OVERLAY_COLOR}
                        for object_id in chosen[OBJECT_ID].dropna()]
            image = {"kind": "qupath_image", "title": f"{name.capitalize()} overlay", "overlays": overlays}
            if CROP is not None:
                image["region"] = dict(zip(("x", "y", "width", "height"), CROP, strict=True))
            items.append(image)

    (output / "results.json").write_text(
        json.dumps({"version": 1, "items": items}, indent=2), encoding="utf-8"
    )


if __name__ == "__main__":
    main(Path(sys.argv[1]))
