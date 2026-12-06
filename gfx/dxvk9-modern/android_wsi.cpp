#define VK_USE_PLATFORM_ANDROID_KHR 1
#ifndef __ANDROID__
#define VK_USE_PLATFORM_XLIB_KHR 1
#include <X11/Xlib.h>
#undef None
#undef Always
#undef Status
#endif
#include <android_resolution.h>
#ifdef __ANDROID__
#include <android/native_window.h>
#else
struct ANativeWindow { Display* display; Window window; uint32_t width, height; };
#endif
#include <algorithm>
#ifdef __ANDROID__
#include <android/log.h>
#endif
#include <atomic>
#include <mutex>
#include <vector>
#include "src/wsi/wsi_platform.h"
#include "src/wsi/wsi_edid.h"

namespace {
std::mutex g_windowMutex;
ANativeWindow* g_window = nullptr;
HWND g_windowHandle = nullptr;
uint32_t g_screenWidth = 1280, g_screenHeight = 720;
uint32_t g_renderWidth = 0, g_renderHeight = 0;
uint32_t g_bufferWidth = 0, g_bufferHeight = 0;
#ifdef __ANDROID__
uintptr_t g_windowGeneration = 0x1000;
#endif
HMONITOR monitorHandle() { return reinterpret_cast<HMONITOR>(uintptr_t{1}); }
}

namespace {
std::atomic<PFN_vkGetInstanceProcAddr> g_selectedVkProc{nullptr};
}
extern "C" void dxvk262AndroidSetInstanceProcAddr(void* entry) {
  g_selectedVkProc.store(reinterpret_cast<PFN_vkGetInstanceProcAddr>(entry));
}
extern "C" PFN_vkGetInstanceProcAddr dxvk262AndroidGetInstanceProcAddr() {
  auto entry = g_selectedVkProc.load();
  if (!entry) entry = vkGetInstanceProcAddr;
#ifdef __ANDROID__
  // DXVK 2.6.2 targets Vulkan 1.3. Fail explicitly instead of starting a
  // backend whose shader/features cannot be supported by the active driver.
  auto enumerate = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
    entry(nullptr, "vkEnumerateInstanceVersion"));
  uint32_t version = VK_API_VERSION_1_0;
  if (!enumerate || enumerate(&version) != VK_SUCCESS || version < VK_API_VERSION_1_3) {
    __android_log_print(ANDROID_LOG_ERROR, "FC2Recomp",
      "DXVK 2.6.2 requires Vulkan 1.3; active driver reports %u.%u",
      VK_VERSION_MAJOR(version), VK_VERSION_MINOR(version));
    return nullptr;
  }
#endif
  return entry;
}
extern "C" void dxvk262AndroidSetRenderSize(uint32_t width, uint32_t height);
extern "C" HWND dxvk262AndroidGetWindowHandle();
extern "C" void dxvk262AndroidSetWindow(ANativeWindow* window);

namespace dxvk::wsi {
namespace {
class AndroidWsiDriver final : public WsiDriver {
public:
  std::vector<const char*> getInstanceExtensions() override {
    return { VK_KHR_SURFACE_EXTENSION_NAME,
#ifdef __ANDROID__
      VK_KHR_ANDROID_SURFACE_EXTENSION_NAME
#else
      VK_KHR_XLIB_SURFACE_EXTENSION_NAME
#endif
    };
  }

  HMONITOR getDefaultMonitor() override { return monitorHandle(); }
  HMONITOR enumMonitors(uint32_t index) override { return index ? nullptr : monitorHandle(); }
  HMONITOR enumMonitors(const LUID*[], uint32_t numLUIDs, uint32_t index) override {
    return numLUIDs ? nullptr : enumMonitors(index);
  }

  bool getDisplayName(HMONITOR monitor, WCHAR (&name)[32]) override {
    if (monitor != monitorHandle()) return false;
    const WCHAR value[] = L"\\\\.\\DISPLAY1";
    std::fill(std::begin(name), std::end(name), 0);
    std::copy(std::begin(value), std::end(value), name);
    return true;
  }

