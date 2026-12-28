"""Run with python tools/test_workflow_reports.py using the CI Analysis Python runtime."""
import json
from pathlib import Path
import tempfile
import unittest

import numpy as np
import pandas as pd


def load(name):
    folder = Path(__file__).resolve().parents[1] / "src/main/resources/qupath/ext/cianalysis"
    namespace = {"__name__": "reports"}
    for resource in ("workflow-report", name + "-analysis"):
        path = folder / (resource + ".py")
        exec(compile(path.read_text(encoding="utf-8"), str(path), "exec"), namespace)
    return namespace


plate = load("plate")
track = load("track")


def objects(data):
    rows = []
    for well, field, values in data:
        for index, value in enumerate(values or [None]):
            rows.append(dict(Plate="Demo", Well=well, Field=field, Image=well + "/" + field,
                             Object=int(bool(values)), Treatment="Control", Value=value,
                             Marker=index, Area=5, Assigned=value,
                             **{"Nuclear marker": index * 2, "Cytoplasmic marker": index + 2}))
    return pd.DataFrame(rows)


def positions(elapsed=True):
    counts = pd.DataFrame({"Frame": [1, 2, 3, 4], "Objects": [1, 0, 1, 2],
                           "Time s": [0, 60, 120, 150] if elapsed else [""] * 4})
    df = pd.DataFrame({"Frame": [1, 3, 4, 4], "Time s": [0, 120, 150, 150] if elapsed else [""] * 4,
                       "X um": [0, 3, 3, 0], "Y um": [0, 4, 6, 9], "Track ID": [1, 1, 2, 3],
                       "Parent ID": [0, 0, 1, 1], "Speed um per min": [None, 2.5, None, None],
                       "Speed um per frame": [None, 2.5, None, None], "Direction deg": [None] * 4})
    return df, counts


class PlateTest(unittest.TestCase):
    def test_pool_missing_and_empty_fields(self):
        data = objects([("b2", "0", [1]), ("B02", "1", [0, 0, 0, np.nan]), ("B02", "2", [])])
        wells, fields, *_ = plate["summarize_plate"](data, {"measurement": "Positive"})
        self.assertEqual(len(fields), 3)
        w = wells.loc["B02"]
        self.assertEqual((w["Objects"], w["Measured"], w["Positive"], w["Response"]), (5, 4, 1, 25))
        self.assertEqual(w["Field count"], 3)
        self.assertTrue(np.isnan(w["Response Z"]))
        self.assertTrue(np.isnan(fields.loc[fields.Field == "2", "Response"].iloc[0]))

    def test_control_statistics_and_low_count(self):
        data = objects([(name, "1", [v, v] if name != "A05" else [v])
                        for name, v in zip(["A01", "A02", "A03", "A04", "A05"], [1, 3, 11, 13, 30])])
        cfg = {"statistic": "MEAN", "controls": "A1, A02", "positiveControls": "A03 A04",
               "minimum": 2, "measurement": "Intensity", "marker": "Reporter"}
        wells, _, qc, *_ = plate["summarize_plate"](data, cfg)
        self.assertAlmostEqual(qc.loc[0, "Z prime"], 1 - 6 * np.sqrt(2) / 10)
        self.assertAlmostEqual(wells.loc["A05", "Response Z"], 28 / np.sqrt(2))
        self.assertAlmostEqual(wells.loc["A05", "Control range %"], 280)
        self.assertFalse(wells["Review"].any())
        self.assertEqual(wells.loc["A05", "QC"], "Low count")
        cfg.update(normalization="ROBUST", minimum=1)
        w = plate["summarize_plate"](data, cfg)[0]
        self.assertAlmostEqual(w.loc["A05", "Response Z"], 28 / 1.4826)
        self.assertTrue(w.loc["A05", "Review"])

    def test_count_no_measurement_controls_and_null_z(self):
        data = objects([("A1", "f", []), ("A2", "f", []), ("A3", "f", [None, None])])
        cfg = {"statistic": "COUNT", "controls": "A1 A2"}
        wells, _, qc, *_ = plate["summarize_plate"](data, cfg)
        self.assertEqual(wells.loc["A03", "Response"], 2)
        self.assertTrue(np.isnan(qc.loc[0, "Z prime"]))
        self.assertTrue(wells["Response Z"].isna().all())
        with self.assertRaisesRegex(ValueError, "absent"):
            plate["summarize_plate"](data, dict(cfg, controls="A04"))
        with self.assertRaisesRegex(ValueError, "both"):
            plate["summarize_plate"](data, dict(cfg, positiveControls="A01"))

    def test_replicates_and_vector_output(self):
        data = objects([("AA1", "f1", [1, 2, 3]), ("AA2", "f2", [2, 0, 0])])
        second = data.copy()
        second.Plate = "Demo 2"
        second.Value = 0
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            out = folder / "output"
            out.mkdir()
            pd.concat([data, second]).to_csv(folder / "objects.csv", index=False)
            req = {"sources": {"objects": {"path": "objects.csv", "delimiter": ",", "encoding": "utf-8"}},
                   "report_settings": {"threshold": 2, "measurement": "Signal"}}
            path = folder / "request.json"
            path.write_text(json.dumps(req), encoding="utf-8")
            report = plate["Report"](path)
            plate["run_plate"](report)
            report.finish()
            wells = pd.read_csv(out / "wells.csv")
            self.assertEqual(len(wells), 4)
            self.assertEqual(wells.Positive.sum(), 3)
            self.assertEqual(len(list(out.glob("*.svg"))), 4)
            self.assertEqual(len(list(out.glob("*.png"))), 4)


