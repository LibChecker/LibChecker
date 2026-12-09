import argparse
import json
import os
import shutil
from pathlib import Path

from read_apk_info import read_apk_info, verify_release_signature
from sync_latest_stable_metadata import RELEASES_NOTE_URL, pending_stable_updates
from write_assets_metadata import build_metadata


DOWNLOAD = "https://gh.absinthe.life/github.com/LibChecker"
CI_DOWNLOAD = f"{DOWNLOAD}/assets/raw/refs/heads/ci"


def release_metadata(info, foss, market, stable):
  version = info["versionName"]
  code = info["versionCode"]
  if stable:
    base = info["baseVersion"]
    prefix = f"{DOWNLOAD}/LibChecker/releases/download/{base}/LibChecker-{version}-{code}"
    foss_link = f"{prefix}-foss-release.apk"
    market_link = f"{prefix}-market-release.apk"
    version = base
  else:
    foss_link = f"{CI_DOWNLOAD}/app-release.apk"
    market_link = f"{CI_DOWNLOAD}/app-market-release.apk"

  return build_metadata(argparse.Namespace(
    version=version,
    version_code=code,
    target=info["targetSdk"],
    min=info["minSdk"],
    compile=info["compileSdk"],
    package_size=foss.stat().st_size,
    market_package_size=market.stat().st_size,
    link=foss_link,
    market_link=market_link,
    note=RELEASES_NOTE_URL if stable else None
  ))


def prepare_assets(artifacts, ci, main):
  foss, info = read_apk_info(artifacts / "foss", "foss")
  market, market_info = read_apk_info(artifacts / "market", "market")
  if info != market_info:
    raise ValueError("FOSS and Market release metadata differ")

  verify_release_signature(foss)
  verify_release_signature(market)
  snapshot = release_metadata(info, foss, market, stable=False)
  stable_paths = [ci / "stable.json", main / "stable.json"]
  if info["stable"]:
    updates = dict.fromkeys(stable_paths, release_metadata(info, foss, market, stable=True))
  else:
    sdk = argparse.Namespace(target=info["targetSdk"], min=info["minSdk"], compile=info["compileSdk"])
    updates = pending_stable_updates(stable_paths, sdk)

  shutil.copyfile(foss, ci / "app-release.apk")
  shutil.copyfile(market, ci / "app-market-release.apk")
  for directory in (ci, main):
    updates[directory / "ci.json"] = snapshot
  for path, metadata in updates.items():
    path.write_text(json.dumps(metadata, indent=2) + "\n")
  return market


if __name__ == "__main__":
  market = prepare_assets(Path("artifacts"), Path("assets-ci"), Path("assets-main"))
  if "GITHUB_OUTPUT" in os.environ:
    with open(os.environ["GITHUB_OUTPUT"], "a") as output:
      print(f"market_path={market}", file=output)
