# Far Cry 2 Android Port — Status & Evidence

## Target Build
- PC Fortune's Edition (`v1.03`, Steam AppID `19900`, DRM-free PE32 x86):
  - `bin/FarCry2.exe` (28,296 B, ImageBase `0x00400000`, entry `0x004014EC`)
  - `bin/Dunia.dll` (20,183,176 B, ImageBase `0x10000000`, 637 imports, 404 exports)
  - `bin/binkw32.dll` (171,520 B, ImageBase `0x18000000`, 91 imports, 71 exports)
  - `bin/systemdetection.dll` (275,080 B, relocated to `0x18100000`, 5,352 relocations, 2 exports)

## Runtime Subsystems Implemented
- **Multi-DLL PE32 Loader & Data Imports (`runtime/src/loader.c`, `core.c`, `k32_core.c`)**: Maps `FarCry2.exe`, `binkw32.dll`, `systemdetection.dll`, and `Dunia.dll` simultaneously with inter-module export binding, PE data import resolution (`_acmdln`, `_adjust_fdiv`, `__sys_nerr`, `std::string::npos`), and multi-module `.rsrc` resource lookup (`FindResourceA/W`, `LoadResource`, `GetModuleHandleExA`).
- **Clean-Room `MSVCR80.dll` (`runtime/src/fc2_msvcrt.c`)**: All 207 CRT imports (allocator, guest-varargs `vsnprintf`/`vsnwprintf`/`vsscanf`, stdio/fd file I/O, x87 `_CI*` and SSE2 `__libm_sse2_*` math, `qsort`, `std::exception`, `_beginthreadex`, time64).
- **Clean-Room `MSVCP80.dll` (`runtime/src/fc2_msvcp80.c`)**: All 75 MSVC 8.0 STL imports (`basic_string<char/uint16>` 28-byte SSO layout, `char_traits`, `basic_ostringstream`/`basic_istringstream`/`basic_stringstream` with MSVC virtual-base vbtable layout).
- **Clean-Room `d3dx9_38.dll` (`runtime/src/fc2_d3dx9.c`)**: All 15 D3DX9 imports (matrix/plane math, `D3DXGetShaderInputSemantics`, DDS texture/cubemap loader, surface copy/fill/filter, SH cubemap projection).
- **Win32 / DxDiag / Audio / D3D9 (`runtime/src/fc2_win32.c`, `misc.c`, `gfx/d3d9/`)**: `IDxDiagProvider`/`IDxDiagContainer`, `IStream` (`CreateStreamOnHGlobal`), `IDirect3DSwapChain9::GetPresentParameters`, `EAXDirectSoundCreate8`, CryptoAPI, GDI+/DbgHelp/WinHTTP/Secur32/Crypt32 offline shims, and `Mnemonic::Int3` non-fatal handling in `jit/src/lower.rs`.

## Host Verification (Linux x86-64, Xvfb + Mesa Lavapipe)
- **Boot #11 (`work/boot11.log`)**: 0 missing imports, 0 crashes. Bink intro movies decode and play at **124–138 fps** with DirectSound audio (`mix peak 0.906`); Main Menu (`HAUPTMENÜ`, `V 1.03`), Story Mode, and Difficulty select render cleanly at **58–60 fps** with full menu music (`mix peak 0.559`) and keyboard input (`docs/images/menu.jpg`).
- **Boot #12–#14 (`work/boot12.log`, `work/boot14.log`)**: Advances through Character Select (`Marty Alencar`, `docs/images/charselect.jpg`), mounts `worlds.dat` (2.6 GB) + `worlds_german.dat` + DLC packs (`dlc1`, `dlc_jungle`), compiles cubemaps and 3D skinned meshes, exits `LoadingScreen`, and renders **live real-time 3D open-world Africa gameplay** (opening jeep drive to Pala with animated driver, acacia trees, savanna grass, lighting, and German subtitles: `docs/images/jeep-3d-1.jpg`, `docs/images/jeep-3d-2.jpg`) at **11.7–14.3 fps on CPU Mesa lavapipe** with **18 simultaneous DirectSound 3D audio voices** (`mix peak 0.830`), 0 crashes.

