# Isolated official DXVK 2.6.2 Native backend candidate.
# This target is compile-tested separately; it is not linked into the shipping runtime yet.
set(DXVK262_SOURCE "" CACHE PATH "Staged official DXVK 2.6.2 source")
if(NOT EXISTS "${DXVK262_SOURCE}/PINNED_REVISION" OR NOT EXISTS "${DXVK262_SOURCE}/generated")
  message(FATAL_ERROR "Run gfx/dxvk9-modern/prepare.py and shaders.py first")
endif()
file(SHA256 "${CMAKE_CURRENT_SOURCE_DIR}/prepare.py" DXVK262_PREPARE_SHA)
file(READ "${DXVK262_SOURCE}/ANDROID_PREPARE_SHA256" DXVK262_SOURCE_SHA)
string(STRIP "${DXVK262_SOURCE_SHA}" DXVK262_SOURCE_SHA)
if(NOT DXVK262_PREPARE_SHA STREQUAL DXVK262_SOURCE_SHA)
  message(FATAL_ERROR "DXVK 2.6.2 staged source is stale; rerun gfx/dxvk9-modern/prepare.py")
endif()
file(READ "${DXVK262_SOURCE}/PINNED_REVISION" DXVK262_PIN)
string(STRIP "${DXVK262_PIN}" DXVK262_PIN)
if(NOT DXVK262_PIN STREQUAL "9d6f54a1ade20d1d27dd421024717a636f3d8c68")
  message(FATAL_ERROR "Unexpected DXVK 2.6.2 source pin")
endif()

set(S "${DXVK262_SOURCE}/src")
file(GLOB UTIL "${S}/util/*.cpp" "${S}/util/com/*.cpp" "${S}/util/config/*.cpp"
  "${S}/util/log/*.cpp" "${S}/util/sha1/*.c" "${S}/util/sha1/*.cpp" "${S}/util/sync/*.cpp")
list(FILTER UTIL EXCLUDE REGEX "util_gdi.cpp$")
list(APPEND UTIL "${S}/util/platform/util_env_linux.cpp" "${S}/util/platform/util_luid_linux.cpp"
  "${S}/util/platform/util_string_linux.cpp" "${S}/util/platform/thread_native.cpp")
file(GLOB GRAPHICS "${S}/dxso/*.cpp" "${S}/spirv/*.cpp" "${S}/vulkan/*.cpp"
  "${S}/dxvk/*.cpp" "${S}/dxvk/hud/*.cpp" "${S}/d3d9/*.cpp" "${S}/wsi/*.cpp")
list(FILTER GRAPHICS EXCLUDE REGEX "dxvk_open(vr|xr).cpp$|wsi_edid.cpp$")
add_library(ac_dxvk9_262 STATIC ${UTIL} ${GRAPHICS} ${CMAKE_CURRENT_SOURCE_DIR}/android_wsi.cpp)
target_compile_features(ac_dxvk9_262 PUBLIC cxx_std_17)
target_compile_definitions(ac_dxvk9_262 PUBLIC DXVK_NATIVE DXVK_PLATFORM_LINUX DXVK_WSI_ANDROID NOMINMAX VK_USE_PLATFORM_ANDROID_KHR)
target_include_directories(ac_dxvk9_262 PUBLIC "${DXVK262_SOURCE}" "${DXVK262_SOURCE}/include"
  "${DXVK262_SOURCE}/include/vulkan/include" "${DXVK262_SOURCE}/include/spirv/include"
  "${DXVK262_SOURCE}/include/native" "${DXVK262_SOURCE}/include/native/windows"
  "${DXVK262_SOURCE}/include/native/directx" "${DXVK262_SOURCE}/generated"
  "${S}/util" "${CMAKE_CURRENT_SOURCE_DIR}" "${AC_ROOT}/gfx/dxvk9")
target_compile_options(ac_dxvk9_262 PRIVATE -O2 -fno-stack-protector -w)
set_property(TARGET ac_dxvk9_262 PROPERTY POSITION_INDEPENDENT_CODE ON)
