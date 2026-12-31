import contextlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import ci_plan as ci


PR = "pull_request"
BENCH = [".github/scripts/compare_benchmarks.py", ".github/scripts/tests/test_compare_benchmarks.py"]
HOME = ci.APP + "domain/home/ui/HomeFragment.kt"
MONITOR = ci.APP + "services/ComponentBadge.kt"


class PlanTest(unittest.TestCase):
    def test_complete_diff_sees_both_sides_of_moves_and_deletions(self):
        env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
        with tempfile.TemporaryDirectory() as root, patch.dict(os.environ, env, clear=True):
            def git(*args):
                return subprocess.check_output(["git", "-C", root, *args], text=True).strip()

            git("init", "-q")
            git("config", "user.name", "test")
            git("config", "user.email", "test@example.invalid")
            git("config", "commit.gpgsign", "false")
            src = Path(root, "engine.kt")
            src.write_text("moved")
            other = Path(root, "old.kt")
            other.write_text("deleted")
            git("add", ".")
            git("commit", "-qm", "base")
            base = git("rev-parse", "HEAD")
            src.rename(Path(root, "README.md"))
            other.unlink()
            git("add", "-A")
            git("commit", "-qm", "head")
            head = git("rev-parse", "HEAD")
            with patch.dict(os.environ, GIT_DIR=str(Path(root) / ".git"), GIT_WORK_TREE=root):
                changes = ci.changed_paths(base, head)
                self.assertCountEqual(changes, ["engine.kt", "README.md", "old.kt"])
                self.assertEqual(ci.plan(PR, changes, "targeted")["profile"], "full")
                merge = git("commit-tree", "HEAD^{tree}", "-p", base, "-p", head, "-m", "merge")
                self.assertEqual(changes, ci.changed_paths(base, head, merge))
                with self.assertRaises(ValueError):
                    ci.changed_paths(head, head)
                with self.assertRaises(ValueError):
                    ci.changed_paths(base, head, head)

    def test_truncated_or_non_regular_changes_cannot_be_light(self):
        for raw in (b"", b"README.md", b"broken\0", b":100644 120000 a b M\0README.md\0",
                    b":100644 100644 a b M\0README.md\0" * 1001):
            with patch("subprocess.check_output", side_effect=[b"a" * 40, raw]), self.assertRaises(ValueError):
                ci.changed_paths("a" * 40, "b" * 40)

    def test_non_prs_and_untrusted_paths_remain_full(self):
        for event in ("workflow_dispatch", "schedule", "push", "unknown"):
            result = ci.plan(event, BENCH, "targeted")
            self.assertEqual(result["profile"], "full")
            self.assertEqual(result["matrix"]["include"], [
                {"api": api, "suite": suite} for api in (29, 37) for suite in ("core", "restore")])
            with self.assertRaises(ValueError):
                ci.schedule(event, "light")
        for path in ("build.gradle.kts", "gradle/libs.versions.toml", "analysis/src/Evidence.kt",
                     ".github/scripts/ci_plan.py", ".github/workflows/android.yml", ".github/workflows/publish.yml",
                     ".github/actions/android-tests/action.yml", ".github/scripts/build_release.sh",
                     ".github/scripts/core_android_tests.py", ".github/scripts/android_test_profiles.py",
                     "app/schemas/12.json", "snapshot/src/archive.kt", "compat/foo.kt", "hidden-api/foo.java",
                     "app/src/main/AndroidManifest.xml", ci.APP + "domain/snapshot/backup/ui/Sheet.kt",
                     ci.APP + "domain/app/detail/ui/ApkDetailActivity.kt", ci.APP + "data/monitor/NativeMaps.kt",
                     ci.APP + "domain/app/sync/Refresh.kt", "unknown"):
            with self.subTest(path=path):
                plan = ci.plan(PR, [*BENCH, HOME, path], "targeted")
                self.assertEqual(plan["profile"], "full")
                self.assertCountEqual([(row["api"], row["suite"]) for row in plan["matrix"]["include"]],
                                      [(29, "core"), (29, "detail"), (37, "core"), (37, "detail"), (37, "restore")])
        self.assertEqual(ci.plan(PR, [], "targeted")["profile"], "full")

    def test_rollout_and_union(self):
        for mode in ("shadow", "full", "invalid"):
            for paths in (BENCH, [HOME]):
                self.assertEqual(ci.plan(PR, paths, mode)["profile"], "full")
        self.assertEqual(ci.plan(PR, [HOME], "light")["profile"], "full")
        for paths in (BENCH, ["docs/overview.md"], [*BENCH, "README.md"]):
            self.assertEqual(ci.plan(PR, paths, "light")["matrix"], {"include": []})
        plan = ci.plan(PR, [HOME, MONITOR, *BENCH], "targeted")
        self.assertEqual(plan["profile"], "smoke,app-list,home,monitor,screenshot")
        self.assertEqual([r["api"] for r in plan["matrix"]["include"]], [37, 29])
        self.assertEqual(ci.plan(PR, [HOME], "targeted")["matrix"]["include"], [{"api": 37, "suite": "core"}])
        for filename in ("values-zh/strings.xml", "layout/header.xml"):
            plan = ci.plan(PR, ["app/src/main/res/" + filename], "targeted")
            self.assertIn("screenshot", plan["profile"])
            self.assertIn("build", ci.jobs(PR, plan["profile"]))

    def test_required_rejects_unexpected_skips_and_missing_matrix_rows(self):
        for event, profile in ((PR, "light"), (PR, "smoke,home,screenshot"), (PR, "full"),
                               ("schedule", "full"), ("workflow_dispatch", "full"), ("push", "full")):
            matrix = ci.schedule(event, profile)
            needs = {name: {"result": "success" if name in ci.jobs(event, profile) else "skipped", "outputs": {}}
                     for name in ("unit", "check", "android-core", "build")}
            needs["plan"] = {"result": "success", "outputs": {"profile": profile, "matrix": json.dumps(matrix)}}
            for row in matrix["include"]:
                needs["android-core"]["outputs"][f"{row['suite']}{row['api']}"] = "ok"
            if needs["build"]["result"] == "success":
                needs["build"]["outputs"] = {"foss": "ok", "market": "ok"}
            with contextlib.redirect_stdout(io.StringIO()):
                ci.verify(event, needs)
            for job, item in needs.items():
                for status in {"success", "failure", "skipped", "cancelled", ""} - {item["result"]}:
                    with patch.dict(item, result=status), self.assertRaises(ValueError):
                        ci.verify(event, needs)
                with self.assertRaises(ValueError):
                    ci.verify(event, {k: v for k, v in needs.items() if k != job})
            for job in ("android-core", "build"):
                for key in list(needs[job]["outputs"]):
                    with patch.dict(needs[job]["outputs"], {key: ""}), self.assertRaises(ValueError):
                        ci.verify(event, needs)
            with patch.dict(needs["plan"]["outputs"], matrix="{}"), self.assertRaises(ValueError):
                ci.verify(event, needs)
        for profile in ("", "smoke", "smoke,unknown", "smoke,screenshot,screenshot", "skip", "smoke,backup"):
            with self.assertRaises(ValueError):
                ci.schedule(PR, profile)


    def test_workflow_output_and_unavailable_diff(self):
        with tempfile.TemporaryDirectory() as tmp:
            output, summary = Path(tmp, "output"), Path(tmp, "summary")
            env = dict(GITHUB_EVENT_NAME=PR, GITHUB_SHA="c" * 40, BASE_SHA="a" * 40, HEAD_SHA="b" * 40,
                       GITHUB_OUTPUT=str(output), GITHUB_STEP_SUMMARY=str(summary))
            for changes, mode, expected in ((BENCH, "light", "light"), ([HOME], "shadow", "full"),
                                            ([HOME], "targeted", "smoke,app-list,home,screenshot"),
                                            (subprocess.CalledProcessError(1, "git"), "targeted", "full")):
                output.write_text("")
                summary.write_text("")
                with (patch.dict(os.environ, env, LC_PR_CI_MODE=mode), patch.object(sys, "argv", ["plan", "--ci"]),
                      patch.object(ci, "changed_paths", side_effect=[changes]) as diff):
                    ci.main()
                diff.assert_called_once_with(env["BASE_SHA"], env["HEAD_SHA"], env["GITHUB_SHA"])
                values = dict(line.split("=", 1) for line in output.read_text().splitlines())
                self.assertEqual(values["profile"], expected)
                self.assertEqual(json.loads(values["matrix"]), ci.schedule(PR, expected))
                self.assertIn("running: " + expected, summary.read_text())
                if expected == "full":
                    self.assertEqual(summary.read_text().count("fresh restore + cold read"), 2)
            for event in ("schedule", "workflow_dispatch", "push"):
                output.write_text("")
                with (patch.dict(os.environ, env, GITHUB_EVENT_NAME=event, LC_PR_CI_MODE="targeted"),
                      patch.object(sys, "argv", ["plan", "--ci"]), patch.object(ci, "changed_paths") as diff):
                    ci.main()
                diff.assert_not_called()
                self.assertIn("profile=full", output.read_text())
