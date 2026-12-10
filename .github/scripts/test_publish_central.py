from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from publish_central import publish, submit
from release_http import HttpError


DEPLOYMENT = "28570f16-da32-4c14-bd2e-c1acc0782365"
AUTH = ("--header", "test")


class CentralTest(unittest.TestCase):
    def test_resume_published_deployment_without_upload(self):
        with patch("publish_central.properties", return_value={"mod_version": "1.0"}), \
                patch("publish_central.recovery_id", return_value=DEPLOYMENT), \
                patch("publish_central.status", return_value={"deploymentState": "PUBLISHED"}), \
                patch("publish_central.output_deployment") as output, \
                patch("publish_central.retry_request") as request:
            submit("v1.0", Path("staging"), Path("state"), AUTH)
        output.assert_called_once_with(Path("state"), DEPLOYMENT)
        request.assert_not_called()

    def test_failed_deployment_submits_one_bundle_for_missing_coordinates(self):
        with TemporaryDirectory() as directory, \
                patch("publish_central.properties", return_value={"mod_version": "1.0"}), \
                patch("publish_central.recovery_id", return_value=DEPLOYMENT), \
                patch("publish_central.status", return_value={"deploymentState": "FAILED"}), \
                patch("publish_central.output_deployment") as output, \
                patch("publish_central.staged_components", return_value=[[Path("already.pom")], [Path("new.pom")]]), \
                patch("publish_central.is_published", side_effect=[True, False]), \
                patch("publish_central.sign_bundle") as bundle, \
                patch("publish_central.retry_request", return_value=DEPLOYMENT) as request:
            submit("v1.0", Path(directory), Path(directory), AUTH)
        self.assertEqual(bundle.call_args.args[2], [Path("new.pom")])
        request.assert_called_once()
        self.assertIn("publishingType=USER_MANAGED", request.call_args.args[0])
        output.assert_called_once()

    def test_lost_publish_response_checks_status_before_retrying_the_post(self):
        phases = ["VALIDATED", "VALIDATED", "PUBLISHING", "PUBLISHED"]
        with patch("publish_central.status", side_effect=[{"deploymentState": phase} for phase in phases]), \
                patch("publish_central.request", side_effect=HttpError(0, 28)) as request, \
                patch("release_http.sleep"), patch("publish_central.sleep"):
            publish(DEPLOYMENT, AUTH)
        request.assert_called_once()

    def test_validation_failure_stops_without_publish_request(self):
        status = {"deploymentState": "FAILED", "errors": ["missing POM metadata"]}
        with patch("publish_central.status", return_value=status), patch("publish_central.request") as request:
            with self.assertRaisesRegex(RuntimeError, "missing POM metadata"):
                publish(DEPLOYMENT, AUTH)
        request.assert_not_called()
