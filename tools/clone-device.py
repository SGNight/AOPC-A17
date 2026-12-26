#!/usr/bin/env python3
"""clone-device.py -- copy a device's identity off it, over adb.

The player plugs their own phone or tablet into the port's PC, and this reads
that device's properties and its GPU strings, keeps them, and hands the port a
document it can use as a spoof.

    ./tools/clone-device.py --list                  # the devices adb can see
    ./tools/clone-device.py --serial R5CT30...      # capture that one
    ./tools/clone-device.py --out /tmp/phone.json   # write it here, push nothing
    ./tools/clone-device.py --serial R5CT30...      # capture and push it to the port

**What it reads.** ``adb shell getprop`` for the properties, and
``adb shell dumpsys SurfaceFlinger`` for the GPU: the GLES line carries the
vendor, the renderer and the version.  The **extension list** is in neither --
it is not a property, and the GLES line does not carry it -- so a clone has the
phone's GPU *name* and the port's 98-name Adreno list unless a probe is run on
the phone.  That is stated in the document itself, so nothing downstream has to
guess.

**What it selects.** The module's property table holds 256 names with 93-byte
values, and a real device reports around 1 200 properties.  So the document
keeps **all** of them (the cache) and the spoof table takes the **identity
subset**, chosen by the pattern list below -- a pattern list and not a list of
names, so a property the port has never heard of still contributes.

**What it leaves out.** Three kinds of name never reach the spoof table, and
the document says which ones and why, in ``dropped``:

  * the port's own tells -- they are **hidden**, not carried (a null in the
    table is the module's way of saying "this property does not exist here");
  * the names the **port** owns, because the port needs them for itself:
    ``ro.product.cpu.*`` (arm64-first boot-loops the port), ``ro.debuggable``
    (``adb root``) and ``ro.product.locale`` (the owner's own language);
  * a value the module would **cut**: 93 bytes or more is longer than the
    module's value slot, and a carried value that the module truncates is a
    value that lies.

**What it refuses.** A device that is itself an emulator, or whose GPU stack is
Mesa, is not a phone: the document is still written, but it carries the flags,
so nobody can apply it by accident.

The document's format is the plan's: docs/superpowers/plans/
2026-11-28-device-clone-identity.md, section 5.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import time

# ---------------------------------------------------------------------------
# the selection

# The names that make up a device's identity.  A pattern list, not a list of
# names: a property the port has never heard of still contributes.
SELECT = (
    "ro.product.",
    "ro.build.",
    "ro.hardware",
    "ro.boot.hardware",
    "ro.board.",
    "ro.soc.",
    "ro.carrier.",
    "ro.zygote",
    "ro.debuggable",
    "ro.first_api_level",
    "dalvik.vm.isa.",
    "gsm.",
)

# The port's own x86 tells.  A real device does not have them, so the clone
# hides them -- the module's way of saying "this property does not exist here".
# A null in the table is a hide; a value is a value.
#
# They are hidden WHATEVER the source device says.  The value that goes with
# one of them is itself a tell: the source's own value stays in all_props, for
# the record, and the table gets the null.
HIDE = (
    "ro.dalvik.vm.native.bridge",
    "ro.enable.native.bridge.exec",
    "ro.dalvik.vm.isa.arm",
    "ro.dalvik.vm.isa.arm64",
    "dalvik.vm.isa.x86.variant",
    "dalvik.vm.isa.x86.features",
    "dalvik.vm.isa.x86_64.variant",
    "dalvik.vm.isa.x86_64.features",
    "ro.kernel.qemu",
    "ro.boot.qemu",
    "ro.hardware.goldfish",
    "ro.hardware.ranchu",
    "ro.hardware.vbox86",
)

# The names the PORT owns, and the clone must not carry.  A clone merges into
# the port's own table, so the port's value stays either way -- and these are
# the names that would break the port itself if they came along.
EXCLUDE_PREFIX = (
    ("ro.product.cpu.",
     "the port owns this name: arm64-first makes the framework pick the arm64 "
     "side of the system, and the port boot-loops in the boot animation"),
)
EXCLUDE_NAMES = {
    "ro.debuggable":
        "the port needs adb root, and adbd refuses it when this is 0; the "
        "port's own table carries the app-scoped 0 and the image keeps the 1",
    "ro.product.locale":
        "the device's language is the owner's to choose, and the owner's "
        "choice is what Settings writes into persist.sys.locale; a clone that "
        "carried the phone's locale would fix the device's default at every boot",
}

# The guest's own properties: the port's guest runs on the host's GPU stack, so
# these are what the guest is told its GPU is.
GUEST = (
    "ro.hardware.egl",
    "ro.hardware.vulkan",
    "ro.bionic.arch",
    "ro.bionic.2nd_arch",
    "drm.gpu.vendor_name",
    "drm.gpu.display_vendor_name",
)

# The module's limits, read out of its own source (src/aopc-spoof.c).
MAX_PROPS = 256
MAX_VALUE = 93

# The tells that say "this device is not a phone".  The document carries them
# as flags; the flags are warnings, not refusals -- the port itself is the
# proof that the check works, because its GPU stack is Mesa.
EMULATOR_HARDWARE = ("goldfish", "ranchu", "vbox86", "cutf_cvm")


class CloneError(Exception):
    """Something the player has to fix."""


# ---------------------------------------------------------------------------
# adb


def adb(serial, *args, timeout=90):
    """Run adb for one device and return its output."""
    cmd = ["adb"] + (["-s", serial] if serial else []) + list(args)
    try:
        proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise CloneError("adb timed out: %s" % " ".join(cmd))
    if proc.returncode != 0:
        raise CloneError("adb failed (%d): %s\n%s"
                         % (proc.returncode, " ".join(cmd), proc.stderr.strip()))
    return proc.stdout


def adb_devices():
    """The devices adb can see, as (serial, state) pairs."""
    out = adb(None, "devices")
    devices = []
    for line in out.splitlines()[1:]:
        line = line.strip()
        if not line:
            continue
        parts = line.split()
        if len(parts) >= 2:
            devices.append((parts[0], parts[1]))
    return devices


# ---------------------------------------------------------------------------
# the capture


def parse_getprop(text):
    """``[ro.foo]: [value]`` lines into a dict."""
    props = {}
    for line in text.splitlines():
        line = line.strip()
        if not line.startswith("[") or "]: [" not in line:
            continue
        key, _, value = line.partition("]: [")
        props[key[1:]] = value.rstrip("]")
    return props


def parse_gles(dumpsys):
    """The GLES line of ``dumpsys SurfaceFlinger`` -> (vendor, renderer, version).

    The line reads ``GLES: <vendor>, <renderer>, <version>``; the renderer may
    contain commas, so the version is found from its own start and the vendor
    is what is left in front of the first comma.
    """
    for line in dumpsys.splitlines():
        line = line.strip()
        if not line.startswith("GLES:"):
            continue
        body = line[len("GLES:"):].strip()
        idx = body.rfind("OpenGL ES ")
        if idx < 0:
            continue
        version = body[idx:].strip()
        head = body[:idx].rstrip().rstrip(",").strip()
        vendor, _, renderer = head.partition(",")
        return vendor.strip(), renderer.strip(), version
    return None


def version_suffix(version):
    """The drirc's force_gl_version_suffix: the tail after "OpenGL ES 3.2 ".

    Mesa's own GL_VERSION is "OpenGL ES 3.2 <tail>", and the drirc replaces
    the tail, so the two have to be split the same way the driver splits them.
    """
    for prefix in ("OpenGL ES 3.2 ", "OpenGL ES 3.1 ", "OpenGL ES 3.0 "):
        if version.startswith(prefix):
            return version[len(prefix):]
    return ""


def gles_version_number(version):
    """The GLES version as a number: "OpenGL ES 3.2 …" -> 3.2.

    The drirc's force_gl_version takes a number, not a string, so the version
    the capture carries is split into its number and its tail.
    """
    match = re.match(r"OpenGL ES (\d+)\.(\d+)", version or "")
    if not match:
        return 0
    return round(int(match.group(1)) + int(match.group(2)) / 10.0, 1)


def excluded_reason(name):
    """Why the port owns this name -- or None, when it does not."""
    for prefix, reason in EXCLUDE_PREFIX:
        if name.startswith(prefix):
            return reason
    return EXCLUDE_NAMES.get(name)


def select(props):
    """The identity subset: the names the patterns name, and nothing else.

    Three kinds of name are left out, and the last two are reported in
    ``dropped`` with the reason:

      * the port's own tells (HIDE) -- they are hidden, not carried, and the
        hides list says so;
      * the names the port owns (EXCLUDE) -- the port needs them for itself;
      * a value the module would cut -- a value of 93 bytes or more is longer
        than the module's VALUE_LEN, and the module cuts it with a warning.
        Carrying it would put a value in the document that the module cannot
        hold.
    """
    chosen = {}
    dropped = {}
    for name, value in sorted(props.items()):
        if not value:
            continue
        if name in HIDE:
            continue
        reason = excluded_reason(name)
        if reason:
            dropped[name] = {"reason": reason, "bytes": len(value)}
            continue
        if len(value) >= MAX_VALUE:
            dropped[name] = {
                "reason": "the value is %d bytes long, and the module cuts at %d"
                          % (len(value), MAX_VALUE),
                "bytes": len(value),
            }
            continue
        if any(name.startswith(p) for p in SELECT):
            chosen[name] = value
    return chosen, dropped


def build_hides(props):
    """The port's x86 tells, as nulls -- always.

    The hide list is the port's own tells, so the clone hides them whatever
    the source device says: a value that goes with a tell is a tell.  The
    source's own value stays in all_props, for the record.
    """
    return {name: None for name in HIDE}


def build_guest(props):
    """The guest's own properties, when the device has them."""
    return {name: props[name] for name in GUEST if props.get(name)}


