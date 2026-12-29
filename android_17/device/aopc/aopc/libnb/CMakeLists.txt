# libnb -- standalone build (Android NDK).
#
# The module that actually ships is built by the AOSP build system from
# Android.bp in this directory; this CMakeLists.txt exists so the shim can
# also be built and iterated on outside the tree, the way the upstream
# test_libnb project is built.
#
#   export ANDROID_NDK_HOME=/path/to/ndk
#   cmake -B build -DCOMPILE_ARCH=x86_64 -DHOUDINI_LIB=/path/to/libhoudini.so
#   cmake --build build
#
# The result is build/libnb.so.
#
# NOTE: everything the NDK toolchain file reads has to be set BEFORE
# project() runs.  Set afterwards, CMake configures a plain HOST build and
# happily links a Linux .so that has no business on a device -- and it says
# nothing about it.  So the toolchain selection and the Android settings
# below all happen before project().

cmake_minimum_required(VERSION 3.22)

# --- the target, before project() --------------------------------------------

if(NOT DEFINED COMPILE_ARCH)
    set(COMPILE_ARCH x86_64)
endif()

# The name of the REAL bridge, and where it is loaded from.
#
# The name may or may not carry the "lib" prefix -- main.cpp adds it only when
# it is missing, so both "houdini" and "libhoudini" work.
if(NOT DEFINED NATIVEBRIDGE)
    set(NATIVEBRIDGE libhoudini)
endif()

if(NOT REAL_BRIDGE_PATH)
    if(NATIVEBRIDGE MATCHES "^lib")
        set(REAL_BRIDGE_PATH "/system/lib64/${NATIVEBRIDGE}.so")
    else()
        set(REAL_BRIDGE_PATH "/system/lib64/lib${NATIVEBRIDGE}.so")
    endif()
endif()

# --- the NDK, selected before project() ---------------------------------------

if(NOT DEFINED ANDROID_NDK_HOME AND DEFINED ENV{ANDROID_NDK_HOME})
    set(ANDROID_NDK_HOME $ENV{ANDROID_NDK_HOME})
endif()

if(NOT ANDROID_NDK_HOME)
    message(FATAL_ERROR
        "ANDROID_NDK_HOME is not set.\n"
        "  export ANDROID_NDK_HOME=/path/to/ndk\n"
        "This build cross-compiles for Android; a host build would produce an\n"
        ".so that cannot run on the device.")
endif()

if(NOT EXISTS "${ANDROID_NDK_HOME}/build/cmake/android.toolchain.cmake")
    message(FATAL_ERROR
        "no NDK toolchain file under ${ANDROID_NDK_HOME}/build/cmake/.\n"
        "Is ANDROID_NDK_HOME really an NDK?")
endif()

# This is the line that makes the build an ANDROID build.  It must precede
# project().
set(CMAKE_TOOLCHAIN_FILE "${ANDROID_NDK_HOME}/build/cmake/android.toolchain.cmake")

# These are read by the NDK toolchain file, so they too have to be set first.
set(CMAKE_ANDROID_NDK ${ANDROID_NDK_HOME})
# The ABI, the API level and the STL have to be given to CMAKE ITSELF.
#
# The NDK's toolchain file is read BEFORE this file's body runs, so a
# variable set here cannot reach it: the toolchain falls back to
# armeabi-v7a, the build succeeds, and the artifact is a 32-bit ARM library.
# The port's own ABI guard in main.cpp catches that (sizeof of the callback
# table is 84 there and 168 in the real one), but the build should not make
# a 32-bit ARM library at all.
#
#   cmake -B build -DANDROID_ABI=x86_64 -DANDROID_PLATFORM=android-30 \
#         -DANDROID_STL=c++_static ...
if(NOT ANDROID_ABI)
    set(ANDROID_ABI ${COMPILE_ARCH} CACHE STRING "The Android ABI" FORCE)
endif()
if(NOT ANDROID_PLATFORM)
    set(ANDROID_PLATFORM android-${CMAKE_ANDROID_API} CACHE STRING "The API level" FORCE)
endif()
if(NOT ANDROID_STL)
    set(ANDROID_STL c++_static CACHE STRING "The STL" FORCE)
endif()
set(CMAKE_ANDROID_API 30)
set(CMAKE_ANDROID_STL_TYPE c++_static)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)

project(libnb CXX ASM)

# The guard: the artifact has to be for the architecture that was asked for.
if(NOT CMAKE_ANDROID_ARCH_ABI STREQUAL COMPILE_ARCH)
    message(FATAL_ERROR
        "libnb: the build is for ${CMAKE_ANDROID_ARCH_ABI}, not ${COMPILE_ARCH}.\n"
        "  The NDK's toolchain file is read before this file's body, so the ABI\n"
        "  has to be given to CMake itself:\n"
        "      cmake -B build -DANDROID_ABI=${COMPILE_ARCH} -DANDROID_PLATFORM=android-${CMAKE_ANDROID_API} \\n"
        "            -DANDROID_STL=c++_static ...")
