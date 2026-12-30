"""Check the binary capture contract independently of the game and graphics driver."""

from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

from instance_report import COLUMNS, read_rows, summarize


class InstanceReportTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.data = self.folder / "instances.bin"
        (self.folder / "instances.names").write_text(COLUMNS + " spare", encoding="utf-8")

    def capture(self, missing_tick=None, lost=False, version=1, wrong_route=False, duplicate=False):
        if version != 1:
            (self.folder / "instances.version").write_text(str(version), encoding="utf-8")
        record = struct.Struct(">12q")
        with self.data.open("wb") as output:
            for tick in range(1, {1: 790, 2: 910, 3: 1170}[version]):
                active = 0 if tick < 100 else 100_000
                if version == 3 and (930 <= tick < 970 or 1025 <= tick < 1065):
                    active -= 100
                direct = active if tick < {1: 710, 2: 845, 3: 1100}[version] else 0
                if version == 3 and (845 <= tick < 891 or 1000 <= tick < 1025):
                    direct -= 100
                if wrong_route and tick == 801:
                    direct = 0
                submitted = 0 if 450 <= tick < 480 else active
                if duplicate and tick == 845:
                    submitted += 100
                if lost and tick == 756:
                    submitted = 16_384
                if tick != missing_tick:
                    output.write(record.pack(tick, -1, 40_000_000, 4, active, direct, 0, 0, 1_000_000, 100, 0, 0))
                output.write(record.pack(tick, tick - 1, 50_000_000, 6, active, direct, submitted, 1, 0, 0, 2_000_000, 0))

    def test_counts_and_timing_use_distinct_rows(self):
        self.capture()
        result = {row["phase"]: row for row in summarize(read_rows(self.folder), True)}
        self.assertEqual("0", result["behind"]["submitted"])
        self.assertEqual("100000", result["return"]["direct"])
        self.assertEqual("100000", result["override"]["direct"])
        self.assertEqual("100000", result["reset"]["direct"])
        self.assertEqual("100000", result["recolor"]["direct"])
        self.assertEqual("0", result["bridged"]["direct"])
        self.assertEqual(20, result["motion"]["fps"])
        self.assertEqual(20, result["motion"]["client_ticks_s"])
        self.assertEqual(50, result["motion"]["p99_ms"])
        self.assertEqual(6, result["motion"]["bytes_per_frame"])
        self.assertEqual(1, result["motion"]["core_ms_per_tick"])
        self.assertEqual(2, result["motion"]["pack_ms_per_frame"])

    def test_partial_submission_after_handoff_is_detected(self):
        self.capture(lost=True)
        with self.assertRaisesRegex(ValueError, "bridged frame"):
            list(summarize(read_rows(self.folder), True))
        self.assertEqual("16384-100000", list(summarize(read_rows(self.folder), False))[-1]["submitted"])

    def test_dynamic_appearance_retains_direct_and_real_handoff_still_checked(self):
        self.capture(version=2)
        result = {row["phase"]: row for row in summarize(read_rows(self.folder), True)}
        self.assertEqual("100000", result["identity"]["direct"])
        self.assertEqual("100000", result["dynamic"]["direct"])
        self.assertEqual("0", result["bridged"]["direct"])
        self.capture(version=2, wrong_route=True)
        with self.assertRaisesRegex(ValueError, "dynamic frame"):
            list(summarize(read_rows(self.folder), True))
        self.capture(version=2, lost=True)
        with self.assertRaisesRegex(ValueError, "identity frame"):
            list(summarize(read_rows(self.folder), True))

    def test_mixed_ownership_and_deletions_have_exact_counts(self):
        self.capture(version=3)
        result = {row["phase"]: row for row in summarize(read_rows(self.folder), True)}
        for phase in ("mixed", "mixed_again"):
            self.assertEqual("99900", result[phase]["direct"])
            self.assertEqual("100000", result[phase]["submitted"])
        self.assertEqual("100000", result["rejoined"]["direct"])
        for phase in ("delete_direct", "delete_mixed"):
            for field in ("active", "direct", "submitted"):
                self.assertEqual("99900", result[phase][field])
        self.assertEqual("0", result["bridged"]["direct"])
        self.capture(version=3, duplicate=True)
        with self.assertRaisesRegex(ValueError, "mixed frame"):
            list(summarize(read_rows(self.folder), True))

    def test_reject_missing_ticks_and_partial_records(self):
        self.capture(missing_tick=223)
        with self.assertRaisesRegex(ValueError, "tick number"):
            list(read_rows(self.folder))
        self.capture()
        with self.data.open("ab") as output:
            output.write(b"\0")
        with self.assertRaisesRegex(ValueError, "Truncated"):
            list(read_rows(self.folder))


if __name__ == "__main__":
    unittest.main()
