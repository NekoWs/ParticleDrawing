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

    def capture(self, missing_tick=None, lost=False, version=1, wrong_route=False, duplicate=False, backend=None):
        if version != 1:
            (self.folder / "instances.version").write_text(str(version), encoding="utf-8")
        extra = " instance_texel_draws instance_texel_bytes" if backend else " spare"
        (self.folder / "instances.names").write_text(COLUMNS + extra, encoding="utf-8")
        record = struct.Struct(">13q" if backend else ">12q")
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
                    output.write(record.pack(tick, -1, 40_000_000, 4, active, direct, 0, 0, 1_000_000, 100, 0,
                                             *([0, 0] if backend else [0])))
                texel = int(backend == "texel" and submitted > 0)
                draws = int(submitted > 0) + int(0 < direct < submitted)
                size = (direct * 64 if direct else submitted * 128) if texel and tick > 245 else 0
                output.write(record.pack(tick, tick - 1, 50_000_000, 6, active, direct, submitted, draws, 0, 0,
                                         2_000_000, *([texel, size] if backend else [0])))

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
        self.assertEqual("unknown", result["motion"]["instance_backend"])
        self.assertIsNone(result["motion"]["texel_bytes_total"])
        with self.assertRaisesRegex(ValueError, "instance_texel_bytes"):
            list(summarize(read_rows(self.folder), True, check_uploads=True))

    def test_uploads_exclude_culled_frames_and_distinguish_mixed_and_reused_pages(self):
        self.capture(version=3, backend="texel")
        rows = list(read_rows(self.folder))
        phases = {r["phase"]: r for r in summarize(rows, False, backend="texel")}
        self.assertEqual("mixed", phases["mixed"]["instance_backend"])
        self.assertEqual("none", phases["behind"]["instance_backend"])
        self.assertEqual(0, phases["behind"]["texel_reuse_frames"])
        self.assertEqual(75, phases["static"]["texel_reuse_frames"])
        self.assertEqual(45 * 6_400_000, phases["motion"]["texel_bytes_total"])
        self.assertEqual(12_800_000, phases["bridged"]["texel_bytes_peak"])
        for tick, change in ((172, dict(instance_texel_bytes=6_400_000)), (315, dict(instance_texel_bytes=64)),
                             (321, dict(instance_texel_draws=2)), (463, dict(instance_texel_bytes=64))):
            bad = [r._replace(**change) if r.tick == tick and r.frame >= 0 else r for r in rows]
            with self.assertRaisesRegex(ValueError, f"frame {tick - 1}"):
                list(summarize(bad, False, check_uploads=True))

    def test_ubo_is_not_texel_reuse(self):
        self.capture(backend="ubo")
        rows = list(read_rows(self.folder))
        phase = list(summarize(rows, True, backend="ubo"))[1]
        self.assertEqual("ubo", phase["instance_backend"])
        self.assertEqual(0, phase["texel_reuse_frames"])
        with self.assertRaisesRegex(ValueError, "expected texel"):
            list(summarize(rows, True, backend="texel"))

    def test_old_texel_draws_do_not_imply_zero_traffic(self):
        self.capture(backend="texel")
        (self.folder / "instances.names").write_text(COLUMNS + " instance_texel_draws spare", encoding="utf-8")
        rows = list(read_rows(self.folder))
        phase = list(summarize(rows, True))[1]
        self.assertEqual("texel", phase["instance_backend"])
        self.assertIsNone(phase["texel_reuse_frames"])
        with self.assertRaisesRegex(ValueError, "instance_texel_bytes"):
            list(summarize(rows, True, check_uploads=True))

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
