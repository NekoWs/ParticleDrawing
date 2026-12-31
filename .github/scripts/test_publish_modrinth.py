import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from ci_platforms import Target
import publish_modrinth as modrinth
import release_http


class PublishModrinthTest(unittest.TestCase):
    def setUp(self):
        assets = tempfile.TemporaryDirectory()
        self.addCleanup(assets.cleanup)
        self.assets = Path(assets.name)
        self.mod = {"mod_id": "particledrawing", "mod_version": "1.0.35-RC"}
        self.fabric = Target("fabric", "26.4", Path("platforms/fabric"))
        self.neoforge = Target("neoforge", "26.4", Path("platforms/neoforge-26.4"))
        self.fabric_jar = self.assets / f"{self.fabric.artifact(self.mod)}.jar"
        self.neoforge_jar = self.assets / f"{self.neoforge.artifact(self.mod)}.jar"
        digest = hashlib.sha256(b"jar contents").hexdigest()
        for jar in (self.fabric_jar, self.neoforge_jar):
            jar.write_bytes(b"jar contents")
        (self.assets / "SHA256SUMS").write_text(
            f"{digest}  {self.fabric_jar.name}\n{digest}  {self.neoforge_jar.name}\n",
            encoding="utf-8",
        )
        (self.assets / "changelog.md").write_bytes(b"Changed particles.\n")
        mod_properties = patch.object(modrinth, "properties", return_value=self.mod)
        targets = patch.object(modrinth, "targets", side_effect=lambda loader: [getattr(self, loader)] if hasattr(self, loader) else [])
        summary = patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": ""})
        for mocked in (mod_properties, targets, summary):
            mocked.start()
            self.addCleanup(mocked.stop)

    def publish_release(self, loader="all", sync_readme=False):
        modrinth.publish_release("v1.0.35-RC", self.assets, loader, sync_readme, "fake token")

    def test_uploads_only_missing_target_then_syncs_readme(self):
        existing = modrinth.metadata(self.neoforge, self.mod["mod_version"], "")
        existing["id"] = "old-id"
        with (patch.object(modrinth, "retry_request", side_effect=[json.dumps([existing]), ""]) as read,
              patch.object(modrinth, "request", return_value='{"id":"new-id"}') as post):
            self.publish_release(sync_readme=True)

        post.assert_called_once()
        args = post.call_args.args
        self.assertEqual(args[0], f"{modrinth.API}/version")
        data = json.loads(args[args.index("--form-string") + 1].removeprefix("data="))
        self.assertEqual(data["version_number"], "1.0.35-RC+mc26.4-fabric")
        self.assertEqual(data["name"], "ParticleDrawing 1.0.35-RC (Fabric, Minecraft 26.4)")
        self.assertEqual(data["changelog"], "Changed particles.\n")
        self.assertEqual(data["version_type"], "beta")
        self.assertEqual(data["loaders"], ["fabric"])
        self.assertEqual(data["game_versions"], ["26.4"])
        self.assertEqual(data["dependencies"], [{"project_id": "P7dR8mSH", "dependency_type": "required"}])
        self.assertIn(self.fabric_jar.name, args[args.index("--form") + 1])
        self.assertEqual(read.call_args.args[0], modrinth.PROJECT_URL)
        self.assertIn("PATCH", read.call_args.args)
        self.assertEqual(json.loads(read.call_args.args[-1])["body"], Path("README.md").read_bytes().decode("utf-8"))

    def test_shared_1201_jar_is_published_once_and_loader_order_is_irrelevant(self):
        self.forge = Target("forge", "1.20.1", Path("platforms/forge"))
        jar = self.assets / f"{self.forge.artifact(self.mod)}.jar"
        jar.write_bytes(self.fabric_jar.read_bytes())
        kff = self.assets / f"{self.forge.artifact(self.mod)}-kff.jar"
        kff.write_bytes(b"external Kotlin")
        with (self.assets / "SHA256SUMS").open("a", encoding="utf-8") as output:
            for path in (jar, kff):
                output.write(f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n")
        existing = [dict(modrinth.metadata(t, self.mod["mod_version"], ""), id=t.loader)
                    for t in (self.fabric, self.neoforge)]
        with (patch.object(modrinth, "retry_request", return_value=json.dumps(existing)),
              patch.object(modrinth, "request", return_value='{"id":"shared"}') as post):
            self.publish_release()
        post.assert_called_once()
        args = post.call_args.args
        data = json.loads(args[args.index("--form-string") + 1].removeprefix("data="))
        self.assertEqual(data["loaders"], ["forge", "neoforge"])
        self.assertEqual(data["dependencies"], [])
        self.assertEqual(data["game_versions"], ["1.20.1"])
        self.assertEqual(data["file_parts"], ["jar", "kff"])
        self.assertEqual(data["primary_file"], "jar")
        self.assertIn(jar.name, args[args.index("--form") + 1])
        self.assertIn(kff.name, args[args.index("--form") + 3])
        kff.write_bytes(b"damaged")
        with (patch.object(modrinth, "retry_request", return_value=json.dumps(existing)),
              patch.object(modrinth, "request") as no_post, self.assertRaises(ValueError)):
            self.publish_release("neoforge")
        no_post.assert_not_called()
        existing.append(dict(data, id="shared", loaders=["neoforge", "forge"]))
        with (patch.object(modrinth, "retry_request", return_value=json.dumps(existing)),
              patch.object(modrinth, "request") as post):
            self.publish_release("neoforge")
            self.publish_release("forge")
        post.assert_not_called()

    def test_invalid_hash_stops_before_first_upload(self):
        self.neoforge_jar.write_bytes(b"wrong contents")
        with (patch.object(modrinth, "retry_request", return_value="[]"),
              patch.object(modrinth, "request") as post,
              self.assertRaisesRegex(ValueError, "SHA256 checksum mismatch")):
            self.publish_release()
        post.assert_not_called()

    def test_wrong_existing_version_type_is_not_counted_as_success(self):
        existing = modrinth.metadata(self.neoforge, self.mod["mod_version"], "")
        existing.update(id="wrong-type", version_type="release")
        with (patch.object(modrinth, "retry_request", return_value=json.dumps([existing])),
              patch.object(modrinth, "request") as post, self.assertRaisesRegex(ValueError, "version type")):
            self.publish_release()
        post.assert_not_called()

    def test_loader_selection_only_uploads_selected_jar(self):
        self.fabric_jar.unlink()
        with (patch.object(modrinth, "retry_request", return_value="[]"),
              patch.object(modrinth, "request", return_value='{"id":"new-id"}') as post):
            self.publish_release("neoforge")
        post.assert_called_once()
        args = post.call_args.args
        data = json.loads(args[args.index("--form-string") + 1].removeprefix("data="))
        self.assertEqual(data["loaders"], ["neoforge"])
        self.assertEqual(data["dependencies"], [])

    def test_uncertain_upload_is_resolved_by_version_lookup(self):
        existing = modrinth.metadata(self.fabric, self.mod["mod_version"], "")
        existing["id"] = "recovered-id"
        with (patch.object(modrinth, "retry_request", return_value="[]"),
              patch.object(modrinth, "request", side_effect=[
                  release_http.HttpError(0, 28), json.dumps([existing]),
              ]) as request,
              patch.object(release_http, "sleep")):
            self.publish_release("fabric")
        self.assertEqual([call.args[0] for call in request.call_args_list],
                         [f"{modrinth.API}/version", modrinth.VERSION_LIST])

    def test_transient_statuses_retry_at_most_three_posts(self):
        with (patch.object(modrinth, "retry_request", return_value="[]"),
              patch.object(modrinth, "request", side_effect=[
                  release_http.HttpError(429), "[]", release_http.HttpError(503), "[]",
                  release_http.HttpError(503),
              ]) as request,
              patch.object(release_http, "sleep"),
              self.assertRaisesRegex(release_http.HttpError, "503")):
            self.publish_release("fabric")
        post = f"{modrinth.API}/version"
        get = modrinth.VERSION_LIST
        self.assertEqual([call.args[0] for call in request.call_args_list], [post, get, post, get, post])

    def test_final_lost_response_can_confirm_publication_without_a_fourth_post(self):
        existing = modrinth.metadata(self.fabric, self.mod["mod_version"], "")
        existing["id"] = "recovered-id"
        with (patch.object(modrinth, "retry_request", side_effect=["[]", json.dumps([existing])]),
              patch.object(modrinth, "request", side_effect=[
                  release_http.HttpError(0, 28), "[]", release_http.HttpError(0, 28), "[]",
                  release_http.HttpError(0, 28),
              ]) as request,
              patch.object(release_http, "sleep")):
            self.publish_release("fabric")
        post = f"{modrinth.API}/version"
        self.assertEqual(sum(call.args[0] == post for call in request.call_args_list), 3)

    def test_permanent_status_stops_immediately(self):
        for status in (400, 408):
            with (self.subTest(status=status),
                  patch.object(modrinth, "retry_request", return_value="[]"),
                  patch.object(modrinth, "request", side_effect=release_http.HttpError(status)) as request,
                  patch.object(release_http, "sleep") as sleep,
                  self.assertRaisesRegex(release_http.HttpError, str(status))):
                self.publish_release()
            request.assert_called_once()
            sleep.assert_not_called()


if __name__ == "__main__":
    unittest.main()
