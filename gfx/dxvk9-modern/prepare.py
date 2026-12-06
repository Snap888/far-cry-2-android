"""Stage official DXVK 2.6.2 without modifying the stable 1.9.2b source tree.

Android/ARM64 patches are intentionally applied in a later, separately reviewed
step. This script only verifies provenance and creates an immutable source snapshot.
"""
import argparse
import pathlib
import shutil
import subprocess

PIN = "9d6f54a1ade20d1d27dd421024717a636f3d8c68"
parser = argparse.ArgumentParser()
parser.add_argument("source", type=pathlib.Path)
parser.add_argument("output", type=pathlib.Path)
args = parser.parse_args()

revision = subprocess.check_output(
    ["git", "-C", str(args.source), "rev-parse", "HEAD"], text=True
).strip()
if revision != PIN:
    raise SystemExit(f"Unexpected DXVK 2.6.2 revision: {revision}")

args.output.mkdir(parents=True, exist_ok=True)
for directory in ("src", "include"):
    shutil.copytree(args.source / directory, args.output / directory, dirs_exist_ok=True)
shutil.copy2(args.source / "LICENSE", args.output / "LICENSE")
(args.output / "PINNED_REVISION").write_text(PIN + "\n")
(args.output / "UPSTREAM_VERSION").write_text("2.6.2\n")
print("Staged official DXVK 2.6.2 " + PIN)