## Android Build & Device Verification (`arm64-v8a`)
- **APK (`v0.1.1`)**: `out/FarCry2-Android-0.1.1-lazy.apk` (package `ch.plum.fc2recomp`, `versionCode = 2`, `versionName = 0.1.1`, `minSdk = 29`, `targetSdk = 35`, 16 KB page-aligned `libfc2recomp.so`, Lazy JIT, zero copyrighted game files).
- **Verified on Samsung Galaxy Tab S8 Ultra (`SM-X900`, Snapdragon 8 Gen 1 / Adreno 730, Qualcomm Vulkan 1.1.128 driver `512.615.98`, Android 16, `2960x1848`)**:
  - **Clean boot & JIT cache**: All 4 PE modules (`FarCry2.exe`, `binkw32.dll`, `systemdetection.dll`, `Dunia.dll`) load with 0 missing imports and 0 crashes; 32,768+ functions JIT-compiled on ARM64 and persisted to `user/jit-cache/` (warm boot to Main Menu in ~6 s).
  - **Adreno 730 `USCALED`/`SSCALED` vertex format fix (`gfx/dxvk9/prepare.py`, `v0.1.1`)**: Probing Adreno 730 via `vkGetPhysicalDeviceFormatProperties` showed `VK_FORMAT_FEATURE_VERTEX_BUFFER_BIT = 0` for `VK_FORMAT_R8G8B8A8_USCALED` (`UBYTE4`), `VK_FORMAT_R16G16_SSCALED` (`SHORT2`), `VK_FORMAT_R16G16B16A16_SSCALED` (`SHORT4`), and `VK_FORMAT_A2B10G10R10_USCALED_PACK32` (`UDEC3`). Because Dunia encodes terrain/mesh positions with `UBYTE4` and UVs/tangents with `SHORT2`/`SHORT4`, all opaque terrain, jeep, driver, and building geometry was invisible in `v0.1.0`. Fixed cleanly in DXVK (`gfx/dxvk9/prepare.py`) by falling back to mandatory `UNORM`/`SNORM` formats with a new VS specialization constant (`D3D9SpecConstantId::VertexInputScaledMask = 11`, 2 bits/slot) that rescales and `OpRound`s inputs in `DxsoCompiler::emitInputSetup()`. Also enabled `d3d9.invariantPosition = True` by default in `android/native/jni_main.c`.
  - **Visual & gameplay results (`docs/images/tabs8-menu.jpg`, `tabs8-loading.jpg`, `tabs8-jeep-3d.jpg`)**:
    - Main Menu (`V 1.03`, `HAUPTMENÜ`), Story Mode, Character Select (`Marty Alencar`), and 3D Loading Screen render crisp and artifact-free at **30.0 fps locked** (`108.5 fps` unlocked at 1280×720).
    - Live 3D open-world Africa opening jeep drive to Pala renders with full opaque terrain, dirt road, savannah grass, watchtower, distant lake, animated driver, jeep dashboard/roll cage, trees, sun, and German subtitles (`docs/images/tabs8-jeep-3d.jpg`) at **5–9 fps** (`111–200 ms` CPU+D3D per frame under Lazy JIT on Snapdragon 8 Gen 1; `Present` `0.2–0.4 ms`), with **17–21 active DirectSound8 voices** (`mix peak 0.61–1.49` via AAudio).
  - **Known remaining hardware issues on Adreno 730**:
    - **Bink title background video**: Shows green/cyan macroblocks behind the `"Press Any Key"` prompt under ARM64 Lazy JIT (`binkw32.dll`); Main Menu and 3D gameplay are unaffected.
    - **Intermittent Adreno 730 tile-wrap glitch**: Some 3D frames on stock Qualcomm driver `512.615.98` show brief 32-px checkerboard / half-width shifted tile bands (similar to the Adreno 512.x driver issue observed on Adreno 830); setting `1280x720` + `Quality="low"` improves frame pacing.
