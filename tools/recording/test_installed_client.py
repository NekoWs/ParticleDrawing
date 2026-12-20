from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from installed_client import CAPTURE_CLASS, is_particle_drawing, prepare_profile


class InstalledClientTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def jar(self, name, metadata, descriptor="META-INF/neoforge.mods.toml", capture=False):
        jar = self.root / name
        with ZipFile(jar, "w") as archive:
            archive.writestr(descriptor, metadata)
            if capture:
                archive.writestr(CAPTURE_CLASS, b"capture.ready")
        return jar

    def assert_identity(self, jar, expected):
        self.assertEqual(expected, is_particle_drawing(jar))
        with patch("installed_client.tomllib", None):
            self.assertEqual(expected, is_particle_drawing(jar))

    def test_dependency_is_not_a_mod_declaration(self):
        jar = self.jar("Motes.jar", '''
[[mods]] # Motes is the only mod in this JAR
modId = "motes"
[[dependencies.motes]]
modId = "particledrawing"
type = "required"
''')
        self.assert_identity(jar, False)

    def test_legacy_descriptor_and_multiple_mods(self):
        jar = self.jar("renamed.jar", '''
[[mods]]
modId = 'othermod'
[[dependencies.othermod]]
modId = 'minecraft'
[[ "mods" ]] # secondary mod
'modId' = 'particledrawing' # own ID
''', descriptor="META-INF/mods.toml")
        self.assert_identity(jar, True)

    def test_fake_declarations_in_comments_and_descriptions(self):
        jar = self.jar("example.jar", '''
[[mods]]
modId = "othermod"
# modId = "particledrawing"
description = """
[[mods]]
modId = "particledrawing"
"""
[modproperties.othermod]
modId = 'particledrawing'
''')
        self.assert_identity(jar, False)

    def test_nested_array_before_mod_id(self):
        jar = self.jar("array.jar", '''
[[mods]]
custom = [
    ["one", "two"],
    ["three", "four"]
]
modId = "particledrawing"
''')
        self.assert_identity(jar, True)

    def test_profile_copies_dependent_mod_and_replaces_actual_pd(self):
        instance = self.root / "instance"
        profile = self.root / "profile"
        (instance / "mods").mkdir(parents=True)
        profile.mkdir()
        actual = self.jar("old.jar", '[[mods]]\nmodId="particledrawing"\n', capture=True)
        motes = self.jar("Motes.jar", '[[mods]]\nmodId="motes"\n'
                         '[[dependencies.motes]]\nmodId="particledrawing"\n')
        for jar in (actual, motes):
            jar.rename(instance / "mods" / jar.name)
        replacement = self.jar("new.jar", '[[mods]]\nmodId="particledrawing"\n', capture=True)

        # Automatic selection must find only the real installed ParticleDrawing JAR.
        prepare_profile(instance, profile, None, None, lambda: self.fail("Unexpected build"))
        self.assertEqual({"old.jar", "Motes.jar"}, {p.name for p in (profile / "mods").iterdir()})

        # Explicit replacement must retain the dependent JAR and omit the old build.
        replacement_profile = self.root / "replacement-profile"
        replacement_profile.mkdir()
        prepare_profile(instance, replacement_profile, None, replacement, lambda: self.fail("Unexpected build"))
        copied = replacement_profile / "mods"
        self.assertEqual({"new.jar", "Motes.jar"}, {p.name for p in copied.iterdir()})
        self.assertEqual((instance / "mods" / "Motes.jar").read_bytes(), (copied / "Motes.jar").read_bytes())


if __name__ == "__main__":
    unittest.main()
