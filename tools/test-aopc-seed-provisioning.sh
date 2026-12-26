#!/usr/bin/env bash
# The seed script's provisioning rule, on the host.
#
# The seed script is the device's own shell and runs as an init service, so the
# rule is tested by RUNNING IT: the lines between the "# --- Device
# provisioning" marker and the "# --- Device name" marker are taken out of the
# real file and run here with a stub PATH, where "settings", "pm", "log" and
# "locksettings" record what they were asked.
#
# The "pm" stub prints what the real "pm" prints for the flags it was given:
# with --components one line, without it the priority line AND the component.
# That is the trap this rule has to survive: a two-line answer must not be
# read as "the wizard is done", because writing device_provisioned=1 on a
# fresh install is what makes the wizard unreachable for good.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SEED="$ROOT/android_17/device/aopc/aopc/aopc_seed.sh"

info() { printf '  \033[0;36m%s\033[0m\n' "$*"; }
ok()   { printf '  \033[0;32mok\033[0m   %s\n' "$*"; }
die()  { printf 'setupwizard-seed: %s\n' "$*" >&2; exit 1; }

[[ -f "$SEED" ]] || die "no seed script at $SEED"

# --- the block under test ----------------------------------------------------
block() {
    awk '/^# --- Device provisioning/{flag=1; next} /^# --- Device name/{flag=0} flag' "$SEED"
}
BLOCK="$(block)"
[[ -n "$BLOCK" ]] || die "no provisioning block found in $SEED -- the markers moved?"
# The extraction has to have found the provisioning section and not
# something else: the section is the one that talks about device_provisioned.
grep -q 'device_provisioned' <<< "$BLOCK" ||
    die "the extracted block does not mention device_provisioned -- the markers moved?"

# --- the stubs ---------------------------------------------------------------
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
STUBDIR="$WORK/stubs"
CASEDIR="$WORK/case"
mkdir -p "$STUBDIR" "$CASEDIR"

# settings: answer the gets, record the puts.
cat > "$STUBDIR/settings" <<'STUB'
#!/bin/sh
case "$1" in
    get)
        case "$2" in
            global)
                case "$3" in
                    device_provisioned) echo "$STUB_PROVISIONED" ;;
                    *) echo "null" ;;
                esac ;;
            secure)
                case "$3" in
                    user_setup_complete) echo "$STUB_SETUP" ;;
                    *) echo "null" ;;
                esac ;;
            *) echo "null" ;;
        esac ;;
    put)
        echo "put $2 $3 $4" >> "$STUB_RECORD" ;;
esac
exit 0
STUB

# pm: the real pm's output shape for the flags it was given.
cat > "$STUBDIR/pm" <<'STUB'
#!/bin/sh
answer="$STUB_PM_ANSWER"
if [ -z "$answer" ]; then
    exit 1
fi
if [ "$answer" = "No activity found" ]; then
    echo "$answer"
    exit 1
fi
case " $* " in
    *" --components "*)
        echo "$answer" ;;
    *)
        echo "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true"
        echo "$answer" ;;
esac
exit 0
STUB

cat > "$STUBDIR/log" <<'STUB'
#!/bin/sh
echo "log $*" >> "$STUB_LOGFILE"
exit 0
STUB

cat > "$STUBDIR/locksettings" <<'STUB'
#!/bin/sh
case "$1" in
    get-disabled) echo "false" ;;
esac
exit 0
STUB

chmod +x "$STUBDIR/settings" "$STUBDIR/pm" "$STUBDIR/log" "$STUBDIR/locksettings"

# --- the cases ---------------------------------------------------------------
CASES=0
FAILED=0

# run_case <name> <pm answer> <provisioned> <setup complete> <expected puts>
run_case() {
    local name="$1" answer="$2" provisioned="$3" setup="$4" expect="$5"
    local record="$CASEDIR/record"
    : > "$record"
    CASES=$((CASES + 1))

    local out
    out=$(TAG=aopc_seed PATH="$STUBDIR:$PATH" \
        STUB_PROVISIONED="$provisioned" STUB_SETUP="$setup" \
        STUB_PM_ANSWER="$answer" STUB_RECORD="$record" STUB_LOGFILE="$CASEDIR/log" \
        sh -c "set -u; $BLOCK" 2>&1) || true

    local put_provisioned=0 put_setup=0
    grep -q 'put global device_provisioned' "$record" && put_provisioned=1
    grep -q 'put secure user_setup_complete' "$record" && put_setup=1

    local good=1
    case "$expect" in
        none)
            [[ "$put_provisioned" -eq 0 && "$put_setup" -eq 0 ]] || good=0 ;;
        both)
            [[ "$put_provisioned" -eq 1 && "$put_setup" -eq 1 ]] || good=0 ;;
        setup-only)
            [[ "$put_provisioned" -eq 0 && "$put_setup" -eq 1 ]] || good=0 ;;
        provision-only)
            [[ "$put_provisioned" -eq 1 && "$put_setup" -eq 0 ]] || good=0 ;;
    esac

    if [[ "$good" -eq 1 ]]; then
        ok "$name"
    else
        FAILED=$((FAILED + 1))
        printf '  \033[0;31mFAIL\033[0m %s\n' "$name"
        printf '       record: %s\n' "$(tr '\n' '|' < "$record")"
        printf '       output: %s\n' "$(printf '%s' "$out" | tr '\n' '|')"
    fi
}

# The wizard is pending: the device stays unprovisioned, so the lock screen
# stays down and the wizard owns the screen.
run_case "the wizard is pending: the bits are left alone" \
    "com.aopc.setupwizard/.MainActivity" 0 0 none

# The wizard is done: its activity is disabled and HOME is the launcher.
run_case "the wizard is done: both bits are written" \
    "com.android.launcher3/.uioverrides.QuickstepLauncher" 0 0 both

# The probe did not answer: fail closed.
run_case "the probe answered nothing: the bits are left alone" "" 0 0 none
run_case "the probe found no activity: the bits are left alone" \
    "No activity found" 0 0 none

# The bits are already there: nothing to write.
run_case "the bits are already set: nothing is written" \
    "com.android.launcher3/.uioverrides.QuickstepLauncher" 1 1 none

# One bit is missing and the other is not: only the missing one is written.
run_case "user_setup_complete is missing: only that one is written" \
    "com.android.launcher3/.uioverrides.QuickstepLauncher" 1 0 setup-only

if [[ "$FAILED" -eq 0 ]]; then
    printf 'OK (%s cases, 0 failed)\n' "$CASES"
else
    printf '%s FAIL out of %s cases\n' "$FAILED" "$CASES" >&2
    exit 1
fi
