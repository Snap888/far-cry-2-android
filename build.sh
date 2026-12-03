#!/bin/sh
# Builds the clean-room Far Cry 2 Android Lazy JIT APK in Docker (zero game files needed):
#   ./build.sh --lazy
# Result: out/FarCry2-Android-<version>-lazy.apk
set -e
cd "$(dirname "$0")"
docker build --platform linux/amd64 -t fc2-build build
mkdir -p work/home
docker run --rm --platform linux/amd64 -u "$(id -u):$(id -g)" -e HOME=/w/work/home \
  ${JOBS:+-e JOBS=$JOBS} \
  -v "$PWD:/w" fc2-build sh /w/tools/build_lazy_all.sh
