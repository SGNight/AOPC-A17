#!/usr/bin/env bash
# vulkan-identity.sh -- what does the Vulkan HAL tell an application?
#
# The port's identity is a Qualcomm tablet (ro.hardware.vulkan=adreno,
# ro.hardware=kalama, the Adreno 740), and an application that asks for
# Vulkan reads the GPU's identity out of eight fields: the vendor id, the
# device id, the device type, the driver version, the driver id, the device
# name, the driver name and the driver info.  Those come out of the driver
# itself -- VkPhysicalDeviceProperties and
# VkPhysicalDeviceDriverProperties -- and there is no libc hook in between,
# so the port's Mesa series carries them (patch 0013, the common per-app
# Vulkan identity in the drirc, applied by ANV, RADV and NVK).
#
# The probe is run TWICE, and the difference between the two runs IS the
# measurement:
#
#   as itself           a name no drirc entry names -> the real driver
#   as com.rovio.baba   the name of a drirc entry  -> the identity the drirc
#                       names for that application
#
# The second run does NOT rename the binary.  The drirc matches on the
# process name, and it reads it out of /proc/self/cmdline (patch 0009), so
# a shell-started program carries its PATH in argv[0] and "/data/local/tmp/
# com.rovio.baba" does not match an entry that says "com.rovio.baba" -- the
# zygote writes the bare package name, and that is what matches.  So the
# second run names the application the way the driver reads it:
# MESA_DRICONF_EXECUTABLE_OVERRIDE is the environment variable Mesa's drirc
# parser reads the name from, and it is the same name the zygote would have
# written.
#
#   ./tools/vulkan-identity.sh
#   ./tools/vulkan-identity.sh com.rovio.baba
set -u
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/port-device.sh"
port_connect || exit 1
export ADB_SERIAL="$PORT_SERIAL"
# adb reads ANDROID_SERIAL, not ADB_SERIAL: the export above is this repo's own
# pin, and the one below is the variable adb itself looks at.  Without it every
# bare "adb" here answers "more than one device" the moment a phone is on the
# host's USB as well, and the run measures nothing.
export ANDROID_SERIAL="$PORT_SERIAL"

GAME=${1:-com.rovio.baba}
X86_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/.."
NDK="$X86_ROOT/out/mesa/ndk/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64"
PROBE=/data/local/tmp/vkprobe

echo "== the properties the port claims =="
adb shell 'for p in ro.hardware.vulkan ro.hardware ro.board.platform; do echo "$p = $(getprop $p)"; done' | tr -d '\r'
echo
echo "== the Vulkan HAL files in the vendor namespace =="
adb shell 'ls -l /vendor/lib64/hw/vulkan.*.so 2>/dev/null' | tr -d '\r'
echo

if [ ! -x "$NDK/bin/x86_64-linux-android29-clang" ]; then
    echo "the NDK is not here: $NDK"
    echo "build it with ./build.sh mesa, or fetch it with ./build.sh deps"
    exit 1
fi

# The probe asks the HAL what it is.  It links the platform's own libvulkan,
# so it goes through the same loader an application does -- which is the
# point: the loader's file name and the driver's answer are two halves of
# the same question.
echo "== building the probe =="
"$NDK/bin/x86_64-linux-android29-clang" -O1 -o /tmp/vkprobe "$X86_ROOT/tools/vkprobe.c" -lvulkan || exit 1
adb push /tmp/vkprobe "$PROBE" >/dev/null || exit 1
adb shell chmod 755 "$PROBE" >/dev/null 2>&1
echo

echo "== running as itself: no drirc entry names this, so the real driver =="
adb shell "$PROBE" 2>&1 | tr -d '\r'
echo
echo "== running as $GAME: the drirc names that application =="
adb shell "MESA_DRICONF_EXECUTABLE_OVERRIDE=$GAME $PROBE" 2>&1 | tr -d '\r'
echo

echo "== what the loader says =="
adb logcat -d 2>/dev/null | grep -iE 'vulkan.*(could not load|HAL|driver)' | tail -6 | tr -d '\r'
