import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from ci_consumers import verify


class ConsumerChecks(unittest.TestCase):
    @patch('ci_consumers.subprocess.run')
    @patch('ci_consumers.build', return_value=0)
    def test_quick_stages_only_locally_and_does_not_start_minecraft(self, build, run):
        self.assertEqual(verify(Path('test-repo'), False), 0)
        stage, check = (call.args[0] for call in build.call_args_list)
        self.assertIn('publishMavenPublicationToCiStagingRepository', stage)
        self.assertIn('-PpdCiMavenRepository=test-repo', check)
        self.assertIn('exportConsumerPaths', check)
        self.assertNotIn('verifyKff', check)
        self.assertEqual([c.args[0][2] for c in run.call_args_list],
                         ['tools/api-audit/gate.py', 'tools/api-audit/reference.py'])

    @patch('ci_consumers.subprocess.run')
    @patch('ci_consumers.build', side_effect=[0, 0, 0, 1])
    def test_full_consumes_staging_and_fails_on_pair_error(self, build, run):
        with TemporaryDirectory() as tmp, patch.dict(os.environ, GITHUB_ACTIONS='true', RUNNER_TEMP=tmp):
            self.assertEqual(verify(Path(tmp), True), 1)
        check, *servers = (call.args[0] for call in build.call_args_list)
        self.assertIn('verifyKff', check)
        for mode, command in zip(('standalone', 'embedded', 'pair'), servers, strict=True):
            self.assertIn(f'-PpdConsumerMode={mode}', command)
            self.assertIn('runServer', command)

    @patch('ci_consumers.subprocess.run')
    @patch('ci_consumers.build', return_value=1)
    def test_rejects_failed_build_before_abi_scan(self, build, run):
        self.assertEqual(verify(Path('test-repo'), True), 1)
        run.assert_not_called()
