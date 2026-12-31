"""Signature changes that must stay visible in the audit report."""

import unittest
from compare import ABSTRACT, FINAL, PUBLIC, STATIC, SYNTHETIC, incompatibility, public_candidate


def row(owner="p/Api", name="f", access=PUBLIC, owner_vis="PUBLIC", member_vis="-"):
    return ["sample", "test.jar", "Api.kt", owner, "method", name, "()V",
            str(access), owner_vis, member_vis]


class AuditComparisonTest(unittest.TestCase):
    def test_kotlin_bridges_and_default_arguments_stay_visible(self):
        for name in ("component1", "copy$default", "<init>", "get", "extension$default"):
            self.assertTrue(public_candidate(row(name=name, access=PUBLIC | SYNTHETIC), {}))
        self.assertFalse(public_candidate(row(name="access$getHelper", access=PUBLIC | SYNTHETIC), {}))
        self.assertFalse(public_candidate(row(member_vis="INTERNAL"), {}))

    def test_enclosing_classes_affect_visibility(self):
        nested = row(owner="p/Api$Child$Nested")
        classes = {("p/Api", "class", "-", "-"): row(owner_vis="INTERNAL")}
        self.assertFalse(public_candidate(nested, classes))
        self.assertTrue(public_candidate(nested, {}))

    def test_removed_and_illegal_modifiers(self):
        self.assertEqual(incompatibility(row(), None), "removed")
        self.assertEqual(incompatibility(row(), row(access=4)), "protected")
        for bit, name in [(FINAL, "final"), (STATIC, "static"), (ABSTRACT, "abstract")]:
            self.assertEqual(incompatibility(row(), row(access=PUBLIC | bit)), name)
        self.assertFalse(incompatibility(row(access=PUBLIC | FINAL), row()))


if __name__ == "__main__":
    unittest.main()
