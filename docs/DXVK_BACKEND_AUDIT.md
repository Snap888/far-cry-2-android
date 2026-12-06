# DXVK Backend and 1.9.2b Optimization Audit

Date: 2026-12-06
Working branch: `feature/dxvk-modern-backends-and-192-optimization`
Base commit: `cb2a779e5b4e38a275535248055e6cd7ef6c0b47`

## Scope and safety rules

- Keep the current Android ARM64 DXVK Native 1.9.2b backend buildable and selectable as the fallback.
- Do not replace the pinned backend until a candidate builds, links, starts the game, renders correctly, and survives a repeatable gameplay benchmark.
- Treat upstream DXVK release binaries as references only. The project embeds a static native D3D9 backend with a custom Android WSI and runtime-selected Vulkan loader; Windows DLL archives are not drop-in replacements.
- No performance claim is accepted without before/after measurements on the same device, driver, game scene, resolution, and thermal state.

## Initial repository findings

### Existing 1.9.2b integration

- `gfx/dxvk9/prepare.py` pins upstream revision `c8dc91fabd00cac11d697ccf07426e798393cd40`.
- The preparation script applies extensive source transformations for ARM64, Android, Vulkan feature negotiation, Mali/Adreno quirks, Android presentation, command-pool handling, logging, and resource-reset safety.
- `gfx/dxvk9/CMakeLists.txt` compiles a static D3D9-focused subset of DXVK Native, including util, dxso, spirv, vulkan, dxvk and d3d9.
- `gfx/dxvk9/shaders.py` compiles embedded shaders for Vulkan 1.1 and validates SPIR-V.
- `android/native/CMakeLists.txt` links the static backend into the D3D9 bridge and application library. Android builds target ARM64 and use ThinLTO.
- The Android WSI and Vulkan loader are project-specific. A source update must preserve runtime Vulkan driver selection and Android surface lifecycle behavior.

### Existing optimization choices requiring measurement

- DXVK static library is built with `-O3 -march=armv8.1-a`; generated guest code has hot/cold optimization tiers.
- Generated guest hot functions are selectively compiled at `-O2`; cold files can use `-O0` and a serial Ninja pool.
- The Android app library uses ThinLTO and linker symbol ordering when configured.
- The build strips the Cortex-A53 843419 linker workaround. This must remain an explicit device/ABI decision, not a blanket assumption for every ARM64 CPU.
- DXVK shader generation currently targets Vulkan 1.1. Any shader compiler change must preserve this target until runtime capability requirements are explicitly checked.

## Upstream candidate comparison

### DXVK 2.6.2 — first integration candidate

Advantages:
- Maintenance release on the 2.6 line.
- No new Vulkan feature requirements in the 2.6.2 release notes.
- Includes improved WSI backend selection in dxvk-native.
- Avoids the DXBC-to-SPIR-V compiler transition introduced in DXVK 3.0.

Risks:
- Still requires porting the project-specific Android WSI and Vulkan loader integration.
- Existing `prepare.py` patches cannot be assumed to apply cleanly; each patch must be reviewed against the exact 2.6.2 source.
- Must verify D3D9 behavior, shader output, Android surface recreation and driver feature negotiation.

### DXVK 2.7.1 — second candidate / conditional promotion

Advantages:
- D3D9 MSAA resolve regression fix.
- Fewer render-pass barriers in D3D9, with upstream-reported performance improvements in some games.
- Additional D3D9 compatibility fixes.

Risks:
- DXVK 2.7 requires Vulkan 1.3 and VK_KHR_maintenance5.
- Android drivers that report Vulkan 1.3 may still lack required extensions/features.
- Existing 1.9.2b device-feature fallbacks and Android WSI patches need a fresh port and validation.

Promotion rule:
- Only enable 2.7.1 on devices where the exact required Vulkan feature/extension set is present.
- Keep 2.6.2 or 1.9.2b as fallback on devices that do not meet the requirements.

### DXVK 3.2 — defer

Advantages:
- Current upstream release.
- Improvements to VRAM eviction, resource uploads, shader generation and optional presentation timing.