  bool getDesktopCoordinates(HMONITOR monitor, RECT* rect) override {
    if (monitor != monitorHandle() || !rect) return false;
    std::lock_guard<std::mutex> lock(g_windowMutex);
    *rect = { 0, 0, LONG(g_screenWidth), LONG(g_screenHeight) };
    return true;
  }

  bool getDisplayMode(HMONITOR monitor, uint32_t index, WsiMode* mode) override {
    if (monitor != monitorHandle() || !mode) return false;
    std::lock_guard<std::mutex> lock(g_windowMutex);
    if (!g_renderWidth || !g_renderHeight) {
      static constexpr AndroidRenderMode modes[] = {
        {640,480}, {800,600}, {1024,768}, {1280,960}, {1280,1024}, {1600,1200}
      };
      if (index > 6) return false;
      AndroidRenderMode selected = index == 6
        ? AndroidRenderMode{g_screenWidth,g_screenHeight} : modes[index];
      *mode = { selected.width, selected.height, {60,1}, 32, false };
      return true;
    }
    if (index >= 6) return false;
    auto modes = androidRenderModes(g_screenWidth, g_screenHeight, g_renderWidth, g_renderHeight);
    *mode = { modes[index].width, modes[index].height, {60,1}, 32, false };
    return true;
  }

  bool getCurrentDisplayMode(HMONITOR monitor, WsiMode* mode) override {
    if (monitor != monitorHandle() || !mode) return false;
    std::lock_guard<std::mutex> lock(g_windowMutex);
    *mode = { g_screenWidth, g_screenHeight, {60,1}, 32, false };
    return true;
  }
  bool getDesktopDisplayMode(HMONITOR monitor, WsiMode* mode) override {
    return getCurrentDisplayMode(monitor, mode);
  }
  WsiEdidData getMonitorEdid(HMONITOR) override { return {}; }

  void getWindowSize(HWND window, uint32_t* width, uint32_t* height) override {
    std::lock_guard<std::mutex> lock(g_windowMutex);
    const bool valid = g_window && window == g_windowHandle;
    if (width) *width = valid ? (g_bufferWidth ? g_bufferWidth : g_screenWidth) : 0;
    if (height) *height = valid ? (g_bufferHeight ? g_bufferHeight : g_screenHeight) : 0;
  }

  void resizeWindow(HWND window, DxvkWindowState*, uint32_t width, uint32_t height) override {
    std::lock_guard<std::mutex> lock(g_windowMutex);
#ifdef __ANDROID__
    if (g_window && window == g_windowHandle
        && ANativeWindow_setBuffersGeometry(g_window, width, height, 0) == 0) {
      g_bufferWidth = width; g_bufferHeight = height;
    }
#else
    (void)window; (void)width; (void)height;
#endif
  }

  bool setWindowMode(HMONITOR monitor, HWND window, DxvkWindowState*, const WsiMode&) override {
    return monitor == monitorHandle() && isWindow(window);
  }
  bool enterFullscreenMode(HMONITOR monitor, HWND window, DxvkWindowState*, bool) override {
    return monitor == monitorHandle() && isWindow(window);
  }
  bool leaveFullscreenMode(HWND window, DxvkWindowState*, bool) override { return isWindow(window); }
  bool restoreDisplayMode() override { return true; }
  HMONITOR getWindowMonitor(HWND window) override { return isWindow(window) ? monitorHandle() : nullptr; }
  bool isWindow(HWND window) override {
    std::lock_guard<std::mutex> lock(g_windowMutex);
    return g_window && window == g_windowHandle;
  }
  bool isMinimized(HWND) override { return false; }
  bool isOccluded(HWND) override { return false; }
  void updateFullscreenWindow(HMONITOR, HWND, bool) override { }

