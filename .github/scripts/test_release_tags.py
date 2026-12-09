"""Exercise the real Gradle version resolver without touching checkout refs or outputs."""
import json
import os
import shutil
import subprocess
import tempfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]


def check_tags(project):
  for pattern in ("*.gradle.kts", "*/build.gradle.kts", "build-logic/settings.gradle.kts",
                  "gradle.properties", "build-logic/gradle.properties", "local.properties"):
    for source in ROOT.glob(pattern):
      target = project / source.relative_to(ROOT)
      target.parent.mkdir(parents=True, exist_ok=True)
      shutil.copyfile(source, target)
  for path in ("gradle", "build-logic/src"):
    shutil.copytree(ROOT / path, project / path)

  # Never inherit a caller's repository or signing hooks when creating fixture tags.
  env = {key: value for key, value in os.environ.items() if not key.startswith("GIT_")}
  env["GIT_CONFIG_GLOBAL"] = os.devnull
  env["GIT_CONFIG_NOSYSTEM"] = "1"

  def git(*args):
    subprocess.run(["git", *args], cwd=project, env=env, check=True)

  def build(stable, tag=None, rejected=False):
    command = [str(ROOT / "gradlew"), "-q", "--no-scan", ":app:writeReleaseInfo"]
    if tag:
      command.append(f"-PpublicationTag={tag}")
    result = subprocess.run(command, cwd=project, env=env, capture_output=True, text=True)
    if rejected:
      if result.returncode == 0 or "must match" not in result.stderr:
        raise AssertionError(f"Expected publication rejection for {tag}: {result.stderr}")
      return
    if result.returncode:
      raise RuntimeError(result.stdout + result.stderr)
    info = json.loads((project / "app/build/outputs/release-info.json").read_text())
    if info["stable"] is not stable or (".dev." in info["versionName"]) == stable:
      raise AssertionError(info)
    return info["baseVersion"]

  git("init", "-q")
  git("config", "user.name", "Release test")
  git("config", "user.email", "test@example.org")
  git("commit", "--allow-empty", "-qm", "Initial")
  version = build(False)
  git("tag", version)
  build(True)
  build(True, version)
  git("commit", "--allow-empty", "-qm", "After release")
  build(False)
  build(False, version, rejected=True)
  git("tag", "-f", "-a", version, "-m", "Annotated release")
  build(True, version)
  build(False, version + ".1", rejected=True)


if __name__ == "__main__":
  with tempfile.TemporaryDirectory() as directory:
    check_tags(Path(directory))
