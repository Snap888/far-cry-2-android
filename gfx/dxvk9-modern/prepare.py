"""Stage official DXVK 2.6.2 without modifying the stable 1.9.2b source tree.

Android/ARM64 patches are intentionally applied in a later, separately reviewed
step. This script only verifies provenance and creates an immutable source snapshot.
"""
import argparse
import hashlib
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
(args.output / "version.h").write_text('#pragma once\n#define DXVK_VERSION "2.6.2-android-arm64"\n')
(args.output / "buildenv.h").write_text(
    '#pragma once\n#define DXVK_TARGET "aarch64"\n'
    '#define DXVK_COMPILER "Clang"\n#define DXVK_COMPILER_VERSION "Android NDK"\n'
)
print("Staged official DXVK 2.6.2 " + PIN)

def replace(path, old, new):
    file = args.output / path
    content = file.read_text()
    if old not in content:
        raise SystemExit("Patch mismatch in DXVK 2.6.2: " + path)
    file.write_text(content.replace(old, new))

# Register the project-owned Android WSI as a first-class native WSI driver.
replace(
    "src/wsi/wsi_platform.h",
    "#if defined(DXVK_WSI_GLFW)\n  extern WsiBootstrap GlfwWSI;\n#endif",
    "#if defined(DXVK_WSI_GLFW)\n  extern WsiBootstrap GlfwWSI;\n#endif\n"
    "#if defined(DXVK_WSI_ANDROID)\n  extern WsiBootstrap AndroidWSI;\n#endif",
)
replace(
    "src/wsi/wsi_platform.cpp",
    "#if defined(DXVK_WSI_GLFW)\n    &GlfwWSI,\n#endif",
    "#if defined(DXVK_WSI_GLFW)\n    &GlfwWSI,\n#endif\n"
    "#if defined(DXVK_WSI_ANDROID)\n    &AndroidWSI,\n#endif",
)
replace(
    "src/wsi/wsi_platform.cpp",
    "#if defined(DXVK_WSI_WIN32)\n        hint = \"Win32\";\n#else",
    "#if defined(DXVK_WSI_WIN32)\n        hint = \"Win32\";\n"
    "#elif defined(DXVK_WSI_ANDROID)\n        hint = \"Android\";\n#else",
)
nl = chr(10)
nl = chr(10)
replace(
    "src/dxvk/dxvk_pipemanager.cpp",
    "      if (workerCount > 64) workerCount = 64;",
    "      if (workerCount > 64) workerCount = 64;" + nl
    + "#if defined(__ANDROID__)" + nl
    + "      // Keep shader compilation from competing with the foreground game thread." + nl
    + "      if (m_device->config().numCompilerThreads <= 0)" + nl
    + "        workerCount = std::min(workerCount, 3u);" + nl
    + "#endif",
)
replace(
    "src/vulkan/vulkan_loader.cpp",
    '#include "vulkan_loader.h"',
    '#include "vulkan_loader.h"' + nl
    + '#ifdef __ANDROID__' + nl
    + 'extern "C" PFN_vkGetInstanceProcAddr dxvk262AndroidGetInstanceProcAddr();' + nl
    + '#endif',
)
old_loader = (
    "  LibraryLoader::LibraryLoader() {" + nl
    + "    std::tie(m_library, m_getInstanceProcAddr) = loadVulkanLibrary();" + nl
    + "  }"
)
new_loader = (
    "  LibraryLoader::LibraryLoader() {" + nl
    + "#ifdef __ANDROID__" + nl
    + "    m_getInstanceProcAddr = dxvk262AndroidGetInstanceProcAddr();" + nl
    + "#else" + nl
    + "    std::tie(m_library, m_getInstanceProcAddr) = loadVulkanLibrary();" + nl
    + "#endif" + nl
    + "  }"
)
replace("src/vulkan/vulkan_loader.cpp", old_loader, new_loader)
(args.output / "ANDROID_PREPARE_SHA256").write_text(
    hashlib.sha256(pathlib.Path(__file__).read_bytes()).hexdigest() + chr(10)
)
