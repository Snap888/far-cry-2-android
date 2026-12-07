# Far Cry 2 — Android Port (`arm64-v8a`)

*[Deutsche Version](README.de.md)*

Clean-room **Dual-Mode** Android (`arm64-v8a`) compatibility port of **Far Cry 2** (PC Fortune's Edition v1.03, Dunia Engine): **Prebuilt Clean-Room Lazy-JIT APK** + **Reproducible Self-Build ARM64 AOT Path (with Lazy-JIT fallback)**.

- **Zero copyrighted game files in the APK or repository**: Bring your own PC installation of Far Cry 2 (`bin/` + `Data_Win32/`, ~3.5 GB) and import it via the built-in folder or ZIP picker.
- **Dual-Mode Execution (Lazy JIT + Self-Build AOT):**
  - **Prebuilt Clean-Room Lazy JIT (`./build.sh --lazy`):** Compiles x86-32 functions from `FarCry2.exe`, `Dunia.dll`, `binkw32.dll`, and `systemdetection.dll` on-device to native ARM64 via Cranelift (`jit/`) with a persistent ASLR-safe on-disk cache (`user/jit-cache/`). Zero lifted game code in the APK.
  - **Self-Build AOT (`./build.sh "/path/to/Far Cry 2"`):** Cross-compiles all four PC PE32 modules ahead of time on your PC via Cranelift (`fc2-aot`) into native ARM64 machine code embedded in `libfc2recomp.so`, eliminating first-run JIT compilation stutter while keeping automatic **Lazy-JIT fallback** for any unharvested/dynamic target.
- **Direct3D 9 → Vulkan**: DXVK Native 1.9.2b (`gfx/dxvk9/`, `gfx/d3d9/`) with bundled Mesa Turnip + custom Vulkan driver import (`.zip`/`.so`).
- **DirectSound 8 → AAudio**: Full DARE multi-voice 3D audio + Bink video playback.
- **Controls**: Hardware XInput/Bluetooth gamepads, keyboard/mouse, and built-in FPS touch gamepad overlay.

## Screenshots

| Main Menu (`V 1.03`) | Character Select |
|---|---|
| ![Main Menu](docs/images/menu.jpg) | ![Character Select](docs/images/charselect.jpg) |

| Real-Time 3D Opening (Africa Jeep Ride) | Real-Time 3D Opening (Pala Drive) |
|---|---|
| ![3D Gameplay 1](docs/images/jeep-3d-1.jpg) | ![3D Gameplay 2](docs/images/jeep-3d-2.jpg) |

## Building the APK (Dual-Mode)

Requires Docker (Linux, macOS, or Windows via WSL2 / Git Bash).

### Option A: Clean-Room Lazy JIT APK (zero game files needed at build time)

```sh
./build.sh --lazy
```

Produces `out/FarCry2-Android-<version>-lazy.apk` + `out/SHA256SUMS.txt` (`0` game-derived symbols or bytes).

### Option B: Self-Build AOT APK (with Lazy-JIT fallback, from your own PC copy)

Pass your PC Far Cry 2 installation folder (containing `bin/FarCry2.exe`, `Dunia.dll`, `binkw32.dll`, `systemdetection.dll`) or a ZIP archive of it. Your game files are mounted read-only inside Docker and never modified or committed:

```sh
./build.sh "/path/to/Far Cry 2"
# or from a ZIP archive:
./build.sh "/path/to/FarCry2.zip"
```

On Windows (WSL2), pass the `/mnt/c/...` path inside your WSL2 shell (for example `./build.sh "/mnt/c/GOG Games/Far Cry 2"`).

`tools/build_all.sh` builds `fc2-aot`, cross-compiles the x86-32 modules to native ARM64 (`work/aot/fc2_aot_arm64.bin`), links the AOT bundle into `libfc2recomp.so` alongside the Lazy-JIT fallback, and produces `out/FarCry2-Android-<version>-aot.apk` + `out/SHA256SUMS.txt`. Lower RAM? Use `JOBS=4 ./build.sh ...`.

## Importing Your PC Game Copy

1. Install the APK on your Android (`arm64-v8a`, Android 10+ / Vulkan 1.1+) device.
2. Tap **Import Game Data** and pick your PC `Far Cry 2` folder (containing `bin/FarCry2.exe` and `Data_Win32/`) or a ZIP archive of it.
3. Tap **Play** — in Lazy-JIT mode, the first launch warms the on-device JIT cache; in Self-Build AOT mode, precompiled ARM64 functions load immediately on startup with Lazy-JIT fallback for any unharvested target.

## License

See [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
