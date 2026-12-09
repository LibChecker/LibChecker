import json
import os
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from prepare_release_assets import prepare_assets
from read_apk_info import (
  ANDROID, RELEASE_CERT_SHA256, UPDATE_PERMISSIONS, UPDATE_RECEIVER, read_apk_info,
  verify_manifest, verify_release_signature
)


@patch.dict(os.environ, {"ANDROID_HOME": "", "ANDROID_SDK_ROOT": ""})
class SignatureTest(unittest.TestCase):
  @patch("read_apk_info.subprocess.check_output")
  def test_accepts_verified_release_certificate_across_build_tools(self, verify):
    for signer in ("Signer #1", "V2 Signer:", "V3.0 Signer:"):
      verify.return_value = f"{signer} certificate SHA-256 digest: {RELEASE_CERT_SHA256}\n"
      verify_release_signature("app.apk")
      verify.assert_called_with(["apksigner", "verify", "--print-certs", "app.apk"], text=True)

  @patch("read_apk_info.subprocess.check_output")
  def test_rejects_unknown_extra_missing_and_invalid_signatures(self, verify):
    official = f"Signer #1 certificate SHA-256 digest: {RELEASE_CERT_SHA256}\n"
    other = "Signer #2 certificate SHA-256 digest: " + "0" * 64
    for report in ("", other, official + other):
      verify.return_value = report
      with self.assertRaisesRegex(ValueError, "certificate"):
        verify_release_signature("app.apk")
    verify.side_effect = subprocess.CalledProcessError(1, "apksigner")
    with self.assertRaises(subprocess.CalledProcessError):
      verify_release_signature("app.apk")