  VkResult createSurface(HWND window, PFN_vkGetInstanceProcAddr getProc,
                         VkInstance instance, VkSurfaceKHR* surface) override {
    std::lock_guard<std::mutex> lock(g_windowMutex);
    if (!g_window || window != g_windowHandle) return VK_ERROR_SURFACE_LOST_KHR;
#ifdef __ANDROID__
    auto create = reinterpret_cast<PFN_vkCreateAndroidSurfaceKHR>(
      getProc(instance, "vkCreateAndroidSurfaceKHR"));
    if (!create) return VK_ERROR_EXTENSION_NOT_PRESENT;
    VkAndroidSurfaceCreateInfoKHR info{ VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR };
    info.window = g_window;
    return create(instance, &info, nullptr, surface);
#else
    auto create = reinterpret_cast<PFN_vkCreateXlibSurfaceKHR>(
      getProc(instance, "vkCreateXlibSurfaceKHR"));
    if (!create) return VK_ERROR_EXTENSION_NOT_PRESENT;
    VkXlibSurfaceCreateInfoKHR info{ VK_STRUCTURE_TYPE_XLIB_SURFACE_CREATE_INFO_KHR };
    info.dpy = g_window->display; info.window = g_window->window;
    return create(instance, &info, nullptr, surface);
#endif
  }
};

bool createAndroidWsiDriver(WsiDriver** driver) {
  if (!driver) return false;
  *driver = new AndroidWsiDriver();
  return true;
}
}

WsiBootstrap AndroidWSI = { "Android", createAndroidWsiDriver };
}

extern "C" void dxvk262AndroidSetRenderSize(uint32_t width, uint32_t height) {
  std::lock_guard<std::mutex> lock(g_windowMutex);
  g_renderWidth = width; g_renderHeight = height;
#ifdef __ANDROID__
  if (g_window && !g_bufferWidth && width && height
      && width < g_screenWidth && height < g_screenHeight
      && ANativeWindow_setBuffersGeometry(g_window, width, height, 0) == 0) {
    g_bufferWidth = width; g_bufferHeight = height;
  }
#endif
}

extern "C" HWND dxvk262AndroidGetWindowHandle() {
  std::lock_guard<std::mutex> lock(g_windowMutex);
  return g_windowHandle;
}


extern "C" void dxvk262AndroidSetWindow(ANativeWindow* window) {
  std::lock_guard<std::mutex> lock(g_windowMutex);
  if (window == g_window) return;
#ifdef __ANDROID__
  if (window) {
    ANativeWindow_acquire(window);
    g_screenWidth = ANativeWindow_getWidth(window);
    g_screenHeight = ANativeWindow_getHeight(window);
  }
  if (g_window) ANativeWindow_release(g_window);
#else
  if (window) { g_screenWidth = window->width; g_screenHeight = window->height; }
#endif
  g_window = window;
  g_bufferWidth = g_bufferHeight = 0;
#ifdef __ANDROID__
  if (window && g_renderWidth && g_renderHeight
      && g_renderWidth < g_screenWidth && g_renderHeight < g_screenHeight
      && ANativeWindow_setBuffersGeometry(window, g_renderWidth, g_renderHeight, 0) == 0) {
    g_bufferWidth = g_renderWidth; g_bufferHeight = g_renderHeight;
  }
  g_windowHandle = window ? reinterpret_cast<HWND>(++g_windowGeneration) : nullptr;
#else
  g_windowHandle = window;
#endif
}

// Compatibility exports consumed by the existing D3D9/JNI bridge when this backend is selected.
extern "C" void dxvkAndroidSetInstanceProcAddr(void* entry) {
  dxvk262AndroidSetInstanceProcAddr(entry);
}
extern "C" PFN_vkGetInstanceProcAddr dxvkAndroidGetInstanceProcAddr() {
  return dxvk262AndroidGetInstanceProcAddr();
}
extern "C" void dxvkAndroidSetRenderSize(uint32_t width, uint32_t height) {
  dxvk262AndroidSetRenderSize(width, height);
}
extern "C" HWND dxvkAndroidGetWindowHandle() {
  return dxvk262AndroidGetWindowHandle();
}
extern "C" void dxvkAndroidSetWindow(ANativeWindow* window) {
  dxvk262AndroidSetWindow(window);
}

namespace dxvk::wsi {
// Android Surface has no monitor EDID blob. Match the native WSI contract and
// let DXVK's NormalizeDisplayMetadata apply its documented SDR/HDR defaults.
std::optional<WsiDisplayMetadata> parseColorimetryInfo(const WsiEdidData&) {
  return std::nullopt;
}
}