def tells(props, gles):
    """What says "this device is not a phone"."""
    flags = []
    for name in ("ro.kernel.qemu", "ro.boot.qemu"):
        if props.get(name) == "1":
            flags.append("%s=1" % name)
    hardware = props.get("ro.hardware", "")
    if hardware in EMULATOR_HARDWARE:
        flags.append("ro.hardware=%s" % hardware)
    fingerprint = props.get("ro.build.fingerprint", "")
    for needle in ("generic", "sdk_gphone", "emulator", "vbox"):
        if needle in fingerprint:
            flags.append("the fingerprint says %r" % needle)
            break
    if gles:
        vendor, renderer, version = gles
        if "mesa" in vendor.lower() or "mesa" in renderer.lower() or "mesa" in version.lower():
            flags.append("the GPU stack is Mesa (%s)" % renderer)
    return flags


# ---------------------------------------------------------------------------
# the document


def identity_name(props):
    """A name for the identity: the model, made safe for a file name."""
    model = (props.get("ro.product.model") or props.get("ro.product.name")
             or props.get("ro.product.device") or "device")
    name = re.sub(r"[^a-z0-9]+", "-", model.lower()).strip("-")
    return name or "device"


def build_document(props, gles, name):
    """The document: what the port reads, and the whole capture beside it."""
    model = props.get("ro.product.model", "")
    brand = props.get("ro.product.brand", "")
    chosen, dropped = select(props)
    document = {
        "version": 1,
        "name": name,
        "captured": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "source": {
            "model": model,
            "brand": brand,
            "manufacturer": props.get("ro.product.manufacturer", ""),
            "device": props.get("ro.product.device", ""),
            "board": props.get("ro.product.board", ""),
            "android": props.get("ro.build.version.release", ""),
            "sdk": props.get("ro.build.version.sdk", ""),
            "fingerprint": props.get("ro.build.fingerprint", ""),
        },
        "props": chosen,
        "hides": build_hides(props),
        "guest_props": build_guest(props),
        "gl_version": gles[2] if gles else "",
        "gl_vendor": gles[0] if gles else "",
        "gl_renderer": gles[1] if gles else "",
        "gl_version_suffix": version_suffix(gles[2]) if gles else "",
        "gl_gles_version": gles_version_number(gles[2]) if gles else 0,
        "dropped": dropped,
        "all_props": props,
    }
    document["tells"] = tells(props, gles)
    if not gles:
        document["tells"].append("no GLES line in dumpsys SurfaceFlinger")
    if not document["gl_version_suffix"] and gles:
        document["tells"].append("the GL_VERSION does not start with 'OpenGL ES 3.x '")
    return document


