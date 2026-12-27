# lib.sh -- the file list, and the two directions of the mirror.
#
# The port's tree is the BUILD's input: `build.sh sync patches` applies the
# patch series from patches/, the device tree carries the identity files, and
# Soong compiles the control daemon.  So the port's tree is where these files
# are edited and built from.
#
# This repository is the other half of that arrangement: it carries the whole
# of the spoof -- the source, the data, the patch series, the instruments --
# in one place, with its own history.  The three scripts that move the files
# around read their list from here, so the list is written ONCE and the three
# cannot disagree about what the spoof is.
#
# Every path is relative to the port's tree.  The tree is found through
# AOPC_PORT_ROOT, or two levels up when this repository sits inside it.

# The port's tree.
PORT_ROOT="${AOPC_PORT_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"

# The repository's own root.
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# The files, as "port-path|repository-path".  These are copied byte for byte.
SPOOF_FILES=(
    # The source: the control daemon.
    "android_17/device/aopc/aopc/aopc_control.c|src/aopc_control.c"

    # The data: the property table, the app list, the kernel's path policy.
    "android_17/device/aopc/aopc/identity/identity.env|identity/identity.env"
    "android_17/device/aopc/aopc/identity/identity.apps|identity/identity.apps"
    "android_17/device/aopc/aopc/identity/policy.paths|identity/policy.paths"
    "android_17/device/aopc/aopc/identity/meminfo.arm64.txt|identity/meminfo.arm64.txt"
    "android_17/device/aopc/aopc/identity/hidden.packages|identity/hidden.packages"

    # The GL half of the identity: the drirc the port answers the games' own
    # GL and Vulkan questions with, one entry per application.
    "android_17/device/aopc/aopc/drirc/drirc|identity/drirc"

    # The CPU body: the tablet's own /proc/cpuinfo, the one the guest
    # reads.  The translator serves it (android_17/device/aopc/aopc/houdini/
    # etc/houdini/cpuinfo.arm64.txt), and the anti-cheat reads /proc/cpuinfo.
    "android_17/device/aopc/aopc/houdini/etc/houdini/cpuinfo.arm64.txt|identity/cpuinfo.arm64.txt"

    # The SELinux half.  Without these the repository carried the spoof's
    # source and its data but not the rules that let the daemon reach the
    # files and the game stay out of them -- and the rules are where the
    # port says what it means.
    #
    # The three context files are shared with the rest of the port (the Mesa
    # property labels live in the same property_contexts); the spoof's own
    # lines are the ones the files' comments mark.
    "android_17/device/aopc/aopc/sepolicy/private/aopc_runtime.te|sepolicy/aopc_runtime.te"
    "android_17/device/aopc/aopc/sepolicy/private/aopc_keymapper.te|sepolicy/aopc_keymapper.te"
    "android_17/device/aopc/aopc/sepolicy/private/property_contexts|sepolicy/property_contexts"
    "android_17/device/aopc/aopc/sepolicy/private/file_contexts|sepolicy/file_contexts"
    "android_17/device/aopc/aopc/sepolicy/private/seapp_contexts|sepolicy/seapp_contexts"
)

# The patch series -- LINKS, not copies.
#
# There is ONE copy of every patch: patches/ at the root of the port tree.
# That is what `./build.sh sync patches` applies to the AOSP and the kernel
# tree, and it is the copy that ends up in the image.  The spoof's own
# series -- the patches that make the identity -- is LINKED here, so the
# whole of the spoof can be read and reviewed in one place without a second
# copy of the bytes that could drift from the first.
#
# So these are not files to copy, and no sync moves them: they are links,
# and what they need is a check.  tools/check-drift.sh has it.
#
# The entries are relative to each tree's patches/ directory, so the same
# path is the mirror's link (aopc-spoof/patches/<entry>) and the port tree's
# copy (patches/<entry>).
#
# The links are relative, and they only resolve because this mirror lives
# INSIDE the port tree.  That is the arrangement as of 2026-12-13: the
# mirror used to be a repository of its own, and a link out of it had
# nothing to point at.
SPOOF_LINKS=(
    "linux/0006-proc-keep-kallsyms-iomem-ioports-and-misc-out-of-an-apps-reach.patch"
    "linux/0008-proc-the-maps-filter-keeps-the-host-s-libraries-and-hides-its-binaries.patch"
    "linux/0010-fs-the-path-policy-hides-a-path-from-a-named-process.patch"
    "linux/0016-fs-the-path-policy-s-table-holds-1024-rules.patch"
    "linux/0017-fs-an-armed-app-reads-the-tablets-memory-not-the-hosts.patch"
    "linux/0018-fs-proc-hide-the-port-s-own-boot-from-the-apps.patch"
    "linux/0021-kernel-the-apps-are-told-the-phone-s-own-release-string-and-machine.patch"
    "linux/0022-fs-the-path-policy-takes-its-uid-from-the-publisher.patch"
    "linux/0030-fs-an-armed-app-reads-the-phone-s-cpuinfo-not-the-hosts.patch"
    "android/bionic/0001-aopc-the-identity-the-table-the-cores-the-enumeration-and-the-CPU-file.patch"
    "android/bionic/0002-aopc-an-armed-process-gets-a-property-area-of-its-own.patch"
    "android/bionic/0003-aopc-the-identity-is-armed-by-the-uid-and-the-guest-s-CPU-file-is-the-port-s-own.patch"
    "android/frameworks/base/0018-aopc-the-zygote-arms-the-fork-and-carries-the-identity.patch"
    "android/frameworks/base/0023-aopc-the-package-manager-hides-a-package-from-the-apps.patch"
)

# The instruments: the port's own tools, adapted so they can run from here.
# They are adapted, not copied: see tools/adapt.py.
SPOOF_TOOLS=(
    "tools/identity-ab.sh|tools/identity-ab.sh"
    "tools/identity-hotswap.sh|tools/identity-hotswap.sh"
    "tools/aopc-path-policy.sh|tools/aopc-path-policy.sh"
    "tools/aopc-path-probe.c|tools/aopc-path-probe.c"
    "tools/test-control-daemon.sh|tools/test-control-daemon.sh"
    "tools/test-identity-reader.sh|tools/test-identity-reader.sh"
    "tools/refresh-control-uids.sh|tools/refresh-control-uids.sh"
    "tools/aopc-trace.sh|tools/aopc-trace.sh"
    "tools/product-build-prop.py|tools/product-build-prop.py"
)

# The retired instruments: the ones that read the module's own config, which
# is gone.  They are kept because they are part of the record, and they are
# kept in their own folder because they cannot run against this port any more.
SPOOF_RETIRED=(
    "tools/identity-templates.py|tools/retired/identity-templates.py"
    "tools/clone-device.py|tools/retired/clone-device.py"
)