class ReleaseTest(unittest.TestCase):
  def setUp(self):
    temp = tempfile.TemporaryDirectory()
    self.addCleanup(temp.cleanup)
    self.root = Path(temp.name)
    self.ci = self.root / "ci"
    self.main = self.root / "main"
    self.ci.mkdir()
    self.main.mkdir()
    analyzer = patch("read_apk_info.subprocess.check_output")
    self.analyze = analyzer.start()
    self.addCleanup(analyzer.stop)
    signatures = patch("prepare_release_assets.verify_release_signature")
    self.verify_signature = signatures.start()
    self.addCleanup(signatures.stop)
    self.build(stable=False)

  def build(self, stable):
    version = "2.5.5.abcdef0" if stable else "2.5.5.dev.abcdef0"
    self.info = dict(baseVersion="2.5.5", versionName=version, versionCode=2703,
                     minSdk=26, targetSdk=37, compileSdk=37, stable=stable)
    manifest = ET.Element("manifest", {"package": "com.absinthe.libchecker",
                                      ANDROID + "versionName": version, ANDROID + "versionCode": "2703",
                                      ANDROID + "compileSdkVersion": "37"})
    ET.SubElement(manifest, "uses-sdk", {ANDROID + "minSdkVersion": "26", ANDROID + "targetSdkVersion": "37"})
    app = ET.SubElement(manifest, "application")
    if not stable:
      for name in UPDATE_PERMISSIONS:
        ET.SubElement(manifest, "uses-permission", {ANDROID + "name": name})
      ET.SubElement(app, "receiver", {ANDROID + "name": UPDATE_RECEIVER})
    channel = ET.SubElement(app, "meta-data", {ANDROID + "name": "channel"})
    self.manifests = {}
    self.analyze.side_effect = lambda command: self.manifests[Path(command[-1]).parent.name]
    for flavor in ("foss", "market"):
      channel.set(ANDROID + "value", flavor)
      self.manifests[flavor] = ET.tostring(manifest)
      directory = self.root / flavor
      directory.mkdir(exist_ok=True)
      (directory / "release-info.json").write_text(json.dumps(self.info))
      element = dict(versionName=version, versionCode=2703, outputFile="app.apk")
      (directory / "output-metadata.json").write_text(json.dumps(dict(
        applicationId="com.absinthe.libchecker", variantName=flavor + "Release", elements=[element]
      )))
      with zipfile.ZipFile(directory / "app.apk", "w") as apk:
        apk.writestr("kotlin-tooling-metadata.json", '{"buildPluginVersion":"2.5.0"}')

  def test_wrong_market_signature_stops_before_writing(self):
    self.build(stable=True)
    self.verify_signature.side_effect = [None, ValueError("unexpected release signing certificate")]
    with self.assertRaisesRegex(ValueError, "certificate"):
      prepare_assets(self.root, self.ci, self.main)
    self.assertEqual(list(self.ci.iterdir()), [])
    self.assertEqual(list(self.main.iterdir()), [])

  def test_rejects_swapped_apks_with_matching_sidecars_before_publication(self):
    for stable in (False, True):
      self.build(stable)
      self.manifests["foss"], self.manifests["market"] = self.manifests["market"], self.manifests["foss"]
      for flavor in ("foss", "market"):
        with self.subTest(stable=stable, flavor=flavor), self.assertRaisesRegex(ValueError, "channel"):
          read_apk_info(self.root / flavor, flavor)
      with patch("sync_latest_stable_metadata.load_json_url") as fetch:
        with self.assertRaisesRegex(ValueError, "channel"):
          prepare_assets(self.root, self.ci, self.main)
        fetch.assert_not_called()
      self.assertEqual(list(self.ci.iterdir()), [])
      self.assertEqual(list(self.main.iterdir()), [])

  def test_rejects_missing_duplicate_channel_and_wrong_package(self):
    original = self.manifests["foss"]
    for case in ("missing", "duplicate", "package"):
      manifest = ET.fromstring(original)
      app = manifest.find("application")
      channel = app.find("meta-data")
      if case == "missing":
        app.remove(channel)
      elif case == "duplicate":
        app.append(channel)
      else:
        manifest.set("package", "com.absinthe.libchecker.debug")
      self.manifests["foss"] = ET.tostring(manifest)
      with self.subTest(case=case), self.assertRaisesRegex(ValueError, "channel|package"):
        read_apk_info(self.root / "foss", "foss")

  def test_rejects_missing_dev_entries_and_unexpected_stable_entries(self):
    dev = ET.fromstring(self.manifests["foss"])
    for parent, tag in ((dev, "uses-permission"), (dev.find("application"), "receiver")):
      for node in parent.findall(tag):
        parent.remove(node)
        with self.assertRaises(ValueError):
          verify_manifest(dev, self.info)
        parent.append(node)
    self.build(stable=True)
    manifest = ET.fromstring(self.manifests["foss"])
    for tag, name in [("uses-permission", n) for n in UPDATE_PERMISSIONS] + [("receiver", UPDATE_RECEIVER)]:
      parent = manifest if tag == "uses-permission" else manifest.find("application")
      node = ET.SubElement(parent, tag, {ANDROID + "name": name})
      with self.assertRaises(ValueError):
        verify_manifest(manifest, self.info)
      parent.remove(node)

  def test_rejects_wrong_variant_sdk_version_and_missing_tooling_metadata(self):
    directory = self.root / "foss"
    with self.assertRaises(ValueError):
      read_apk_info(directory, "market")
    for key, value in (("minSdk", 27), ("versionCode", 1), ("stable", True)):
      with self.assertRaises(ValueError):
        verify_manifest(ET.fromstring(self.manifests["foss"]), dict(self.info, **{key: value}))
    with zipfile.ZipFile(directory / "app.apk", "w"):
      pass
    with self.assertRaisesRegex(ValueError, "missing Kotlin tooling metadata"):
      read_apk_info(directory, "foss")

  @patch("sync_latest_stable_metadata.load_json_url", side_effect=OSError("offline"))
  def test_release_lookup_failure_leaves_both_branches_untouched(self, fetch):
    with self.assertRaisesRegex(OSError, "offline"):
      prepare_assets(self.root, self.ci, self.main)
    fetch.assert_called_once()
    self.assertEqual(list(self.ci.iterdir()), [])
    self.assertEqual(list(self.main.iterdir()), [])

  @patch("sync_latest_stable_metadata.load_json_url")
  def test_stable_pair_generates_matching_links_without_network(self, fetch):
    self.build(stable=True)
    prepare_assets(self.root, self.ci, self.main)
    fetch.assert_not_called()
    for name in ("ci.json", "stable.json"):
      self.assertEqual((self.ci / name).read_bytes(), (self.main / name).read_bytes())
    stable = json.loads((self.ci / "stable.json").read_text())
    self.assertEqual(stable["app"]["version"], "2.5.5")
    self.assertTrue(stable["flavors"]["market"]["link"].endswith(
      "/2.5.5/LibChecker-2.5.5.abcdef0-2703-market-release.apk"))
    self.assertTrue((self.ci / "app-market-release.apk").is_file())
    self.assertFalse((self.main / "app-market-release.apk").exists())

  @patch("sync_latest_stable_metadata.load_json_url")
  def test_dev_fetches_once_and_preserves_matching_branch(self, fetch):
    fetch.return_value = {"tag_name": "2.5.4", "assets": [
      {"name": "LibChecker-2.5.4.abc-2700-foss-release.apk", "size": 10, "browser_download_url": "old"}
    ]}
    previous = '{"app":{"version":"2.5.4","extra":{"min":24}}}'
    (self.main / "stable.json").write_text(previous)
    prepare_assets(self.root, self.ci, self.main)
    fetch.assert_called_once()
    self.assertEqual((self.main / "stable.json").read_text(), previous)
    self.assertEqual(json.loads((self.ci / "stable.json").read_text())["app"]["link"], "old")
    self.assertEqual((self.ci / "ci.json").read_bytes(), (self.main / "ci.json").read_bytes())

  @patch("prepare_release_assets.read_apk_info")
  def test_mismatched_pair_stops_before_writing(self, read):
    read.side_effect = [(None, self.info), (None, dict(self.info, versionCode=2704))]
    with self.assertRaisesRegex(ValueError, "metadata differ"):
      prepare_assets(self.root, self.ci, self.main)
    self.assertEqual(list(self.ci.iterdir()), [])
    self.assertEqual(list(self.main.iterdir()), [])


if __name__ == "__main__":
  unittest.main()
