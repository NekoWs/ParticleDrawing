"""Exercise the offline reference with scanner-format stable rows, without a JVM."""

import csv
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import reference


def row(name, desc, access=1, kind="method", owner="p/Draw", source="Draw.kt", jar="sample.jar"):
    return ["geometry", jar, source, owner, kind, name, desc, access, "PUBLIC", "-"]


class ReferenceTest(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "stable.tsv"

    def write(self, *rows):
        with self.path.open("w", encoding="utf8", newline="") as stream:
            csv.writer(stream, delimiter="\t").writerows(rows)

    def test_descriptor_types_and_errors(self):
        self.assertEqual(reference.descriptor("(BCDFIJSZ[[D[Lp/Draw$Axis;)[Ljava/lang/String;", True),
                         (["byte", "char", "double", "float", "int", "long", "short", "boolean",
                           "double[][]", "p/Draw$Axis[]"], "java/lang/String[]"))
        for desc in ("()", "()VI", "(I", "(V)V", "(Lx)V", "()[V", "I"):
            with self.subTest(desc=desc), self.assertRaises(ValueError):
                reference.descriptor(desc, True)
        with self.assertRaises(ValueError):
            reference.descriptor("V", False)

    def test_group_overloads_and_preserve_public_forwarders(self):
        self.write(row("line", "(ID)V", 25), row("-", "-", 49, "class"),
                   row("<init>", "()V"), row("LIMIT", "I", 25, "field"), row("line", "(I)V", 25),
                   row("component1", "()D"), row("prepare", "()Z", 65), row("copy", "()Lp/Draw;"),
                   row("line$default", "(IILjava/lang/Object;)V", 4105),
                   row("<init>", "(ILkotlin/jvm/internal/DefaultConstructorMarker;)V", 4097),
                   row("bridge", "()Ljava/lang/Object;", 4161), row("helper", "()V", owner="p/Draw$DefaultImpls"),
                   row("value", "()Lp/Draw$Axis;", owner="p/Draw$Companion"))
        with patch.object(reference, "git_sources", return_value=("", {})):
            page = reference.render(*reference.load(self.path))
        self.assertEqual(page.count("<article "), 2)
        self.assertEqual(page.count("<code>"), 8)
        self.assertIn('href="#p.Draw.Companion"', page)
        self.assertIn("2 重载", page)
        self.assertIn("<em>static</em> final int <b>LIMIT</b>", page)
        self.assertIn("<em>static</em> void <b>line</b>(int, double)", page)
        self.assertIn("<b>Draw</b>()", page)
        self.assertIn("Draw.Axis", page)
        for name in ("prepare", "component1", "copy"):
            self.assertIn(f"<b>{name}</b>", page)
        for name in ("$default", "DefaultConstructorMarker", "bridge", "helper", "DefaultImpls"):
            self.assertNotIn(name, page)

    def test_distinguish_core_and_game_coordinates_even_in_compact_mode(self):
        self.write(row("toCore", "(Lnet/minecraft/world/phys/Vec3;)[Lwork/nekow/particledrawing/math/Vec3;"))
        with patch.object(reference, "git_sources", return_value=("", {})):
            page = reference.render(*reference.load(self.path))
        self.assertIn("work.nekow.particledrawing.math.Vec3[] <b>toCore</b>(net.minecraft.world.phys.Vec3)", page)

    def test_sources_use_commit_package_and_file_not_class_name(self):
        tracked = "core/src/main/kotlin/p/Shapes.kt"
        git = ["git@github.com:org/lib.git\n", "abc123\n", tracked + "\0other/q/Shapes.kt\0"]
        with patch.object(subprocess, "check_output", side_effect=git):
            base, files = reference.git_sources()
        self.assertIn("https://github.com/org/lib/blob/abc123/" + tracked,
                      reference.source_link(base, files, "p", "Shapes.kt"))
        self.assertEqual(reference.source_link(base, files, "missing", "Shapes.kt"), "Shapes.kt")
        files["Shapes.kt"].append("overlay/p/Shapes.kt")
        self.assertEqual(reference.source_link(base, files, "p", "Shapes.kt"), "Shapes.kt")
        with patch.object(subprocess, "check_output", side_effect=FileNotFoundError):
            self.assertEqual(reference.git_sources(), ("", {}))

    def test_cli_creates_single_escaped_page(self):
        self.write(row('emit&"', "()V", source="<unsafe>.kt", jar="样本</script>.jar"))
        output = self.path.parent / "docs" / "reference.html"
        subprocess.run([sys.executable, "-B", reference.__file__, self.path, output], check=True)
        page = output.read_text(encoding="utf8")
        self.assertIn("样本&lt;/script&gt;.jar", page)
        self.assertIn("&lt;unsafe&gt;.kt", page)
        self.assertIn("emit&amp;&quot;", page)
        self.assertIn('type="search"', page)
        self.assertNotIn("<script src", page)
        self.assertEqual(list(output.parent.iterdir()), [output])

    def test_reject_invalid_inventory_instead_of_silently_dropping_rows(self):
        self.write(row("ok", "()V"), row("broken", "()Q"))
        with self.assertRaisesRegex(ValueError, "stable.tsv:2"):
            reference.load(self.path)
        self.write(row("ok", "()V"), row("ok", "()V", jar="other.jar"))
        with self.assertRaisesRegex(ValueError, "one JAR"):
            reference.load(self.path)
        self.write()
        with self.assertRaises(ValueError):
            reference.load(self.path)


if __name__ == "__main__":
    unittest.main()
