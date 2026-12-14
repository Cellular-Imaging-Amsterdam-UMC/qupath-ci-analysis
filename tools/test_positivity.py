"""Run in the CI Analysis Python environment."""
from pathlib import Path
import tempfile
import runpy
import csv
import unittest

plots = runpy.run_path(str(Path(__file__).resolve().parents[1] /
        "src/main/resources/qupath/ext/cianalysis/interactive-charts.py"))


class PositivityTest(unittest.TestCase):
    def test_pool_and_keep_plates_separate(self):
        rows = [{"Image index": str(i), "Image group": "A", "Plate": p, "Well": "B03", "X": str(x)}
                for i, p, x in [(1,"one",1), (2,"one",0), (2,"one",0), (2,"one",0), (3,"two",1)]]
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            config = dict(plot="PLATE_POSITIVE", title="", x="Test: Positive", group="IMAGE_GROUP")
            items = plots["positivity"](rows, config, out, "plate")
            self.assertEqual(len(items), 4)
            for i, pct in [(1,25.),(2,100.)]:
                with (out / f"plate-{i:02d}.csv").open() as f:
                    data = next(csv.DictReader(f))
                    self.assertEqual(float(data["Percent"]), pct)
                    self.assertEqual(data["Well"],"B03")
            config["plot"] = "POSITIVE"
            plots["positivity"](rows, config, out, "groups")
            with (out/"groups.csv").open() as f:
                self.assertEqual(float(next(csv.DictReader(f))["Percent"]),40.)
            config["plot"] = "PLATE_POSITIVE"
            with self.assertRaises(ValueError):
                plots["positivity"]([dict(rows[0], Well="")], config, out, "invalid")


if __name__ == "__main__":
    unittest.main()
