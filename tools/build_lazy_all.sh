#!/bin/sh
# Build the 100% clean-room Far Cry 2 Lazy JIT Android APK (ZERO copyrighted game files required).
# Produces:
#   out/FarCry2-Android-<version>-lazy.apk
#   out/SHA256SUMS.txt
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); cd "$ROOT"
PY=${PY:-python3}
SDK=${ANDROID_SDK:-/sdk}
NDK=${ANDROID_NDK:-$SDK/ndk/27.3.13750724}
CMAKE=${CMAKE:-$SDK/cmake/3.31.6/bin/cmake}
NINJA=${NINJA:-$SDK/cmake/3.31.6/bin/ninja}
JOBS=${JOBS:-$(nproc)}
DXVK_BACKEND=${DXVK_BACKEND:-192}
step() { echo; echo "=== $(date +%H:%M:%S) $*"; }

mkdir -p work out
step "1/5 clean-tree audit & third-party sources (DXVK + pcrecomp runtime headers)"
$PY tools/audit_clean_tree.py
sh tools/fetch_deps.sh

step "2/5 DXVK (Direct3D 9 -> Vulkan) for Android"
$PY gfx/dxvk9/prepare.py third_party/dxvk-native work/dxvk9-source
$PY gfx/dxvk9/shaders.py work/dxvk9-source

step "2b/5 stage and compile-check official DXVK 2.6.2 Android candidate"
sh tools/fetch_dxvk_262.sh "$ROOT/third_party/dxvk-2.6.2"
$PY gfx/dxvk9-modern/prepare.py "$ROOT/third_party/dxvk-2.6.2" "$ROOT/work/dxvk9-262-source"
$PY gfx/dxvk9-modern/shaders.py "$ROOT/work/dxvk9-262-source"

step "3/5 Rust clean-room x86-32 -> ARM64 Cranelift Lazy JIT (libacjit.a)"
export CARGO_HOME="${CARGO_HOME:-$ROOT/work/cargo}"
export CARGO_TARGET_DIR="$ROOT/work/jit-target"
export CC_aarch64_linux_android="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang"
export AR_aarch64_linux_android="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
(cd "$ROOT/jit" && cargo build --release --target aarch64-linux-android --lib)
JIT_LIB="$CARGO_TARGET_DIR/aarch64-linux-android/release/libacjit.a"

step "4/5 compiling clean-room libfc2recomp.so (AC_LAZY_JIT=ON, zero generated C)"
BD="$ROOT/work/build-android-lazy"
$CMAKE -S "$ROOT/android/native" -B "$BD" -G Ninja \
  -DCMAKE_MAKE_PROGRAM="$NINJA" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-29 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DAC_LAZY_JIT=ON \
  -DAC_BUILD_DXVK262=ON \
  -DAC_DXVK_BACKEND="$DXVK_BACKEND" \
  -DAC_JIT_LIB="$JIT_LIB" \
  -DDXVK_SOURCE="$ROOT/work/dxvk9-source" \
  -DDXVK262_SOURCE="$ROOT/work/dxvk9-262-source"
$NINJA -C "$BD" -j "$JOBS" ac_dxvk9_262
$NINJA -C "$BD" -j "$JOBS" fc2recomp
mkdir -p "$ROOT/android/app/src/main/jniLibs/arm64-v8a"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
  -o "$ROOT/android/app/src/main/jniLibs/arm64-v8a/libfc2recomp.so" \
  "$BD/libfc2recomp.so"
if [ -d "$BD/adrenotools" ]; then
  $NINJA -C "$BD" -j "$JOBS" main_hook file_redirect_hook gsl_alloc_hook hook_impl
  for h in libmain_hook.so libfile_redirect_hook.so libgsl_alloc_hook.so libhook_impl.so; do
    SRC=$(find "$BD/adrenotools" -name "$h" | head -n1)
    [ -n "$SRC" ] && "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded \
      -o "$ROOT/android/app/src/main/jniLibs/arm64-v8a/$h" "$SRC"
  done
fi
if [ -f "$ROOT/third_party/turnip/libvulkan_turnip.so" ]; then
  cp "$ROOT/third_party/turnip/libvulkan_turnip.so" \
    "$ROOT/android/app/src/main/jniLibs/arm64-v8a/libvulkan_turnip.so"
fi
ls -lh "$ROOT/android/app/src/main/jniLibs/arm64-v8a/"

step "5/5 APK + SHA-256"
echo "sdk.dir=$SDK" > android/local.properties
export GRADLE_USER_HOME="$ROOT/work/gradle" ANDROID_USER_HOME="$ROOT/work/android-user"
rm -rf android/app/build/outputs/apk android/app/build/intermediates/apk android/app/build/intermediates/incremental/packageDebug
(cd android && sh ./gradlew --no-daemon -q assembleDebug)
VER=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' android/app/build.gradle.kts)
APK="out/FarCry2-Android-$VER-lazy.apk"
cp android/app/build/outputs/apk/debug/app-debug.apk "$APK"
(cd out && sha256sum "$(basename "$APK")" > SHA256SUMS.txt)
ls -lh "$APK" out/SHA256SUMS.txt
cat out/SHA256SUMS.txt