class TrackTest(unittest.TestCase):
    def test_clock_gaps_and_lineages(self):
        tracks, counts = positions()
        result = track["motion"](tracks, counts, {})
        table = result["tracks"].set_index("Track ID")
        self.assertEqual(table.loc[1, "Duration min"], 2)
        self.assertEqual(table.loc[1, "Net displacement um"], 5)
        self.assertEqual(table.loc[1, "Mean speed um per min"], 2.5)
        self.assertAlmostEqual(table.loc[1, "Net direction deg"], -53.130102354, places=6)
        self.assertEqual(table.loc[1, "Retained children"], 2)
        self.assertEqual(result["counts"]["Division parents"].sum(), 1)
        self.assertEqual(result["observations"].Segment.tolist(), [0, 1, 0, 0])
        self.assertTrue(np.isnan(table.loc[2, "Straightness"]))
        self.assertTrue((result["quality"].Review == "Gap").any())
        self.assertFalse((result["quality"].Review == "Early end").any())

    def test_uncalibrated_counts_preserved(self):
        tracks, counts = positions(False)
        result = track["motion"](tracks, counts, {"minFrames": 2})
        self.assertEqual(result["axis"], "Frame")
        self.assertEqual(result["speed"], "Speed um per frame")
        self.assertEqual(result["counts"]["Objects"].tolist(), [1, 0, 1, 2])
        self.assertEqual(result["counts"]["Retained objects"].tolist(), [1, 0, 1, 0])
        self.assertEqual(len(result["tracks"]), 1)

    def test_invalid_correspondence(self):
        tracks, counts = positions()
        bad = counts.copy()
        bad.loc[0, "Objects"] = 2
        with self.assertRaisesRegex(ValueError, "counts"):
            track["motion"](tracks, bad, {})
        with self.assertRaisesRegex(ValueError, "timestamps"):
            track["motion"](tracks.assign(**{"Time s": 0}), counts, {})
        shape = tracks[["Frame", "Track ID"]].assign(Circularity=.6)
        with self.assertRaisesRegex(ValueError, "match"):
            track["motion"](tracks, counts, {}, shape=shape.iloc[1:].copy())
        area = pd.DataFrame({"t": [1, 2, 3, 4], "confluence_pct": [10, 0, 10, 20]})
        result = track["motion"](tracks, counts, {}, shape=shape, coverage=area)
        self.assertAlmostEqual(result["association"]["Pearson r"].iloc[0], 1)
        self.assertTrue(np.allclose(result["tracks"]["Median Circularity"], .6))


if __name__ == "__main__":
    unittest.main()