def check_limits(document, port_props=None):
    """The module's limits, checked before anything is written.

    The merged table is the port's own names plus the clone's, because the
    module's table holds one set of names: the clone replaces the ones it
    carries and adds the ones it does not.
    """
    problems = []
    names = set(document["props"]) | set(document["hides"])
    if port_props:
        merged = names | set(port_props)
        if len(merged) > MAX_PROPS:
            problems.append("the merged table would hold %d names, and the module's limit is %d"
                            % (len(merged), MAX_PROPS))
    elif len(names) > MAX_PROPS:
        problems.append("the clone carries %d names, and the module's limit is %d"
                        % (len(names), MAX_PROPS))
    for name, value in sorted(document["props"].items()):
        if len(value) >= MAX_VALUE:
            problems.append("%s is %d bytes long, and the module cuts at %d"
                            % (name, len(value), MAX_VALUE))
    return problems


# ---------------------------------------------------------------------------
# the port


def port_serial(explicit=None):
    """The port's adb serial, from the port's own tool."""
    if explicit:
        return explicit
    tools = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                         "tools", "port-device.sh")
    if not os.path.isfile(tools):
        raise CloneError("the port's tool is not there (%s)" % tools)
    out = subprocess.run(["bash", "-c", ". %s && port_serial" % tools],
                         capture_output=True, text=True)
    serial = out.stdout.strip()
    if not serial:
        raise CloneError("the port's address did not resolve (tools/port-device.sh)")
    return serial


def read_port_table(serial):
    """The port's live table's names, so the merged size can be checked.

    The hidden names count too: a null is a slot in the module's table like any
    other value.
    """
    try:
        out = adb(serial, "shell", "cat", "/data/aopc/spoof.json", timeout=30)
    except CloneError:
        return None
    try:
        table = json.loads(out)
    except ValueError:
        return None
    props = table.get("defaults", {}).get("props", {})
    return set(props)


