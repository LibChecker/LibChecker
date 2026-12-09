import os
import subprocess
import tempfile
import unittest
from pathlib import Path


PUBLISH = Path(__file__).resolve().parents[1] / "publish_assets.sh"


class PublishAssetsTest(unittest.TestCase):
  def setUp(self):
    temp = tempfile.TemporaryDirectory()
    self.addCleanup(temp.cleanup)
    self.root = Path(temp.name)
    self.remote = self.root / "remote.git"
    self.main = self.root / "assets-main"
    self.ci = self.root / "assets-ci"
    self.env = dict(os.environ, LC_ALL="C", GIT_ALLOW_PROTOCOL="file", GIT_CONFIG_GLOBAL=os.devnull,
                    GIT_CONFIG_NOSYSTEM="1", GIT_AUTHOR_NAME="Test", GIT_COMMITTER_NAME="Test",
                    GIT_AUTHOR_EMAIL="test@example.org", GIT_COMMITTER_EMAIL="test@example.org")
    self.git(self.root, "init", "--bare", str(self.remote))
    seed = self.root / "seed"
    self.git(self.root, "init", "-b", "main", str(seed))
    (seed / "ci.json").write_text("historical")
    self.git(seed, "add", "ci.json")
    self.git(seed, "commit", "-m", "Initial metadata")
    self.git(seed, "commit", "--allow-empty", "-m", "Latest metadata")
    self.git(seed, "switch", "-c", "ci")
    self.git(seed, "commit", "--allow-empty", "-m", "Previous APK")
    self.git(seed, "commit", "--allow-empty", "-m", "Latest APK")
    self.git(seed, "push", str(self.remote), "main", "ci")
    self.git(self.root, "clone", "--depth=1", "-b", "main", self.remote.as_uri(), str(self.main))
    subprocess.run(["bash", str(PUBLISH.with_name("prepare_assets_worktree.sh"))],
                   cwd=self.root, env=self.env, capture_output=True, check=True)
    for directory in (self.main, self.ci):
      for name in ("ci.json", "stable.json"):
        (directory / name).write_text("{}")
    for name in ("app-release.apk", "app-market-release.apk"):
      (self.ci / name).write_bytes(b"apk")

  def git(self, cwd, *args):
    return subprocess.check_output(["git", *args], cwd=cwd, env=self.env,
                                   stderr=subprocess.STDOUT, text=True).strip()

  def refs(self):
    return tuple(self.git(self.remote, "rev-parse", branch) for branch in ("ci", "main"))

  def publish(self, success=True):
    result = subprocess.run(["bash", str(PUBLISH)], cwd=self.root, env=self.env,
                            capture_output=True, text=True)
    self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
    return result.stderr

  def test_checkout_has_local_chart_history_and_only_latest_ci_commit(self):
    self.assertEqual(self.git(self.main, "show", "HEAD~1:ci.json"), "historical")
    self.assertEqual(self.git(self.ci, "rev-list", "--count", "HEAD"), "1")

  def test_publishes_both_branches_and_retries_without_extra_commits(self):
    (self.main / "apk-size-history-light.svg").write_text("<svg/>")
    self.publish()
    self.assertEqual(self.refs(), tuple(self.git(p, "rev-parse", "HEAD") for p in (self.ci, self.main)))
    self.assertEqual(self.git(self.remote, "show", "ci:app-release.apk"), "apk")
    self.assertEqual(self.git(self.remote, "show", "main:apk-size-history-light.svg"), "<svg/>")
    before = self.refs()
    self.publish()
    self.assertEqual(self.refs(), before)
    (self.ci / "app-release.apk").write_bytes(b"updated")
    self.publish()
    self.assertNotEqual(self.refs()[0], before[0])
    self.assertEqual(self.refs()[1], before[1])
    before = self.refs()
    (self.main / "apk-size-history-dark.svg").write_text("<svg/>")
    self.publish()
    self.assertEqual(self.refs()[0], before[0])
    self.assertNotEqual(self.refs()[1], before[1])

  def test_concurrent_main_update_keeps_both_remote_refs_intact(self):
    other = self.root / "other"
    self.git(self.root, "clone", "-b", "main", str(self.remote), str(other))
    self.git(other, "commit", "--allow-empty", "-m", "Concurrent update")
    self.git(other, "push", "origin", "main")
    before = self.refs()
    self.assertIn("rejected", self.publish(success=False))
    self.assertEqual(self.refs(), before)

  def test_server_rejection_rolls_back_entire_push(self):
    hook = self.remote / "hooks/update"
    hook.write_text('#!/bin/sh\n[ "$1" != refs/heads/main ]\n')
    hook.chmod(0o755)
    before = self.refs()
    self.assertIn("rejected", self.publish(success=False))
    self.assertEqual(self.refs(), before)
    hook.chmod(0o644)
    self.publish()
    self.assertTrue(all(old != new for old, new in zip(before, self.refs())))


if __name__ == "__main__":
  unittest.main()
