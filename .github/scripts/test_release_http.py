from datetime import datetime, timezone
from subprocess import CompletedProcess
import unittest
from unittest.mock import call, patch

from release_http import HttpError, retry_request, retry_seconds


def response(body, status, retry_after=""):
    return CompletedProcess([], 0, f"{body}\n{retry_after}\n{status}", "")


class ReleaseHttpTest(unittest.TestCase):
    def test_rate_limit_uses_longer_of_backoff_and_retry_after(self):
        with patch("release_http.subprocess.run", side_effect=[
                response("slow down", 429, "45"), response("slow down", 429, "1"),
                response("first\nsecond\n", 200),
        ]) as curl, patch("release_http.sleep") as sleep:
            self.assertEqual(retry_request("https://example.org"), "first\nsecond\n")
        self.assertIn("\n%header{retry-after}\n%{http_code}", curl.call_args.args[0])
        self.assertEqual(sleep.call_args_list, [call(45), call(60)])

    def test_persistent_rate_limit_is_bounded_without_a_valid_header(self):
        with patch("release_http.subprocess.run", return_value=response("slow down", 429, "invalid")) as curl, \
                patch("release_http.sleep") as sleep, self.assertRaises(HttpError):
            retry_request("https://example.org")
        self.assertEqual(curl.call_count, 3)
        self.assertEqual(sleep.call_args_list, [call(30), call(60)])

    def test_excessive_cooldown_stops_instead_of_retrying_early(self):
        with patch("release_http.subprocess.run", return_value=response("busy", 503, "3600")) as curl, \
                patch("release_http.sleep") as sleep, self.assertRaises(HttpError):
            retry_request("https://example.org")
        curl.assert_called_once()
        sleep.assert_not_called()

    def test_http_date_and_past_deadline(self):
        with patch("release_http.datetime") as clock:
            clock.now.return_value = datetime(2026, 12, 18, 19, 39, 6, tzinfo=timezone.utc)
            self.assertEqual(retry_seconds("Fri, 18 Dec 2026 19:40:06 GMT"), 60)
            self.assertEqual(retry_seconds("Fri, 18 Dec 2026 19:38:06 GMT"), 0)
