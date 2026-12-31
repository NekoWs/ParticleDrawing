from contextlib import chdir, redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from ci_platforms import Target, build_order, build_target, main, shard_targets, targets


class CiPlatformsTest(unittest.TestCase):
    def test_full_build_matches_all_48_public_jars(self):
        # Independent of target discovery: a deleted descriptor must fail this test.
        # Keep this contract out of targets(), which also reads historical tags.
        modern = {"1.21", *(f"1.21.{n}" for n in range(1, 12)), "26.2", "26.3", "26.4"}
        expected = {
            "fabric": modern | {"1.20", *(f"1.20.{n}" for n in range(1, 7))},
            "neoforge": modern | {f"1.20.{n}" for n in range(2, 7)},
            "forge": {"1.20", "1.20.1", "1.20.2", "1.20.3", "1.20.4", "1.20.6"},
        }
        self.assertEqual(sum(map(len, expected.values())), 48)
        for loader, versions in expected.items():
            with self.subTest(loader=loader):
                wanted = {(loader, version) for version in versions}
                self.assertCountEqual(((t.loader, t.minecraft) for t in targets(loader)), wanted)
                self.assertCountEqual(((t.loader, t.minecraft) for t in build_order(loader, "full")), wanted)

    @patch('ci_platforms.server', return_value=0)
    @patch('ci_platforms.build', side_effect=[0, 1, 0, 1])
    def test_packaged_consumer_failure_blocks_staging(self, build, server):
        for loader, version in [('forge', '1.20.1'), ('fabric', '26.3')]:
            target = next(t for t in targets(loader) if t.minecraft == version)
            with redirect_stdout(StringIO()):
                self.assertEqual(build_target(target, 'full', {}, None, None, None), 1)
            command = build.call_args.args[0]
            self.assertIn(str(Path('tools/loader-consumers') / loader), command)
            self.assertIn('verifyConsumer', command)

    def test_historical_checkout_uses_only_its_own_targets(self):
        with TemporaryDirectory() as directory, chdir(directory):
            for project in (Path("platforms/fabric/targets/1.21.1"), Path("platforms/neoforge-1.21.1")):
                project.mkdir(parents=True)
                (project / "target.properties").write_text("minecraft_version=1.21.1\n", encoding="utf-8")
            for loader in ("fabric", "neoforge"):
                self.assertEqual([t.minecraft for t in build_order(loader, "full")], ["1.21.1"])
            self.assertEqual(targets("forge"), [])

    @patch("ci_platforms.build", return_value=1)
    def test_manual_full_build_can_stage_maven_locally_without_a_tag(self, build):
        with TemporaryDirectory() as directory:
            args = ["ci_platforms.py", "neoforge", "full", "--tag", "", "--central", "local-repo",
                    "--artifacts", directory]
            with patch("sys.argv", args), redirect_stdout(StringIO()):
                self.assertEqual(main(), 1)  # Stop at the mocked Gradle invocation.
            command = build.call_args.args[0]
            self.assertIn(f"-PpdCiMavenRepository={Path('local-repo').resolve()}", command)
            self.assertIn("publishMavenPublicationToCiStagingRepository", command)

    @patch("ci_platforms.build")
    def test_staging_rejects_wrong_mode_loader_remote_repository_or_invalid_tag(self, build):
        for loader, mode, repo in (("neoforge", "quick", "repo"), ("fabric", "full", "repo"),
                                   ("forge", "full", "repo"), ("neoforge", "full", "https://example.org"),
                                   ("neoforge", "full", "//files/repo")):
            args = ["ci_platforms.py", loader, mode, "--central", repo, "--artifacts", "."]
            with self.subTest(args=args), patch("sys.argv", args), redirect_stderr(StringIO()), self.assertRaises(SystemExit):
                main()
        args = ["ci_platforms.py", "neoforge", "full", "--central", "repo", "--artifacts", ".", "--tag", "v0"]
        with patch("sys.argv", args), self.assertRaisesRegex(ValueError, "does not match"):
            main()
        build.assert_not_called()

    def test_kff_classifiers_use_the_legacy_fml_release_only(self):
        found = {
            (target.loader, target.minecraft)
            for loader in ("forge", "neoforge", "fabric") for target in targets(loader)
            if "-kff.jar" in target.release_suffixes
        }
        expected = {("forge", v) for v in ("1.20", "1.20.1", "1.20.2", "1.20.3", "1.20.4")}
        expected.update(("neoforge", v) for v in ("1.20.2", "1.20.3", "1.20.4"))
        self.assertEqual(found, expected)

    def test_release_shards_cover_each_target_once(self):
        for loader, total in (("neoforge", 3), ("fabric", 2), ("forge", 2)):
            full = build_order(loader, "full")
            groups = [shard_targets(full, f"{i}/{total}") for i in range(1, total + 1)]
            self.assertCountEqual([t for group in groups for t in group], full)
            self.assertTrue(all(groups))
            for bad in ("0/2", "2/1", "1/0", "1/999", "abc"):
                with self.assertRaises(ValueError):
                    shard_targets(full, bad)

    def test_120_release_targets_and_shared_jar(self):
        versions = {"1.20"} | {f"1.20.{n}" for n in range(1, 7)}
        expected = {"fabric": versions, "neoforge": versions - {"1.20"}, "forge": versions - {"1.20.5"}}
        found = [t for name in expected for t in targets(name) if t.minecraft in versions]
        self.assertEqual(len(found), 18)
        for name, wanted in expected.items():
            self.assertCountEqual((t.minecraft for t in found if name in t.supported_loaders), wanted)
        shared = next(t for t in found if t.loader == "forge" and t.minecraft == "1.20.1")
        self.assertEqual(shared.output, Path("platforms/forge/build/1.20.1"))
        self.assertEqual(shared.supported_loaders, ("forge", "neoforge"))

    @patch("ci_platforms.build", return_value=0)
    def test_quick_checks_srg_and_native_forge_jars(self, build):
        quick = build_order("forge", "quick")
        self.assertEqual([t.minecraft for t in quick], ["1.20.6", "1.20.2", "1.20.1"])
        for target in quick:
            with redirect_stdout(StringIO()):
                self.assertEqual(build_target(target, "quick", {}, None, None, None), 0)
            args = build.call_args.args[0]
            self.assertIn(f"-PminecraftVersion={target.minecraft}", args)
            self.assertIn("build", args)

    @patch("ci_platforms.server", return_value=1)
    @patch("ci_platforms.build", return_value=0)
    def test_release_keeps_baseline_tests_and_all_server_checks(self, build, server):
        baseline = build_order("neoforge", "quick")
        for target in targets("neoforge"):
            with redirect_stdout(StringIO()):
                result = build_target(target, "full", {}, None, "repo", "init", shared_tested=True)
            self.assertEqual(result, 1)
            command = build.call_args.args[0]
            self.assertIn(":pdraw-core:test", command)
            self.assertIn("publishMavenPublicationToCiStagingRepository", command)
            self.assertEqual(":test" not in command, target in baseline or (target.project / "src/test").is_dir())
            server.assert_called_with(target.project, target.loader, target.minecraft)

    def test_quick_covers_both_sides_of_texture_api_change_and_legacy(self):
        for loader in ("fabric", "neoforge"):
            with self.subTest(loader=loader):
                versions = [target.minecraft for target in build_order(loader, "quick")]
                self.assertEqual(versions[0], targets(loader)[-1].minecraft)
                self.assertTrue({"26.4", "26.3", "26.2", "1.21.11", "1.21.1", "1.20.6"}.issubset(versions), versions)
                self.assertEqual(len(versions), len(set(versions)))

    def test_full_checks_latest_first_without_losing_targets_or_changing_publish_order(self):
        for loader in ("fabric", "neoforge"):
            with self.subTest(loader=loader):
                expected = targets(loader)
                full = build_order(loader, "full")
                self.assertEqual(full[0], expected[-1])
                self.assertCountEqual(full, expected)
                self.assertEqual(targets(loader), expected)

    @patch("ci_platforms.server")
    @patch("ci_platforms.build", return_value=0)
    def test_quick_runs_tests_without_starting_the_server(self, build, server):
        target = Target("fabric", "26.4", Path("platforms/fabric"))
        with redirect_stdout(StringIO()):
            self.assertEqual(build_target(target, "quick", {}, None, None, None), 0)
        command = build.call_args.args[0]
        self.assertIn("-PminecraftVersion=26.4", command)
        self.assertIn("test", command)
        server.assert_not_called()

    @patch("ci_platforms.server")
    @patch("ci_platforms.build", return_value=1)
    def test_build_failure_identifies_the_target_and_stops_before_server(self, build, server):
        target = Target("fabric", "26.4", Path("platforms/fabric"))
        with redirect_stdout(StringIO()) as output:
            self.assertEqual(build_target(target, "full", {}, None, None, None), 1)
        self.assertIn("::error::fabric / Minecraft 26.4", output.getvalue())
        server.assert_not_called()
