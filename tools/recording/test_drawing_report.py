"""The comparison accepts only one complete, successful drawing benchmark per log."""

from contextlib import redirect_stdout
import io
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from drawing_report import compare, main, read_run


class DrawingReportTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.lines = ["[PD-CLIENT-SELFTEST] START (benchmark)", "[PD-CLIENT-BENCH] center=(0, 0, 0) warmup=150"]
        for phase, count in (("empty", 0), ("ordinary", 1024), ("local-static", 1024),
                             ("local-spin", 1024), ("local-spin-x4", 4096)):
            self.lines.append(f"[INFO] [PD-CLIENT-BENCH] {phase} particles={count} frames=600 "
                              "medianMs=2.0 p95Ms=4.0 bytesPerFrame=200")
        self.lines.append("[PD-CLIENT-SELFTEST] PASS (benchmark)")

    def log(self, lines, name="latest.log"):
        path = self.folder / name
        path.write_text("\n".join(lines), encoding="utf-8")
        return path

    def test_deltas_and_limit(self):
        old = self.log(self.lines, "base.log")
        self.lines[-2] = self.lines[-2].replace("2.0", "1.5").replace("4.0", "5.0").replace("=200", "=220")
        new = self.log(self.lines)
        rows = list(compare(read_run(new), read_run(old), 10))
        self.assertEqual("ordinary", rows[1]["phase"])
        self.assertEqual("local-spin", rows[3]["phase"])
        self.assertEqual(-25, rows[-1]["delta_p50_ms_pct"])
        self.assertEqual(25, rows[-1]["delta_p95_ms_pct"])
        self.assertEqual(10, rows[-1]["delta_bytes_frame_pct"])
        self.assertEqual("p95_ms", rows[-1]["regressions"])
        with patch("sys.argv", ["report", str(new), "--baseline", str(old), "--max-regression-pct", "10"]), \
                redirect_stdout(io.StringIO()) as output, self.assertRaises(SystemExit) as stopped:
            main()
        self.assertEqual(1, stopped.exception.code)
        self.assertIn("local-spin-x4", output.getvalue())

    def test_long_run_requires_matching_warmup_and_sample_window(self):
        long = [line.replace("warmup=150", "warmup=3000").replace("frames=600", "frames=12000") for line in self.lines]
        path = self.log(long)
        with patch("sys.argv", ["report", str(path), "--long-run"]), redirect_stdout(io.StringIO()) as output:
            main()
        self.assertIn("ordinary,1024,12000,", output.getvalue())
        with self.assertRaises(ValueError):
            read_run(path)
        for bad in (self.lines, long[:1] + long[2:], self.lines[:2] + long[2:], long[:2] + self.lines[2:]):
            with self.assertRaises(ValueError):
                read_run(self.log(bad), True)

    def test_incomplete_failed_and_duplicate_logs(self):
        for lines in (self.lines[:-1], self.lines[1:], self.lines[:-2] + self.lines[-1:], self.lines * 2,
                      self.lines + ["[PD-CLIENT-SELFTEST] FAIL (benchmark)"],
                      [line.replace("4096", "1024") for line in self.lines],
                      [line.replace("frames=600", "frames=599") for line in self.lines],
                      [line.replace("4.0", "NaN") for line in self.lines]):
            with self.assertRaises(ValueError):
                read_run(self.log(lines))


if __name__ == "__main__":
    unittest.main()
