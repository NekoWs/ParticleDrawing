from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from publish_github import CODEC, HANDLER, READER, changelog_section, publish, release_notes, version_constant


class ReleaseNotesTest(unittest.TestCase):
    @patch("publish_github.gh", return_value='[{"tagName":"v1"}]')
    def test_notes_use_tagged_sources_and_only_the_matching_changelog_section(self, gh):
        files = {
            HANDLER: '// const val PROTOCOL = "1"\n    const val PROTOCOL = "101"',
            CODEC: 'const val VERSION = 42 // format',
            READER: 'private const val MIN_VERSION = 30\nprivate const val SCRIPT_MEMBER_VERSION = 32\n'
                    'private const val VERSION = 33',
            'doc/compatibility.md': '',
            'doc/known-issues.md': '## 仅客户端安装',
            'CHANGELOG.md': '# Changes\n## Unreleased\nFuture\n## [2] - 2026-02-01\n### 迁移\n'
                            '- [Read](doc/guide.md#例) · [More](https://example.org)\n## v1\nOld',
        }

        def git(command, *args):
            if command == "tag":
                return "v1"
            if command == "ls-tree":
                self.assertIn("refs/tags/v2", args)
                return "\n".join(path for path in files if path in args)
            if command == "show":
                self.assertTrue(args[0].startswith("refs/tags/v2:"))
                return files[args[0].split(":", 1)[1]]
            self.assertEqual(command, "log")
            self.assertEqual(args[-1], "v1..v2")
            return "- Commit"

        with patch("publish_github.git", side_effect=git):
            notes = release_notes("v2")
        for expected in ("### 迁移", "/blob/v2/doc/guide.md#例", "https://example.org", "`101`", "`42`",
                         "v30–v33", "v32", "UV", "/blob/v2/doc/compatibility.md", "/blob/v2/doc/known-issues.md",
                         "仅客户端安装", "- Commit"):
            self.assertIn(expected, notes)
        for absent in ("Future", "Old", "shader-compatibility.md", "SUPPORT.md", "`1`"):
            self.assertNotIn(absent, notes)

    def test_unreleased_fallback_ignores_other_versions_including_prefix_matches(self):
        text = "## [Unreleased]\nNew\n\n### Fixes\n- A\n## v1.2.30\nOther\n## 1.2.3-RC\nCandidate"
        self.assertEqual(changelog_section(text, "v1.2.3"), "New\n\n### Fixes\n- A")
        self.assertEqual(changelog_section(text, "v1.2.30"), "Other")
        self.assertEqual(changelog_section("## 1.2.3-RC\nCandidate", "v1.2.3"), "")

    def test_current_sources_still_expose_all_version_literals(self):
        for path, name in ((HANDLER, "PROTOCOL"), (CODEC, "VERSION"), (READER, "MIN_VERSION"),
                           (READER, "VERSION"), (READER, "SCRIPT_MEMBER_VERSION")):
            with self.subTest(path=path, name=name):
                self.assertIsNotNone(version_constant(Path(path).read_text(encoding="utf-8"), name))
        self.assertIsNone(version_constant("const val VERSION = 9 + 1", "VERSION"))

    def test_publication_still_requires_a_matching_tag(self):
        for tag in ("", "v0"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                publish(tag, Path("."))

    @patch("publish_github.properties", return_value={"mod_version": "2.0.0-RC.1"})
    @patch("publish_github.targets", return_value=[])
    @patch("publish_github.release_notes", return_value="notes")
    @patch("publish_github.subprocess.run")
    @patch("publish_github.gh")
    def test_candidate_cannot_resume_a_stable_draft(self, gh, run, *_):
        run.return_value.returncode = 0
        run.return_value.stdout = '{"isDraft":true,"isPrerelease":false,"assets":[]}'
        with TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, 'prerelease flag'):
            publish('v2.0.0-RC.1', Path(directory))
        self.assertIn('isPrerelease', run.call_args.args[0][-1])
        gh.assert_not_called()

        run.return_value.returncode = 1
        run.return_value.stderr = 'release not found'
        gh.return_value = run.return_value.stdout
        with TemporaryDirectory() as directory, self.assertRaisesRegex(ValueError, 'prerelease flag'):
            publish('v2.0.0-RC.1', Path(directory))
        create = gh.call_args_list[0].args
        self.assertIn('--prerelease', create)
        self.assertIn('--latest=false', create)

    @patch("publish_github.gh", return_value='[{"tagName":"v4"},{"tagName":"v2"}]')
    @patch("publish_github.git", side_effect=["v3\nv2\nv1", "", "- Feature"])
    def test_failed_tag_and_unrelated_release_do_not_hide_changes(self, git, gh):
        self.assertEqual(release_notes("v5"), "- Feature\n")
        self.assertIn("--exclude-drafts", gh.call_args.args)
        self.assertEqual(git.call_args.args[-1], "v2..v5")

    @patch("publish_github.gh", return_value="[]")
    @patch("publish_github.git", side_effect=["v1", "", "- First"])
    def test_no_public_release_yet(self, git, gh):
        self.assertEqual(release_notes("v2"), "- First\n")
        self.assertEqual(git.call_args.args[-2:], ("-20", "v2"))
