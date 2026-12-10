"""Bounded retries for transient errors from the release APIs."""

import subprocess
from time import sleep


class HttpError(RuntimeError):
    def __init__(self, status, exit_code=0, detail=""):
        self.status = status
        self.transient = status == 429 or 500 <= status <= 599 or (
            status == 0 and exit_code in (5, 6, 7, 18, 28, 35, 52, 55, 56)
        )
        super().__init__(f"HTTP {status}" if status else f"curl exited with {exit_code}")
        if detail:
            self.args = (f"{self.args[0]}: {detail[:1000]}",)


def request(url, *curl_args):
    result = subprocess.run(
        ["curl", "--silent", "--show-error", "--connect-timeout", "30", "--max-time", "180",
         "--write-out", "\n%{http_code}", *curl_args, url],
        capture_output=True, text=True, encoding="utf-8", errors="replace",
    )
    body, _, status = result.stdout.rpartition("\n")
    status = int(status) if status.isdigit() else 0
    if result.returncode or not 200 <= status < 300:
        # Avoid printing request arguments that contain credentials.
        raise HttpError(status if not result.returncode else 0, result.returncode,
                        result.stderr.strip() or body.strip())
    return body


def with_retry(operation, label):
    for attempt in range(3):
        try:
            return operation()
        except HttpError as error:
            if not error.transient or attempt == 2:
                raise
            delay = 5 * 2 ** attempt
            print(f"::warning::{label} failed ({error}). Retrying in {delay}s.", flush=True)
            sleep(delay)


def retry_request(url, *curl_args):
    return with_retry(lambda: request(url, *curl_args), "Release API request")
