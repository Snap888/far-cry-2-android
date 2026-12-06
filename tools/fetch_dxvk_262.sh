#!/bin/sh
# Fetch the official upstream DXVK 2.6.2 source into an isolated work tree.
# The existing dxvk-native 1.9.2b dependency is not modified.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
DEST="${1:-$ROOT/third_party/dxvk-2.6.2}"
PIN="9d6f54a1ade20d1d27dd421024717a636f3d8c68"
if [ -d "$DEST/.git" ]; then
  ACTUAL=$(git -C "$DEST" rev-parse HEAD)
  if [ "$ACTUAL" = "$PIN" ]; then
    echo "DXVK 2.6.2 already present at $PIN"
    exit 0
  fi
  echo "Refusing to reuse $DEST at unexpected revision $ACTUAL" >&2
  exit 1
fi
mkdir -p "$(dirname "$DEST")"
git -c advice.detachedHead=false clone -q --depth 1 --recurse-submodules --shallow-submodules --branch v2.6.2 https://github.com/doitsujin/dxvk.git "$DEST"
ACTUAL=$(git -C "$DEST" rev-parse HEAD)
if [ "$ACTUAL" != "$PIN" ]; then
  echo "DXVK 2.6.2 pin mismatch: expected $PIN, got $ACTUAL" >&2
  exit 1
fi
echo "Fetched official DXVK 2.6.2 at $ACTUAL"
