#!/system/bin/sh
#
# aopc_ksu_check -- report whether the KernelSU driver is alive, for humans and
# for ./build.sh test.
#
# The driver is built into the kernel (CONFIG_KSU=y), so there is no .ko to
# look for and no manager-side daemon yet at this point. What proves it is
# alive is its symbols in the live kernel: /proc/kallsyms lists every built-in
# symbol by name (addresses may be hidden by kptr_restrict; names are not).
# dmesg would also do, but the quiet boot entry runs loglevel=1, which keeps
# KSU's pr_info off the console -- while `log` always reaches logcat, which is
# what the test harness reads.
#
# Runs once at boot (init service aopc-ksu-check). Exit 0 either way: a missing
# driver is a fact to report, not a boot failure.
set -u

TAG="aopc_ksu"
if grep -q "kernelsu_init" /proc/kallsyms 2>/dev/null; then
    log -t "$TAG" "driver present (kernelsu_init in kallsyms)"
    setprop vendor.aopc.ksu 1 2>/dev/null || true
    echo "aopc_ksu_check: driver present"
    exit 0
else
    log -t "$TAG" "driver MISSING (no kernelsu symbols in kallsyms)"
    setprop vendor.aopc.ksu 0 2>/dev/null || true
    echo "aopc_ksu_check: driver MISSING"
    exit 0
fi
