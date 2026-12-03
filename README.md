# Far Cry 2 — Android Port (`arm64-v8a`)

Clean-room Android (`arm64-v8a`) compatibility port of **Far Cry 2** (PC Fortune's Edition v1.03, Dunia Engine).

- **Zero copyrighted game files in the APK or repository**: Bring your own PC installation of Far Cry 2 (`bin/` + `Data_Win32/`, ~3.5 GB) and import it via the built-in folder or ZIP picker.
- **Clean-room Lazy JIT**: Compiles x86-32 functions from `FarCry2.exe`, `Dunia.dll`, `binkw32.dll`, and `systemdetection.dll` on-device to native ARM64 via Cranelift (`jit/`) with a persistent on-disk cache (`user/jit-cache/`).
- **Direct3D 9 → Vulkan**: DXVK Native 1.9.2b (`gfx/dxvk9/`, `gfx/d3d9/`) with 16x anisotropic filtering.
- **DirectSound 8 → AAudio**: Full DARE multi-voice 3D audio + Bink video playback.
- **Controls**: Hardware XInput gamepads, keyboard/mouse, and built-in touch gamepad overlay.

## Screenshots (Host Linux x86-64, Xvfb + Mesa Lavapipe)

| Main Menu (`V 1.03`) | Character Select |
|---|---|
| ![Main Menu](docs/images/menu.jpg) | ![Character Select](docs/images/charselect.jpg) |

| Real-Time 3D Opening (Africa Jeep Ride) | Real-Time 3D Opening (Pala Drive) |
|---|---|
| ![3D Gameplay 1](docs/images/jeep-3d-1.jpg) | ![3D Gameplay 2](docs/images/jeep-3d-2.jpg) |

## Building the APK

```sh
./build.sh --lazy
```

Produces `out/FarCry2-Android-0.1.0-lazy.apk` (clean-room, zero game files needed).

## Importing Your PC Game Copy

1. Install the APK on your Android (`arm64-v8a`, Android 10+ / Vulkan 1.1+) device.
2. Tap **Import Game Data** and pick your PC `Far Cry 2` folder (containing `bin/FarCry2.exe` and `Data_Win32/`) or a ZIP archive of it.
3. Tap **Play** — first launch warms the on-device JIT cache; subsequent launches load directly from cache.
