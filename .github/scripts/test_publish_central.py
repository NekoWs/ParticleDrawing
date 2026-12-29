from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import call, patch

from ci_platforms import Target
from publish_central import PORTAL, is_published, publish, staged_components, submit
from release_http import HttpError


DEPLOYMENT = "28570f16-da32-4c14-bd2e-c1acc0782365"
AUTH = ("--header", "test")
MOD = {"mod_group_id": "work.nekow", "mod_version": "1.0"}
STAGED = [("already", [Path("already.pom")]), ("new", [Path("new.pom"), Path("new.jar")])]


class CentralTest(unittest.TestCase):
    def test_kff_runtime_is_required_only_for_legacy_publications(self):
        mod = {**MOD, "mod_id": "particledrawing"}
        for version in ["1.20.2", "1.20.3", "1.20.4", "1.20.5", "1.21.1"]:
            target = Target("neoforge", version, Path("."))
            artifact = "particledrawing-neoforge-" + version
            with self.subTest(version=version), TemporaryDirectory() as tmp, patch(
                    "publish_central.targets", return_value=[target]):
                root = Path(tmp) / "work/nekow" / artifact / mod["mod_version"]
                root.mkdir(parents=True)
                base = artifact + "-" + mod["mod_version"]
                for suffix in (".jar", ".pom", "-javadoc.jar", "-sources.jar"):
                    (root / (base + suffix)).write_bytes(b"publication")
                kff = root / (base + "-kff.jar")
                legacy = version in ("1.20.2", "1.20.3", "1.20.4")
                if legacy:
                    with self.assertRaisesRegex(ValueError, "-kff.jar"):
                        list(staged_components(Path(tmp), mod))
                kff.write_bytes(b"variant")
                [(name, files)] = staged_components(Path(tmp), mod)
                self.assertEqual(artifact, name)
                self.assertEqual(legacy, kff.relative_to(tmp) in files)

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
                patch("publish_central.properties", return_value=MOD), \
                patch("publish_central.recovery_id", return_value=DEPLOYMENT), \
                patch("publish_central.status", return_value={"deploymentState": "FAILED"}), \
                patch("publish_central.output_deployment") as output, \
                patch("publish_central.staged_components", return_value=STAGED), \
                patch("publish_central.sign_bundle") as bundle, \
                patch("publish_central.retry_request", side_effect=[
                    '{"published":true}', '{"published":false}', DEPLOYMENT,
                ]) as request:
            submit("v1.0", Path(directory), Path(directory), AUTH)
        self.assertEqual(bundle.call_args.args[2], STAGED[1][1])
        self.assertEqual(request.call_args_list[:-1], [
            call(f"{PORTAL}/published?namespace=work.nekow&name={name}&version=1.0", *AUTH)
            for name in ("already", "new")
        ])
        self.assertIn("publishingType=USER_MANAGED", request.call_args.args[0])
        output.assert_called_once()

    def test_invalid_publication_state_never_means_missing(self):
        for body in ('{}', 'null', '{"published":0}', '{"published":"false"}', 'not JSON'):
            with self.subTest(body=body), patch("publish_central.retry_request", return_value=body), \
                    self.assertRaises(ValueError):
                is_published(MOD, "example", AUTH)

    def test_inconclusive_check_aborts_even_after_a_missing_coordinate(self):
        for status in (401, 403, 404, 429, 503):
            with self.subTest(status=status), patch("publish_central.properties", return_value=MOD), \
                    patch("publish_central.recovery_id", return_value=None), \
                    patch("publish_central.staged_components", return_value=STAGED), \
                    patch("publish_central.retry_request", side_effect=['{"published":false}', HttpError(status)]), \
                    patch("publish_central.sign_bundle") as bundle, self.assertRaises(HttpError):
                submit("v1.0", Path("staging"), Path("state"), AUTH)
            bundle.assert_not_called()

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

    def test_slow_publish_can_finish_on_the_last_poll_without_another_post(self):
        now = 0

        def wait(seconds):
            nonlocal now
            now += seconds

        def progress(deployment, auth):
            if now == 0:
                return {"deploymentState": "VALIDATED"}
            return {"deploymentState": "PUBLISHING" if now < 3600 else "PUBLISHED"}

        with patch("publish_central.status", side_effect=progress), \
                patch("publish_central.monotonic", side_effect=lambda: now), \
                patch("publish_central.sleep", side_effect=wait) as sleep, \
                patch("publish_central.request") as request:
            publish(DEPLOYMENT, AUTH)
        self.assertEqual(now, 3600)
        request.assert_called_once()
        self.assertIn(call(30), sleep.call_args_list)

    def test_stalled_deployment_reports_the_last_state_and_recovery_path(self):
        with patch("publish_central.status", return_value={"deploymentState": "PUBLISHING"}), \
                patch("publish_central.monotonic", side_effect=[0, 0, 0, 3600]), \
                patch("publish_central.sleep"), patch("publish_central.request") as request:
            with self.assertRaisesRegex(TimeoutError, "PUBLISHING.*Re-run failed jobs"):
                publish(DEPLOYMENT, AUTH)
        request.assert_not_called()
