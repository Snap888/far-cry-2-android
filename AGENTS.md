# Far Cry 2 — Android Compatibility Port (`arm64-v8a`)

## Architecture
- **Engine**: Dunia Engine 1 (`FarCry2.exe` + `Dunia.dll` + `binkw32.dll` + `systemdetection.dll`, Win32 PE32 x86, PC Fortune's Edition `v1.03`).
- **Clean-Room Lazy JIT (`./build.sh --lazy`, default APK)**: Contains ZERO copyrighted game files or lifted code. Uses a clean-room Rust Cranelift x86-32 → ARM64/x86-64 Lazy JIT (`jit/` → `libacjit.a`) with persistent disk cache (`user/jit-cache/`), multi-DLL PE32 loader (`FarCry2.exe` @ `0x00400000`, `Dunia.dll` @ `0x10000000`, `binkw32.dll` @ `0x18000000`, `systemdetection.dll` @ `0x18100000`), and C++ EH3/EH4 support.
- **Graphics**: Direct3D 9 → DXVK Native 1.9.2b (`gfx/dxvk9/`, `gfx/d3d9/`) → Vulkan (`ANativeWindow` on Android, Xlib on Linux host). D3D10/DXGI/NVAPI return NULL so Dunia runs cleanly on D3D9.
- **Audio**: DARE / DirectSound 8 + EAX (`runtime/src/ac_dsound.c`) → AAudio on Android (timed software mixer on Linux host).
- **CRT / STL / D3DX9**: Clean-room `MSVCR80.dll` (207 functions + data imports, `runtime/src/fc2_msvcrt.c`), `MSVCP80.dll` (75 functions + MSVC8 SSO `basic_string` & `stringstream` vbtable layout, `runtime/src/fc2_msvcp80.c`), `d3dx9_38.dll` (15 functions including DDS texture/cubemap loading & shader input reflection, `runtime/src/fc2_d3dx9.c`), and Win32/DxDiag/CryptoAPI/GDI+/WinHTTP shims (`runtime/src/fc2_win32.c`).
- **Input**: DirectInput 8 (keyboard/mouse) + XInput 1.3 (controller + on-screen touch gamepad overlay).

## Layout
- `jit/` — Clean-room Rust Cranelift x86-32 → ARM64/x86-64 Lazy JIT (`iced-x86` + `cranelift-codegen`).
- `runtime/` — Portable Win32/CRT/STL/D3DX9/DirectSound/DirectInput/XInput guest runtime.
- `gfx/` — D3D9 COM bridge + DXVK Native 1.9.2b Android WSI.
- `host/` — Linux x86-64 debug host (`achost`, runs under Xvfb + Mesa lavapipe).
- `android/` — Android app (`ch.plum.fc2recomp`, `libfc2recomp.so`, SAF folder/ZIP importer, touch gamepad).
- `port/RECOMP_STATUS.md` — Verification ledger (separating host-verified vs device-verified).

## Repository Rules
- **Never commit copyrighted game files or build outputs**: `ref/`, `gen/`, `work/`, `third_party/`, `out/`, `*.apk`, `*.so`, `*.keystore` are gitignored.
- **Clean-tree audit**: Run `python3 tools/audit_clean_tree.py` before committing.
- **Build APK**: `./build.sh --lazy` builds `out/FarCry2-Android-<ver>-lazy.apk` (zero game files required).
