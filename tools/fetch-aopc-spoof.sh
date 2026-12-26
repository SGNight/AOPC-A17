#!/bin/bash
# fetch-aopc-spoof.sh -- RETIRED.  The module is gone, and so is its repository.
#
# What this script used to do: clone the module's own repository
# (github.com/SGNight/aopc-spoof) into tools/aopc-spoof/, because the module
# was published on its own and fetched, not tracked.
#
# What is true now (2026-12-10):
#
#   * the module was retired on the device on 2026-12-07 -- it was moved out
#     of /data/adb/modules/ to /data/adb/.aopc-installs/old-modules/, and its
#     own configuration (/data/aopc/spoof.json, spoof-apps.json,
#     spoof-watch.list, identities*, backup/) was deleted with it;
#   * its own repository is gone from the public account's view: the API,
#     the page and the raw URL are all gone, so there is nothing to clone;
#   * the interception is compiled into the TREE now -- bionic, frameworks/base
#     and the kernel -- and the port's own control daemon does the rest.
#
# The whole of it lives in the aopc-spoof/ directory at the top of THIS
# repository: the source, the data, the patch series and the instruments, with
# a README that says what each layer answers and how it is built.  It was a
# repository of its own until 2026-12-13, and a clone of this tree then
# carried an empty aopc-spoof/ directory and no way to obtain its contents.
# The port's tree keeps the copies the build reads, and
# aopc-spoof/tools/check-drift.sh says whether the two still agree.
#
# So there is nothing to fetch.  This script says so and fails, loudly, rather
# than letting a clone that cannot succeed look like a step that worked.
set -euo pipefail

cat >&2 <<'EOF'
== the spoof module is retired ==

   The module is not on the device any more (2026-12-07) and its own
   repository is gone, so there is nothing to clone.

   The spoof is in the tree now:
     aopc-spoof/            the whole of it, with its own README
     patches/               the bionic, frameworks/base and linux series
     android_17/device/aopc/aopc/aopc_control.c   the control daemon
     android_17/device/aopc/aopc/identity/        the table, the list, the paths

   The port's tree is the build's input; aopc-spoof/ mirrors it, and
   aopc-spoof/tools/check-drift.sh says whether the two still agree.
EOF

exit 1