def push_document(serial, document):
    """Put the document on the port and add it to the manifest."""
    name = document["name"]
    directory = "/data/aopc/identities"
    adb(serial, "shell", "mkdir", "-p", directory)
    adb(serial, "shell", "chmod", "0755", directory)
    local = "/tmp/aopc-clone-%s.json" % name
    with open(local, "w") as fh:
        json.dump(document, fh, indent=1, sort_keys=True)
    adb(serial, "push", local, "%s/%s.json" % (directory, name))
    adb(serial, "shell", "chmod", "0644", "%s/%s.json" % (directory, name))

    manifest_path = "/data/aopc/identities.json"
    try:
        current = json.loads(adb(serial, "shell", "cat", manifest_path, timeout=30))
    except (CloneError, ValueError):
        current = {"version": 1, "identities": []}
    entries = [e for e in current.get("identities", []) if e.get("name") != name]
    entries.append({
        "name": name,
        "file": "%s.json" % name,
        "captured": document["captured"],
        "model": document["source"]["model"],
        "brand": document["source"]["brand"],
        "android": document["source"]["android"],
        "sdk": document["source"]["sdk"],
        "tells": document["tells"],
    })
    current["version"] = 1
    current["identities"] = sorted(entries, key=lambda e: e.get("name", ""))
    local_manifest = "/tmp/aopc-identities.json"
    with open(local_manifest, "w") as fh:
        json.dump(current, fh, indent=1, sort_keys=True)
    adb(serial, "push", local_manifest, manifest_path)
    adb(serial, "shell", "chmod", "0644", manifest_path)
    return "%s/%s.json" % (directory, name)


# ---------------------------------------------------------------------------
# main


def pick_device(explicit):
    """The device to clone: the one that was named, or the only one there is."""
    if explicit:
        return explicit
    devices = [(s, state) for s, state in adb_devices() if state == "device"]
    if not devices:
        raise CloneError("adb sees no device (plug the phone in, and say yes to the prompt)")
    if len(devices) > 1:
        listed = ", ".join(s for s, _ in devices)
        raise CloneError("there is more than one device (%s); name the one with --serial" % listed)
    return devices[0][0]


def main(argv):
    parser = argparse.ArgumentParser(
        description="Copy a device's identity off it, over adb, and hand the port a spoof.")
    parser.add_argument("--list", action="store_true",
                        help="list the devices adb can see and stop")
    parser.add_argument("--serial", help="the device to clone")
    parser.add_argument("--port-serial", help="the port (default: the port's own tool)")
    parser.add_argument("--name", help="the identity's name (default: the model, made safe)")
    parser.add_argument("--out", help="write the document here and push nothing")
    parser.add_argument("--no-push", action="store_true",
                        help="do not put the document on the port")
    args = parser.parse_args(argv)

    if args.list:
        for serial, state in adb_devices():
            print("%-24s %s" % (serial, state))
        return 0

    serial = pick_device(args.serial)
    print("== cloning %s" % serial)
    props = parse_getprop(adb(serial, "shell", "getprop"))
    if not props:
        raise CloneError("%s answered no properties" % serial)
    gles = parse_gles(adb(serial, "shell", "dumpsys", "SurfaceFlinger"))
    name = args.name or identity_name(props)
    document = build_document(props, gles, name)

    print("   %d properties, %d in the identity subset, %d hidden, %d left out"
          % (len(props), len(document["props"]), len(document["hides"]),
             len(document["dropped"])))
    for name, info in sorted(document["dropped"].items()):
        print("   -- %s was left out: %s" % (name, info["reason"]))
    if gles:
        print("   the GPU: %s / %s / %s" % gles)
        print("   the GLES version number: %s" % document["gl_gles_version"])
    else:
        print("   the GPU: no GLES line in dumpsys SurfaceFlinger")

    port = None
    table = None
    if not args.no_push and not args.out:
        port = port_serial(args.port_serial)
        table = read_port_table(port)
    problems = check_limits(document, table)
    if problems:
        for problem in problems:
            print("   !! %s" % problem)
    if document["tells"]:
        for flag in document["tells"]:
            print("   !! this is not a phone: %s" % flag)

    if args.out:
        with open(args.out, "w") as fh:
            json.dump(document, fh, indent=1, sort_keys=True)
        print("   written to %s" % args.out)
        return 0

    if args.no_push:
        print("   nothing pushed (--no-push)")
        return 0

    path = push_document(port, document)
    print("   pushed to %s" % path)
    print("   the manifest is /data/aopc/identities.json")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except CloneError as error:
        print("!! %s" % error, file=sys.stderr)
        sys.exit(1)
