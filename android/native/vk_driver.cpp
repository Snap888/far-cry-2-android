// Custom Vulkan driver loader via libadrenotools (BSD-2-Clause).
// On Qualcomm Adreno 6xx/7xx (where proprietary Vulkan 1.1 drivers like 512.615.98 exhibit
// severe GMEM binning / 640x192 tile-duplication artifacts in DXVK 1.9), AC_VK_DRIVER=auto
// automatically loads the bundled open-source MIT Mesa Turnip driver (libvulkan_turnip.so)
// from nativeLibraryDir, falling back safely to the system Vulkan driver on other GPUs.
#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#ifdef AC_ADRENOTOOLS
#include <adrenotools/driver.h>
#endif

extern "C" void dxvkAndroidSetInstanceProcAddr(void* entry);
extern "C" void dxvk262AndroidSetInstanceProcAddr(void* entry) __attribute__((weak));
static std::string g_loadedDriverName = "System Vulkan";
extern "C" const char* acGetLoadedVulkanDriver() { return g_loadedDriverName.c_str(); }

#ifdef AC_ADRENOTOOLS
static std::string readKgslModel() {
    FILE* fp = std::fopen("/sys/class/kgsl/kgsl-3d0/gpu_model", "r");
    if (!fp) return {};
    char buf[128]{};
    size_t n = std::fread(buf, 1, sizeof(buf) - 1, fp);
    std::fclose(fp);
    while (n > 0 && (buf[n - 1] == '\n' || buf[n - 1] == '\r' || buf[n - 1] == ' ')) --n;
    return std::string(buf, n);
}

static bool isTurnipAutoGpu(const std::string& model) {
    // Mesa Turnip v25.3 supports Adreno 6xx and 7xx (e.g. Adreno730v2, Adreno740, Adreno750,
    // Adreno650, Adreno660). Leave Adreno 8xx and non-Qualcomm GPUs on the system driver.
    return model.rfind("Adreno7", 0) == 0 || model.rfind("Adreno6", 0) == 0;
}
#endif

extern "C" void acLoadCustomVulkanDriver(const char* tempDir) {
#ifdef AC_ADRENOTOOLS
    Dl_info dli{};
    if (!dladdr(reinterpret_cast<const void*>(&acLoadCustomVulkanDriver), &dli) || !dli.dli_fname) return;
    std::string hooks(dli.dli_fname);
    auto slash = hooks.rfind('/');
    if (slash == std::string::npos) return;
    hooks.resize(slash + 1);

    std::string drvDir, drvLib;
    const char* extDir = std::getenv("AC_VK_DRIVER_DIR");
    const char* extLib = std::getenv("AC_VK_DRIVER_LIB");
    if (extDir && *extDir && extLib && *extLib) {
        drvDir = extDir;
        drvLib = extLib;
    } else {
        const char* mode = std::getenv("AC_VK_DRIVER");
        if (!mode || !*mode) mode = "auto";
        if (std::strcmp(mode, "system") == 0) {
            g_loadedDriverName = "System Vulkan";
            __android_log_print(ANDROID_LOG_INFO, "FC2Recomp", "Vulkan driver: system (selected)");
            setenv("AC_VSYNC", "1", 0);
            return;
        }
        std::string bundled = hooks + "libvulkan_turnip.so";
        if (access(bundled.c_str(), R_OK) != 0) {
            g_loadedDriverName = "System Vulkan";
            __android_log_print(ANDROID_LOG_INFO, "FC2Recomp", "Vulkan driver: system (no bundled Turnip)");
            setenv("AC_VSYNC", "1", 0);
            return;
        }
        if (std::strcmp(mode, "turnip") == 0) {
            drvDir = hooks;
            drvLib = "libvulkan_turnip.so";
        } else {
            std::string model = readKgslModel();
            if (!isTurnipAutoGpu(model)) {
                g_loadedDriverName = "System Vulkan";
                __android_log_print(ANDROID_LOG_INFO, "FC2Recomp",
                    "Vulkan driver: system (gpu_model='%s')", model.c_str());
                setenv("AC_VSYNC", "1", 0);
                return;
            }
            __android_log_print(ANDROID_LOG_INFO, "FC2Recomp",
                "Vulkan driver: auto-selecting bundled Mesa Turnip for %s", model.c_str());
            drvDir = hooks;
            drvLib = "libvulkan_turnip.so";
        }
    }

    if (!drvDir.empty() && drvDir.back() != '/') drvDir += '/';
    void* h = adrenotools_open_libvulkan(RTLD_NOW, ADRENOTOOLS_DRIVER_CUSTOM,
        tempDir && *tempDir ? tempDir : nullptr, hooks.c_str(), drvDir.c_str(), drvLib.c_str(), nullptr, nullptr);
    __android_log_print(h ? ANDROID_LOG_INFO : ANDROID_LOG_ERROR, "FC2Recomp",
        "Custom Vulkan driver %s (dir=%s lib=%s)", h ? "loaded" : "FAILED, falling back to system",
        drvDir.c_str(), drvLib.c_str());
    if (h) {
        const char* customName = std::getenv("AC_VK_DRIVER_NAME");
        g_loadedDriverName = (customName && *customName) ? customName : (drvLib.find("turnip") != std::string::npos || drvLib.find("freedreno") != std::string::npos ? "Mesa Turnip" : drvLib);
        void* fn = dlsym(h, "vkGetInstanceProcAddr");
        if (fn) {\n            dxvkAndroidSetInstanceProcAddr(fn);\n            if (dxvk262AndroidSetInstanceProcAddr) dxvk262AndroidSetInstanceProcAddr(fn);\n        }
        // Mesa Turnip presents cleanly via MAILBOX without the stock Qualcomm Adreno 830
        // checkerboard bug, avoiding FIFO half-rate quantization (20/30 fps drops).
        setenv("AC_VSYNC", "0", 0);
    } else {
        g_loadedDriverName = "System Vulkan (fallback)";
        setenv("AC_VSYNC", "1", 0);
    }
#else
    (void)tempDir;
#endif
}
