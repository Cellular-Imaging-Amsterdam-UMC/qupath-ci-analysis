"""Independent-replicate weighting, missing metadata and time series tests."""
from pathlib import Path
import tempfile
import runpy
import csv
import unittest

charts = runpy.run_path(str(Path(__file__).resolve().parents[1] /
        "src/main/resources/qupath/ext/cianalysis/interactive-charts.py"))


def point(image, sample, well, value):
    return {"Image": str(image), "Image index": str(image), "Condition": "Test",
            "Biological replicate": sample, "Technical replicate": well, "X": str(value),
            "Object ID": "1" if value is not None else ""}


class SuperPlotTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def report(self, rows, unit):
        results = charts["superplot"](rows, dict(unit=unit, x="Area", axis="LINEAR"), self.root, "plot")
        self.assertTrue((self.root / results[0]["svg"]).is_file())
        with (self.root / results[1]["path"]).open(encoding="utf-8") as f:
            return list(csv.DictReader(f))

    def test_equal_weight_at_each_level(self):
        # A1 = mean(0, 4) = 2, A2 = 8. Replicate A = 5, B = 15.
        rows = [point(1,"A","1",0)]*100 + [point(2,"A","1",4),point(3,"A","2",8),point(4,"B","1",15)]
        result = self.report(rows, "OBJECT")
        self.assertEqual(float(result[-1]["Condition mean"]),10)
        self.assertEqual(result[-1]["N contributing units"],"2")

    def test_zero_field_and_plate_local_well(self):
        rows = [point(1,"A","1",None)] + [point(2,"B","1",1)]*6
        self.assertEqual(float(self.report(rows, "IMAGE_COUNT")[-1]["Condition mean"]),3)

    def test_no_invented_replication(self):
        with self.assertRaisesRegex(ValueError,"incomplete"):
            self.report([point(1,"","well",1)],"OBJECT")

    def test_nonuniform_clock(self):
        rows=[]
        for i,t in enumerate((0,1,3)):
            for v in (None,i):
                rows.append(dict(point(1,"A","a",v), Frame=str(i+1),Minutes=str(t)))
        with self.assertRaisesRegex(ValueError,"equally spaced"):
            charts["autocorrelation"](rows,dict(x="X"),self.root,"acf")


if __name__=="__main__":
    unittest.main()