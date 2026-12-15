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


    def test_threshold_by_image_and_scaling(self):
        rows = [dict({col: "" for col in plots["OBJECT_COLUMNS"]},
                     **{"Image index": str(i), "Image": str(i), "Image group":"A", "X":str(x), "Object ID":str(j)})
                for j,(i,x) in enumerate([(1,2),(2,0),(2,1),(2,2)])]
        with tempfile.TemporaryDirectory() as tmp:
            out=Path(tmp)
            cfg=dict(plot="POSITIVE",x="Count",y="",title="Example",group="IMAGE_GROUP",
                     threshold=2,comparison="GE",axis="FRACTION",unit="IMAGE_POSITIVE")
            def table():
                with (out/"p.csv").open(encoding="utf-8") as f:
                    return list(csv.reader(f))[1:]
            plots["positivity"](rows,cfg,out,"p")
            self.assertEqual(float(table()[0][-1]),.5)
            for kind in ("BOX","VIOLIN"):
                plots["regular"](rows,dict(cfg,plot=kind,axis="PERCENT"),out,"p")
                self.assertEqual(len(table()),2)
                self.assertEqual(float(table()[0][-1]),100)
                self.assertAlmostEqual(float(table()[1][-1]),100/3)
            plots["regular"](rows,dict(cfg,plot="HISTOGRAM",bins=5),out,"p")
            self.assertAlmostEqual(sum(float(r[-1]) for r in table()),1)
            plots["regular"](rows,dict(cfg,plot="BOX",axis="LOG",unit="IMAGE_COUNT"),out,"p")
            self.assertEqual([float(r[-1]) for r in table()],[1,3])
            with self.assertRaisesRegex(ValueError,"zero or negative"):
                plots["regular"](rows,dict(cfg,plot="BOX",axis="LOG",unit="OBJECT"),out,"p")


if __name__ == "__main__":
    unittest.main()
