"""Shared file I/O for the built-in CI Analysis reports. No user-authored code."""
import json
import re
import shutil
import sys
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

INK = "#143b40"
TEAL = "#10786a"
ORANGE = "#c35829"
BLUE = "#386ea6"
PLUM = "#904b7e"
PALETTE = (TEAL, ORANGE, BLUE, PLUM, "#8d8235", "#237e9b", "#633a90")
plt.rcParams.update({
    "svg.fonttype": "none", "font.size": 10, "axes.spines.right": False,
    "axes.spines.top": False, "axes.titleweight": "bold", "axes.titlelocation": "left",
    "axes.titlepad": 10, "text.color": INK, "axes.labelcolor": INK,
    "axes.edgecolor": "#9db4b1", "text.parse_math": False,
})


class Report:
    def __init__(self, path):
        self.root = path.parent
        self.out = self.root / "output"
        self.request = json.loads(path.read_text(encoding="utf-8-sig"))
        self.opts = self.request["report_settings"]
        self.items = []

    def data(self, name):
        ref = self.request["sources"][name]
        return pd.read_csv(self.root / ref["path"], encoding=ref["encoding"],
                           sep=ref["delimiter"], low_memory=False, keep_default_na=False,
                           dtype={k: "str" for k in ("Plate", "Well", "Field", "Image", "Project Entry ID")})

    def table(self, frame, key, title):
        file = key + ".csv"
        frame.to_csv(self.out / file, index=False, float_format="%.12g")
        self.items.append(dict(kind="table", path=file, title=title))

    def plot(self, fig, key, title):
        for suffix in ("png", "svg"):
            fig.savefig(self.out / f"{key}.{suffix}", dpi=148, bbox_inches="tight", facecolor="white")
        plt.close(fig)
        self.items.append(dict(kind="plot", path=key + ".png", svg=key + ".svg", title=title))

    def movie(self, name, key, title):
        file = key + ".gif"
        shutil.copyfile(self.root / name, self.out / file)
        self.items.append(dict(kind="movie", path=file, title=title))

    def finish(self):
        if not self.items:
            raise ValueError("No report items. Check the input and settings.")
        if len(self.items) > 64:
            raise ValueError("The report exceeds 64 items. Reduce the number of plots or movies.")
        (self.out / "results.json").write_text(json.dumps(dict(version=1, items=self.items)), encoding="utf-8")


def numbers(frame, columns):
    for col in columns:
        if col not in frame:
            raise ValueError(f"Missing column '{col}'. Check the connected measurements or Results.")
        frame[col] = pd.to_numeric(frame[col], errors="coerce").replace([np.inf, -np.inf], np.nan)


def collect(parts):
    return pd.concat(parts, axis=0, ignore_index=True, sort=False)
