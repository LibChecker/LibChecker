import argparse
import json
import os
import re
import subprocess
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path


# Certificate from the official 2.5.5.1 FOSS release. Both CI flavors use this key.
RELEASE_CERT_SHA256 = "b12e1cfbfe285849d6740018022eec2209feb28c2685df6f4d2f97dbde3b5775"
ANDROID = "{http://schemas.android.com/apk/res/android}"
UPDATE_PERMISSIONS = (
  "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
  "android.permission.REQUEST_INSTALL_PACKAGES"
)
UPDATE_RECEIVER = "com.absinthe.libchecker.data.app.update.AppUpdateInstallResultReceiver"


def verify_release_signature(apk):
  sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
  signer = "apksigner"
  if sdk:
    versions = [p for p in (Path(sdk) / "build-tools").iterdir()
                if re.fullmatch(r"\d+\.\d+\.\d+", p.name) and (p / "apksigner").is_file()]
    if not versions:
      raise ValueError("Android SDK has no apksigner")
    signer = max(versions, key=lambda p: tuple(map(int, p.name.split(".")))) / "apksigner"
  report = subprocess.check_output([signer, "verify", "--print-certs", apk], text=True)
  digests = re.findall(r"^(?:V\d+(?:\.\d+)? Signer:|Signer #\d+) certificate SHA-256 digest: (\w+)$",
                       report, re.MULTILINE)
  if {digest.lower() for digest in digests} != {RELEASE_CERT_SHA256}:
    raise ValueError(f"{apk}: unexpected release signing certificate")


def verify_manifest(manifest, info):
  sdk = manifest.find("uses-sdk")
  if sdk is None:
    raise ValueError("Missing uses-sdk")
  for element, attribute, key in (
    (manifest, "versionName", "versionName"),
    (manifest, "versionCode", "versionCode"),
    (manifest, "compileSdkVersion", "compileSdk"),
    (sdk, "minSdkVersion", "minSdk"),
    (sdk, "targetSdkVersion", "targetSdk")
  ):
    actual = element.get(ANDROID + attribute)
    if actual != str(info[key]):
      raise ValueError(f"{attribute}: expected {info[key]}, got {actual}")

  stable = info["stable"]
  if not isinstance(stable, bool):
    raise ValueError("Gradle stable flag must be a boolean")
  expect_updates = not stable
  if (".dev." in info["versionName"]) != expect_updates:
    raise ValueError("Version name disagrees with Gradle stable flag")
  prefix = info["baseVersion"] + ("." if stable else ".dev.")
  if not info["versionName"].startswith(prefix):
    raise ValueError("Unexpected base version")

  permissions = {node.get(ANDROID + "name") for node in manifest if node.tag.startswith("uses-permission")}
  receivers = set()
  for node in manifest.findall("application/receiver"):
    name = node.attrib[ANDROID + "name"]
    if name.startswith("."):
      name = manifest.attrib["package"] + name
    receivers.add(name)
  for name in UPDATE_PERMISSIONS:
    if (name in permissions) != expect_updates:
      raise ValueError(f"Unexpected self-update permission state for {name}, stable={stable}")
  if (UPDATE_RECEIVER in receivers) != expect_updates:
    raise ValueError(f"Unexpected self-update receiver state, stable={stable}")


def read_apk_info(directory, flavor, info_path=None):
  directory = Path(directory)
  info = json.loads((info_path or directory / "release-info.json").read_text())
  output = json.loads((directory / "output-metadata.json").read_text())
  if output["variantName"] != flavor + "Release":
    raise ValueError(f"Expected {flavor}Release in {directory}")
  if len(output["elements"]) != 1:
    raise ValueError(f"Expected one release APK in {directory}")
  element = output["elements"][0]
  filename = element["outputFile"]
  if not re.fullmatch(r"[A-Za-z0-9_.+-]+[.]apk", filename):
    raise ValueError(f"Invalid APK filename: {filename}")
  apk = directory / filename
  for key in ("versionName", "versionCode"):
    if element[key] != info[key]:
      raise ValueError(f"{apk}: AGP and Gradle disagree on {key}")

  sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
  analyzer = Path(sdk) / "cmdline-tools/latest/bin/apkanalyzer" if sdk else "apkanalyzer"
  manifest = ET.fromstring(subprocess.check_output([analyzer, "manifest", "print", apk]))
  package = manifest.get("package")
  if not package or package != output.get("applicationId"):
    raise ValueError(f"{apk}: manifest package {package!r} disagrees with AGP applicationId")
  channels = [
    node.get(ANDROID + "value")
    for node in manifest.findall("application/meta-data")
    if node.get(ANDROID + "name") == "channel"
  ]
  if channels != [flavor]:
    raise ValueError(f"{apk}: expected one channel {flavor!r}, found {channels}")
  verify_manifest(manifest, info)
  with zipfile.ZipFile(apk) as archive:
    if "kotlin-tooling-metadata.json" not in archive.namelist():
      raise ValueError(f"{apk}: missing Kotlin tooling metadata")
    metadata = json.loads(archive.read("kotlin-tooling-metadata.json"))
    if not metadata.get("buildPluginVersion"):
      raise ValueError(f"{apk}: missing Kotlin plugin version")
  return apk, info


def main():
  parser = argparse.ArgumentParser()
  parser.add_argument("directory", type=Path)
  parser.add_argument("flavor", choices=("foss", "market"))
  parser.add_argument("--info", type=Path)
  parser.add_argument("--publication", action="store_true")
  args = parser.parse_args()
  apk, info = read_apk_info(args.directory, args.flavor, args.info)
  if args.publication:
    verify_release_signature(apk)
  print(f"Verified {apk}, stable={info['stable']}")


if __name__ == "__main__":
  main()