Risks:
- DXVK 3.0 replaced the legacy DXBC and D3D9 DXSO-to-SPIR-V translators with the separate dxbc-spirv compiler.
- The compiler/submodule/build graph and shader cache need integration into this repository's Android build.
- Upstream presentation-timing support is tied to compositor/WSI capabilities and should not be assumed to improve Android Surface presentation.
- More moving parts make it a poor first port when a stable Android D3D9 path is the priority.

## 1.9.2b optimization work plan

### P0 — establish a reproducible baseline

Record on the target device:
- Device SoC/GPU, Android build, Vulkan driver name/version and enabled extensions/features.
- Game build/content hash, save/scene, resolution, graphics settings and frame cap.
- Median and 1% low FPS, frame-time p50/p95/p99, CPU time, GPU time, thermal state and memory.
- DXVK counters/logs for draw calls, pipeline creation, shader compilation, resource uploads, buffer locks/copies, waits and swapchain recreation.

Use a fixed warm-up and capture interval; discard runs with different thermal or background-load conditions.

### P1 — remove avoidable synchronization

Audit:
- `vkDeviceWaitIdle` and queue-idle calls in steady-state frame paths.
- Swapchain recreation on VK_SUBOPTIMAL_KHR and Android rotation/resume.
- Fence waits and command-pool reset ordering.
- CPU waits caused by readback, resource locks or presentation.
- Duplicate barriers and redundant state transitions.

Do not remove synchronization required for resource lifetime or Android surface safety.

### P2 — D3D9 resource and upload path

Profile before changing:
- Dynamic vertex/index buffer lock/unlock and shadow copies.
- Frequent small buffer uploads versus batched staging uploads.
- Texture creation, mip uploads and format conversion.
- Repeated allocation/free churn and descriptor/sampler creation.
- Pipeline cache hit rate and shader compilation stalls.

Prefer persistent capacity-managed upload buffers and batched copies only where profiling confirms the copy/submit overhead is material. Preserve D3D9 DISCARD/NOOVERWRITE semantics and CPU-visible lock behavior.

### P3 — pipeline and shader cache

- Verify cache key includes GPU/driver identity, DXVK revision, shader/compiler version and relevant feature bits.
- Avoid compiling identical shaders/pipelines more than once under concurrent requests.
- Move expensive compilation off the render-critical path only where Vulkan pipeline creation and game behavior permit it.
- Keep cache writes atomic and tolerate corrupt/stale cache entries.

### P4 — ARM64 build tuning

Benchmark separate configurations rather than assuming flags help:
- `-O2` versus `-O3` for DXVK C++.
- LTO enabled/disabled and ThinLTO job count.
- `-march=armv8.1-a` versus a runtime-safe baseline for supported devices.
- Function/data sectioning and linker garbage collection.
- Hot/cold generated guest code profiles.

Do not apply aggressive floating-point flags such as fast-math globally; D3D9 shader/game compatibility can depend on precise floating-point behavior.

## Parallel review workstreams

1. **Upstream/API review:** compare 1.9.2b, 2.6.2, 2.7.1 and 3.2 source/API changes; identify D3D9, WSI and Vulkan feature blockers.
2. **Android/ARM64 review:** audit Android WSI, loader selection, surface lifecycle, NDK/compiler flags and device feature negotiation.
3. **Performance review:** trace D3D9 buffer locks/uploads, command submission, synchronization, shader/pipeline compilation and frame pacing.
4. **Build/release review:** verify pinned source reproducibility, patch hashes, generated shader dependencies, ABI linkage, CI artifacts and rollback path.

These are review workstreams, not claims that independent autonomous agents have been spawned.

## Acceptance gates

A candidate is not promoted until:
1. Android arm64-v8a build completes from a clean checkout.
2. APK installs and loads the intended Vulkan driver.
3. Game reaches gameplay without missing shaders/textures or surface lifecycle failures.
4. D3D9 rendering, MSAA, depth/stencil, textures, audio and save/load are checked.
5. No steady-state device/queue idle is introduced.
6. Same-scene benchmark demonstrates no regression and a measurable gain before a performance claim is made.
7. Backend selection and rollback to 1.9.2b work.

## Current status

- Created isolated working branch from the current `main`.
- Completed initial source/build-path inspection and upstream release comparison.
- No DXVK source replacement, performance code modification, APK build, or device test has been performed yet.
- Next implementation step: prepare a separate 2.6.2 source tree and port only the required Android/ARM64 changes, preserving the 1.9.2b preparation path untouched.