endif()

if(NOT NB_VERSION)
    set(NB_VERSION 17_39885)
endif()

option(LOG_DEBUG "Enable debug logging" OFF)
option(FORCE_GUEST_ISA "Hand the real bridge the guest isa (arm64)" OFF)

# --- the library ------------------------------------------------------------

# The patches, one file per patch, in the directory of THIS build.
file(GLOB NB_PATCH_SOURCES ${CMAKE_SOURCE_DIR}/src/patches/houdini_${NB_VERSION}/*.cpp)

add_library(nb SHARED
    src/main.cpp
    src/patch_engine.cpp
    ${NB_PATCH_SOURCES}
    # The host's loader, seen from inside a guest process.
    src/nb_loader.cpp
    # The guest-call interception: the port's own path policy for the guest
    # and the maps the guest reads.
    src/nb_guest.cpp
    src/nb_maps.cpp
    # The translator's syscall dispatcher, replaced.  The shipping build
    # (Android.bp) has carried these three since the port moved the policy
    # out of the module; without them this build is a different library than
    # the one that ships.
    src/nb_dispatch.S
)

target_include_directories(nb PRIVATE ${CMAKE_SOURCE_DIR}/include)

target_compile_options(nb PRIVATE
    -Wall
    -Wextra
    -Wno-unused-parameter
    -fvisibility=hidden
)

# Only NativeBridgeItf may leave this library.
#
# The shim is dlopen()ed into the zygote, and the zygote's namespace is the one
# every app in the system inherits.  A statically linked libc++ puts its
# symbols in the dynamic symbol table by default, and those symbols would then
# INTERPOSE on the app's own libc++ symbols -- in every app on the device, for
# a shim that has no business exporting anything.  -fvisibility=hidden plus
# --exclude-libs,ALL keeps the exported set to the one symbol ART asks for.
# This is the same pair of flags Android.bp uses; without them the standalone
# build exports ~20 libc++ symbols that the Soong build does not.
target_link_options(nb PRIVATE
    -Wl,--exclude-libs,ALL
    # Drop the sections nothing reaches.  The shipping build does the same
    # (Soong's default), and without it the static libc++'s unused parts stay
    # in the artifact.
    -Wl,--gc-sections
)

target_compile_definitions(nb PRIVATE
    USE_NATIVEBRIDGE="${NATIVEBRIDGE}"
    REAL_BRIDGE_PATH="${REAL_BRIDGE_PATH}"
)

if(LOG_DEBUG)
    target_compile_definitions(nb PRIVATE LOG_DEBUG)
endif()

if(FORCE_GUEST_ISA)
    target_compile_definitions(nb PRIVATE FORCE_GUEST_ISA)
endif()

# liblog for __android_log_print, libdl for dlopen/dlsym/dladdr.
target_link_libraries(nb log dl)

# The REAL translator, as a DT_NEEDED.
#
# This is what makes the EXEC path work: /system/bin/houdini64 (the
# binfmt_misc interpreter for arm64 binaries) links libhoudini.so directly and
# calls its symbols, so it never calls a libnb callback.  With libnb in
# houdini64's DT_NEEDED chain and the translator in libnb's, the loader brings
# the translator in through libnb, libnb's constructor patches the image it is
# looking at, and houdini64 then calls the patched code.  The same chain is
# what ART uses, so there is only ever one copy of the translator in the
# process.
#
# The blob is not in the NDK, so it is linked by path.  Point HOUDINI_LIB at
# the libhoudini.so you are shipping; without it the artifact has no
# DT_NEEDED on the translator, and the exec path runs an UNPATCHED one.
if(NOT HOUDINI_LIB AND DEFINED ENV{HOUDINI_LIB})
    set(HOUDINI_LIB $ENV{HOUDINI_LIB})
endif()

if(HOUDINI_LIB AND EXISTS "${HOUDINI_LIB}")
    target_link_libraries(nb ${HOUDINI_LIB})
    message(STATUS "libnb: the translator comes from ${HOUDINI_LIB}")
else()
    message(WARNING
        "libnb: NO translator linked (HOUDINI_LIB is not set).\n"
        "  The artifact will have no DT_NEEDED on libhoudini.so, so the exec\n"
        "  path (houdini64) would run the translator UNPATCHED.  Set\n"
        "  HOUDINI_LIB=/path/to/libhoudini.so for an artifact that ships.")
endif()

set_target_properties(nb PROPERTIES
    OUTPUT_NAME nb
    CXX_STANDARD 20
    CXX_STANDARD_REQUIRED ON
)
