"""Exercise the region recording reader without a Minecraft installation."""

from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

from region_report import read_rows, summarize


class RegionReportTest(unittest.TestCase):
    def setUp(self):
        parent = TemporaryDirectory()
        self.addCleanup(parent.cleanup)
        self.folder = Path(parent.name)
        self.data = self.folder / "regions.bin"
        self.fields = ("trial round count moving mode age frame ns bytes tickBytes workerBytes workers "
                       "alive direct actionNs candidates hits unresolved instance_count instance_draws "
                       "core_tick bridge_sync")
        (self.folder / "regions.names").write_text(self.fields + " extra", encoding="utf-8")

    def capture(self):
        shapes = [(1000, 0, 6)] + [(count, moving, mode) for count in (0, 100000, 200000)
                                    for moving in (0, 1) for mode in (0, 1)]
        frame = 0
        pack = struct.Struct(">" + "q" * (1 + len(self.fields.split())))
        with self.data.open("wb") as out:
            for trial, (count, moving, mode) in enumerate(shapes):
                direct = 0 if mode == 6 else count
                for age in (0, 1):
                    for step in (frame, frame + 1, -1):
                        out.write(pack.pack(trial, 0, count, moving, mode, age, step, 2000000, 320,
                                            1920, 16 if moving else -100, 3, count, direct,
                                            int(mode == 1 and age == 0), 0, 0, 0, direct, 13, 410000, 220000, 0))
                    frame += 2
        return list(read_rows(self.folder))

    def test_zero_standard_and_direct_counts(self):
        result = list(summarize(self.capture(), check=True))
        self.assertEqual(len(result), 13)
        self.assertEqual(result[0]["worker_bytes_tick"], 0)
        self.assertEqual(result[-1]["worker_bytes_tick"], 16)
        self.assertEqual(result[-1]["frame_p95_ms"], 2.0)
        self.assertEqual(result[-1]["core_p50_ms"], 0.41)

    def test_an_empty_repetition_cannot_hide_in_a_pooled_summary(self):
        first = self.capture()
        second = [r._replace(round=1, trial=r.trial + 13) for r in first]
        no_frames = [r for r in second if r.trial != 16 or r.frame < 0]
        with self.assertRaisesRegex(ValueError, "too few frames"):
            list(summarize(first + no_frames, check=True))
        no_hits = [r._replace(mode=2) if r.trial == 19 else r for r in second]
        with self.assertRaisesRegex(ValueError, "never hit"):
            list(summarize(first + no_hits, check=True))

    def test_partial_windows_and_lost_frames(self):
        rows = self.capture()
        for bad in (rows[:-1], rows[:-6], rows + [rows[0]._replace(trial=1)]):
            with self.assertRaises(ValueError):
                list(summarize(bad, check=True))
        self.data.write_bytes(self.data.read_bytes()[:-1])
        with self.assertRaisesRegex(ValueError, "Truncated"):
            list(read_rows(self.folder))

    def test_missing_or_inconsistent_counters(self):
        rows = self.capture()
        for change in (dict(mode=-1), dict(instance_count=0), dict(direct=0), dict(alive=1),
                       dict(unresolved=1), dict(workerBytes=-2)):
            with self.assertRaises(ValueError, msg=change):
                bad = [*rows[:-2], rows[-2]._replace(**change), rows[-1]]
                list(summarize(bad, check=True))


if __name__ == "__main__":
    unittest.main()