## Deeper code-path findings (first pass)

### D3D9 buffer lock/shadow path

- `gfx/d3d9/d3d9_locks.inc` maintains persistent guest-side shadows for dynamic vertex/index buffers up to 4 MiB.
- Unlock scans 64-byte chunks with `memcmp` and coalesces dirty runs before copying them back. This trades a full upload for CPU-side scanning; the best chunk size and the shadow path itself must be benchmarked against `AC_VB_SHADOW=0`.
- `D3DLOCK_DISCARD` uses a full locked-range copy. `NOOVERWRITE` and partial writes need explicit correctness coverage.
- **Correctness item to verify before tuning:** when a shadow is first allocated, the guest shadow and mirror are zero-initialized; the non-DISCARD path does not visibly seed the returned range from the native buffer before exposing the pointer. A lock that reads or partially modifies existing contents could therefore observe stale/zero bytes. Add a targeted lock/unlock regression test before changing this path.
- Current stats count lock duration, bytes copied, total locks and shadowed locks. Use these counters to decide whether the scan, memory copy, or D3D9 call frequency is actually dominant.

### Per-frame bridge overhead

- `gfx/d3d9/d3d9_glue.cpp` has a fast path and a diagnostic slow path. In Lazy JIT mode, the bridge uses the non-register ABI path and takes `g_d3d_bridge_mu` around every D3D9 dispatch. Measure contention and verify D3D9 thread-affinity assumptions before considering lock elision.
- `AC_FRAME_LOG` is enabled by default (unless explicitly set to `0`); it computes periodic FPS/game+D3D/Present and lock summaries. This is useful for diagnosis but should be compared with logging disabled when measuring frame time.
- `drawQuadAsTriangle` validates and copies eligible 4-vertex strips on the CPU. Keep it for the Adreno 830 artifact workaround, but measure its frequency and cost before broadening its use.

### Persistent Vulkan pipeline cache

- The Android replacement cache is already implemented in `gfx/dxvk9/pipeline_cache.cpp`: device/vendor/UUID validation, marker-based interrupted-load recovery, atomic temp-file rename, and periodic save.
- The writer snapshots cache data every 15 seconds. Measure its CPU/driver contention and I/O cost during gameplay; do not assume background cache extraction is free.
- Cache identity should also be tied to DXVK source revision and any future shader/compiler format changes, not only the Vulkan device header.

### Build reproducibility

- The existing APK workflow only runs automatically on pushes to `main`; it supports manual dispatch and pull requests to `main`.
- The working feature branch is added to the push filter so its baseline and subsequent integration commits can be built by CI without opening a premature pull request.


## Upstream source pin and WSI API compatibility

Verified upstream tag commits:
- DXVK 2.6.2 tag `v2.6.2` resolves to commit `9d6f54a1ade20d1d27dd421024717a636f3d8c68`.
- DXVK 2.7.1 tag `v2.7.1` resolves to commit `c3dd74be6baec53786d4e064a572185b70347a17`.

The 2.6.2 native build has an explicit SDL3/SDL2/GLFW WSI dependency in upstream `meson.build`; the repository's Android WSI is not one of those upstream backends. The 2.6.2 WSI API uses a `WsiDriver` interface with a virtual driver object and a different `createSurface` signature from the current 1.9.2b Android WSI free-function implementation. Therefore the WSI port is a real adapter rewrite, not a filename copy or simple compile-definition change.

The upstream 2.6.2 Meson file contains x86 SIMD flags, but adds only compiler-supported arguments via `get_supported_arguments`; do not treat those flags alone as a definitive ARM64 blocker. The repository's CMake build still needs its own source list, generated headers, and platform definitions.

## Next concrete implementation sequence

1. Create a separate `work/dxvk9-2.6.2-source` prepared tree with exact commit pin; do not reuse or overwrite `work/dxvk9-source`.
2. Port the current Android driver-selection bridge and Android `ANativeWindow` lifecycle into a 2.6.2 `WsiDriver` implementation.
3. Port only required Android/ARM64 patches, one patch group at a time: compiler/platform, Vulkan feature negotiation, Android loader, swapchain/surface lifecycle, driver workarounds, logging and pipeline cache.
4. Add a separate static target (e.g. `ac_dxvk9_262`) while retaining `ac_dxvk9` 1.9.2b. Do not make the candidate the default until it passes the acceptance gates.
5. Add a runtime/launcher backend selector only after both static targets can coexist without symbol collisions or duplicate global DXVK state.
6. For 1.9.2b optimization, first capture the baseline and test `AC_VB_SHADOW=0`, `AC_FRAME_LOG=0`, and the existing pipeline-cache behavior independently. Then change one hot path per commit.



