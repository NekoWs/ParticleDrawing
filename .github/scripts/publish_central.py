"""Sign one staged NeoForge bundle and deploy it through Central Publisher Portal."""

from base64 import b64encode
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from time import monotonic, sleep
from urllib.parse import urlencode
from zipfile import ZipFile

from ci_platforms import check_tag, properties, targets
from publish_github import digest, gh
from release_http import request, retry_request, with_retry


PORTAL = "https://central.sonatype.com/api/v1/publisher"
PUBLISH_TIMEOUT_MINUTES = 60
DEPLOYMENT_ID = re.compile(r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")


def output_deployment(state, deployment):
    state.mkdir(parents=True, exist_ok=True)
    (state / "id").write_text(deployment + "\n", encoding="utf-8")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        print(f"deployment-id={deployment}", file=output)


def recovery_id(state):
    if os.environ.get("GITHUB_RUN_ATTEMPT", "1") == "1":
        return None
    run_id = os.environ["GITHUB_RUN_ID"]
    artifacts = json.loads(gh("api", f"repos/{{owner}}/{{repo}}/actions/runs/{run_id}/artifacts?per_page=100"))
    candidates = [item["name"] for item in artifacts["artifacts"]
                  if not item["expired"] and re.fullmatch(r"central-deployment-\d+", item["name"])]
    if not candidates:
        return None
    name = max(candidates, key=lambda item: int(item.rsplit("-", 1)[1]))
    state.mkdir(parents=True, exist_ok=True)
    gh("run", "download", run_id, "--name", name, "--dir", str(state))
    return (state / "id").read_text(encoding="utf-8").strip()


def is_published(mod, artifact, auth):
    # Use the authenticated publisher API. Shared runners can be rate-limited
    # by the public Maven download endpoint before even the first upload.
    query = urlencode({"namespace": mod["mod_group_id"], "name": artifact, "version": mod["mod_version"]})
    result = json.loads(retry_request(f"{PORTAL}/published?{query}", *auth))
    if not isinstance(result, dict) or not isinstance(result.get("published"), bool):
        raise ValueError(f"Invalid Maven Central publication status for {artifact}")
    return result["published"]


def staged_components(staging, mod):
    group = Path(*mod["mod_group_id"].split("."))
    version = mod["mod_version"]
    for target in targets("neoforge"):
        artifact = f"{mod['mod_id']}-neoforge-{target.minecraft}"
        directory = group / artifact / version
        base = artifact + "-" + version
        required = [directory / (base + extension)
                    for extension in (".pom", *target.release_suffixes, "-javadoc.jar")]
        for path in required:
            if not (staging / path).is_file() or not (staging / path).stat().st_size:
                raise ValueError(f"Missing Maven publication file {path}")
        metadata = directory / (base + ".module")
        if (staging / metadata).is_file():
            required.append(metadata)
        yield artifact, required


def sign_bundle(bundle, staging, components, gnupg):
    command = ["gpg", "--batch", "--homedir", str(gnupg)]
    subprocess.run([*command, "--import"], input=os.environ["GPG_PRIVATE_KEY"], text=True, check=True)
    passphrase = os.environ.get("GPG_PASSPHRASE", "")
    with ZipFile(bundle, "w") as archive:
        for relative in components:
            artifact = staging / relative
            signature = gnupg / "artifact.asc"
            subprocess.run(
                [*command, "--yes", "--pinentry-mode", "loopback", "--passphrase-fd", "0",
                 "--armor", "--detach-sign", "--output", str(signature), str(artifact)],
                input=passphrase + "\n", text=True, check=True,
            )
            archive.write(artifact, relative.as_posix())
            archive.write(signature, relative.as_posix() + ".asc")
            for algorithm in ("md5", "sha1", "sha256", "sha512"):
                archive.writestr(relative.as_posix() + "." + algorithm, digest(artifact, algorithm) + "\n")


def portal_auth():
    credentials = b64encode(
        f"{os.environ['MAVEN_CENTRAL_USERNAME']}:{os.environ['MAVEN_CENTRAL_TOKEN']}".encode()
    ).decode()
    print(f"::add-mask::{credentials}", flush=True)
    return ("--header", f"Authorization: Bearer {credentials}")


def status(deployment, auth):
    if not DEPLOYMENT_ID.fullmatch(deployment):
        raise ValueError("Invalid Maven Central deployment ID")
    return json.loads(retry_request(f"{PORTAL}/status?{urlencode({'id': deployment})}",
                                    *auth, "--request", "POST"))


def submit(tag, staging, state, auth):
    mod = properties(Path("gradle.properties"))
    check_tag(tag, mod)
    deployment = recovery_id(state)
    if deployment and status(deployment, auth)["deploymentState"] == "FAILED":
        print(f"Previous deployment {deployment} failed. Preparing a new deployment for missing coordinates.")
        deployment = None
    if not deployment:
        components = []
        for artifact, files in staged_components(staging, mod):
            if not is_published(mod, artifact, auth):
                components.extend(files)
        if not components:
            print("All NeoForge coordinates already exist on Maven Central.")
            return
        with TemporaryDirectory(prefix="pdraw-central-") as temp:
            work = Path(temp)
            bundle = work / f"ParticleDrawing-{tag}.zip"
            gnupg = work / "gnupg"
            gnupg.mkdir(mode=0o700)
            sign_bundle(bundle, staging, components, gnupg)
            query = urlencode({"publishingType": "USER_MANAGED", "name": f"ParticleDrawing {tag}"})
            # A response lost during upload can leave a validation-only deployment.
            # Only the deployment whose ID was received is eligible for publication.
            deployment = retry_request(f"{PORTAL}/upload?{query}", *auth,
                                       "--form", f"bundle=@{bundle};type=application/octet-stream").strip()
    if not DEPLOYMENT_ID.fullmatch(deployment):
        raise ValueError("Invalid deployment ID returned by Maven Central")
    output_deployment(state, deployment)
    print(f"Maven Central deployment {deployment}", flush=True)


def publish(deployment, auth):
    def release():
        current = status(deployment, auth)["deploymentState"]
        if current == "VALIDATED":
            request(f"{PORTAL}/deployment/{deployment}", *auth, "--request", "POST")
        elif current not in ("PUBLISHING", "PUBLISHED"):
            raise RuntimeError(f"Unexpected deployment state while publishing: {current}")

    started = monotonic()
    deadline = started + PUBLISH_TIMEOUT_MINUTES * 60
    last_phase = None
    next_report = started
    release_requested = False
    while True:
        current = status(deployment, auth)
        phase = current["deploymentState"]
        now = monotonic()
        if phase != last_phase or now >= next_report:
            print(f"Maven Central deployment {deployment}: {phase} after {now - started:.0f}s", flush=True)
            last_phase = phase
            next_report = now + 300
        if phase == "PUBLISHED":
            return
        if phase == "FAILED":
            raise RuntimeError(f"Maven Central rejected {deployment}: {current.get('errors')}")
        if phase not in ("PENDING", "VALIDATING", "VALIDATED", "PUBLISHING"):
            raise RuntimeError(f"Unknown Maven Central deployment state: {phase}")
        if now >= deadline:
            raise TimeoutError(
                f"Maven Central deployment {deployment} still {phase} after {PUBLISH_TIMEOUT_MINUTES} minutes. "
                "Re-run failed jobs to resume the saved deployment."
            )
        if phase == "VALIDATED" and not release_requested:
            with_retry(release, "Publish Maven Central deployment")
            release_requested = True
        # Check once more at the deadline, including after a long publish request.
        interval = 30 if phase == "PUBLISHING" else 10
        sleep(min(interval, max(0, deadline - monotonic())))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="operation", required=True)
    upload = commands.add_parser("submit")
    upload.add_argument("tag")
    upload.add_argument("staging", type=Path)
    upload.add_argument("state", type=Path)
    release = commands.add_parser("publish")
    release.add_argument("deployment")
    args = parser.parse_args()
    auth = portal_auth()
    if args.operation == "submit":
        submit(args.tag, args.staging, args.state, auth)
    else:
        publish(args.deployment, auth)
