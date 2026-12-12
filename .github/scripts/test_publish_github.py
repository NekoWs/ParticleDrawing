import unittest
from unittest.mock import patch

from publish_github import release_notes


class ReleaseNotesTest(unittest.TestCase):
    @patch("publish_github.gh", return_value='[{"tagName":"v4"},{"tagName":"v2"}]')
    @patch("publish_github.git", side_effect=["v3\nv2\nv1", "- Feature"])
    def test_failed_tag_and_unrelated_release_do_not_hide_changes(self, git, gh):
        self.assertEqual(release_notes("v5"), "- Feature\n")
        self.assertIn("--exclude-drafts", gh.call_args.args)
        self.assertEqual(git.call_args.args[-1], "v2..v5")

    @patch("publish_github.gh", return_value="[]")
    @patch("publish_github.git", side_effect=["v1", "- First"])
    def test_no_public_release_yet(self, git, gh):
        self.assertEqual(release_notes("v2"), "- First\n")
        self.assertEqual(git.call_args.args[-2:], ("-20", "v2"))