## Source lineage clarification

The current 1.9.2b dependency is not pinned from `doitsujin/dxvk`: `tools/fetch_deps.sh` clones `Joshua-Ashton/dxvk-native` tag `native-1.9.2b`, whose commit is checked by `prepare.py`. The modern candidates are official `doitsujin/dxvk` release tags (2.6.2 / 2.7.1 / 3.2), built in native mode. This is a source-lineage transition as well as a version update; compare against the current Native fork carefully and do not assume a direct Git commit-range diff is meaningful across the two repositories.


## 2026-12-06 follow-up: user frame log and first code change

### Frame-log interpretation

Across the supplied capture:
- Stable intervals are about 29–33 FPS with 23–32 D3D buffer locks/frame, 2.5–3.6 MiB copied out/frame, and 0.33–0.50 ms measured in the buffer-lock path.
- Heavy intervals fall to about 16–25 FPS with 48–70 locks/frame, 5.1–7.8 MiB copied out/frame, and 0.83–1.35 ms measured in the buffer-lock path.
- Present remains approximately 0.1 ms. The time measured as game+D3D rises from roughly 31–34 ms to 40–61 ms.
- DirectSound reports more simultaneous voices during some of the worst intervals (up to 39). This is a correlation worth profiling, not proof that audio causes the frame-time increase.

The measured lock path is material but cannot explain the full 20–30 ms frame-time increase. Do not expect a buffer-copy-only patch to restore 30 FPS by itself. The next useful instrumentation is per-D3D9-method CPU time and separate guest/game, bridge, audio-mixer and Vulkan-submit timing.

### 1.9.2b shadow-buffer correctness fix

The initial dynamic-buffer shadow allocation used zero-filled guest and mirror buffers. For a first lock without D3DLOCK_DISCARD, it returned the shadow without first copying the native buffer contents. A read/modify/write or partial lock could therefore observe zeros/stale data.

Changed `gfx/d3d9/d3d9_locks.inc`:
- Before exposing a non-DISCARD lock, copy any not-yet-valid 64-byte chunks in the locked range from the native buffer into both guest shadow and mirror.
- Mark a chunk valid only when all 64 bytes were seeded; partial edge chunks remain eligible for a later full-range seed.
- Keep DISCARD behavior unchanged: clear validity and write the new locked range back on unlock.
- Do not overwrite already-valid guest shadow chunks on NOOVERWRITE/non-DISCARD locks.

This is a correctness fix and may reduce unnecessary first-lock writeback. It is not yet a claimed FPS improvement. The current CI build is being used to compile-check it; device-side read/modify/write and NOOVERWRITE testing remains required.

### DXVK 2.6.2 source staging and Android WSI port

- Added `tools/fetch_dxvk_262.sh`: clones the official v2.6.2 tag with submodules and verifies commit `9d6f54a1ade20d1d27dd421024717a636f3d8c68`.
- Added `gfx/dxvk9-modern/prepare.py`: stages an immutable copy separate from `work/dxvk9-source`.
- Added `gfx/dxvk9-modern/android_wsi.cpp`: first WsiDriver adapter implementing Android surface creation, ANativeWindow lifetime, render-size geometry, monitor/display-mode stubs and host Xlib test support.
- The 2.6.2 adapter is not yet linked into the app. It still needs the runtime-selected Vulkan loader bridge, source/build graph integration, shader generation, and an arm64 compile. The stable 1.9.2b target remains the only runtime backend.

### CI state

- Earlier baseline run #109 succeeded and produced an APK artifact.
- Latest run #116 (commit `2240658171b314ef898750d501b9582f09a24cb8`) is currently compiling the branch including the 1.9.2b shadow-buffer change and the new isolated 2.6.2 staging/WSI files. This workflow does not yet compile the isolated 2.6.2 adapter because it is not connected to the build graph.
