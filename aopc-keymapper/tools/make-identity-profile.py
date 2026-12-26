#!/usr/bin/env python3
"""make-identity-profile.py -- build an identity profile out of the port's own table.

A profile is the port's own identity table with one device's values in it.  It is
not a new format: it is the SAME flat file the port's reader parses
(``name=value`` per line, and ``absent.name`` for a property that must not
exist), with a header of ``#`` comments that the reader skips.

    make-identity-profile.py <device.json> <port-table> <out.env>

The guest's cpuinfo is the other half of a device: the port's own file names
one SoC, and a profile that claims another one carries its own cpuinfo beside
it (\"<out without .env>.cpuinfo.txt\").  The file is the port's own, with the
Hardware line's SoC changed: the shape, the core count and the Features line
are the translator's, and a profile does not change them.

**Why the port's table is the base.**  The port's table is not a list of device
facts: it is the port's own table with the port's own hygiene in it -- the
``absent.`` entries that hide the x86 tells, the port's own services, the adb
bookkeeping and the debug switches.  A profile that did not carry them would
hand an armed app a better view of the port than the port's own table does.
So the profile IS the port's table, and only the device's names move.

**What moves.**  The device's own names: the model, the brand, the build layer
(the fingerprint, the dates, the build id) and the SoC.  Every other name --
the carrier, the crypto state, the ABI list, the ART variants, the platform's
own extensions -- is the port's, and stays.

**The Android version is the port's.**  ``Build.VERSION.SDK_INT`` and
``Build.VERSION.RELEASE`` are the platform's own and the framework does not
let the table write them (frameworks/base patch 0025 says so in its own
comment).  So a profile that claimed Android 14 would leave the app saying
"SDK 37" and "release 17" while its fingerprint said 14: the table would be
lying in a way no app could miss.  Every profile therefore claims the port's
own platform version, and the profile's build layer is rebuilt around it.

**The CPU is the other half.**  The guest's ``/proc/cpuinfo`` is the port's
own file, it is bind-mounted at every boot, and it names one SoC.  A profile
whose SoC is a different one needs that file rewritten, and the file is the
boot's -- so the profile says ``requires-reboot: cpuinfo`` and the Device
Manager asks the player for the reboot.

The device's own facts live in a small JSON file next to this one, and this
script is the only thing that turns them into a table: one place, so a
profile cannot be half-updated.
"""

import argparse
import json
import os
import re
import sys

# The partitions that carry their own build layer.  A phone builds one
# fingerprint and copies it into every partition, and the port's own table does
# the same, so a profile does too.
PARTITIONS = ("", "odm.", "product.", "system.", "system_ext.", "vendor.",
              "vendor_dlkm.")


def read_table(path):
    """The port's table: an ordered map of name -> value, or None for absent.

    A comment and a blank line are dropped: the profile carries its own
    header, and the port's comments are the port's prose about the port.
    """
    table = {}
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("absent."):
                name = line[len("absent."):]
                if name in table:
                    raise ValueError("%s: %s is there twice" % (path, name))
                table[name] = None
                continue
            name, _, value = line.partition("=")
            if not name or not _:
                raise ValueError("%s: %r is not a property" % (path, line))
            if name in table:
                raise ValueError("%s: %s is there twice" % (path, name))
            table[name] = value
    return table


def derived(device):
    """The strings that are a function of the device's own facts.

    The shape is the port's own: ``<brand>/<product>/<device>:<release>/
    <build id>/<incremental>:<type>/<tags>``, and a description of the same
    facts in the order a build writes them.
    """
    brand = device["brand"]
    product = device["product"]
    dev = device["device"]
    android = device["android"]
    build_id = device["build_id"]
    incremental = device["incremental"]
    build_type = "user"
    tags = "release-keys"
    return {
        "fingerprint": "%s/%s/%s:%s/%s/%s:%s/%s" % (
            brand, product, dev, android, build_id, incremental, build_type,
            tags),
        # The description and the flavor are made of the PRODUCT name and
        # ro.build.product is the DEVICE codename: the model code is a name and
        # not a build name, and a phone answers "gts9uwifixx-user" and not
        # "SM-X910-user".
        "description": "%s-%s %s %s %s %s" % (
            product, build_type, android, build_id, incremental, tags),
        "flavor": "%s-%s" % (product, build_type),
        "display_id": build_id,
        "build_id": build_id,
        "incremental": incremental,
        "build_type": build_type,
        "tags": tags,
    }


def build(base, device):
    """The profile: the port's table with the device's names in it."""
    props = dict(base)
    out = derived(device)

    # The device itself.
    props["ro.product.model"] = device["model"]
    props["ro.product.name"] = device["product"]
    props["ro.product.device"] = device["device"]
    props["ro.product.brand"] = device["brand"]
    props["ro.product.manufacturer"] = device["manufacturer"]
    props["ro.product.board"] = device["board"]
    props["ro.product.odm.device"] = device["device"]
    props["ro.product.odm.name"] = device["product"]
    props["ro.product.product.device"] = device["device"]
    props["ro.product.product.name"] = device["product"]
    props["ro.product.system.brand"] = device["brand"]
    props["ro.product.system.device"] = device["device"]
    props["ro.product.system.manufacturer"] = device["manufacturer"]
    props["ro.product.system.model"] = device["model"]
    props["ro.product.system.name"] = device["product"]
    props["ro.product.system_ext.device"] = device["device"]
    props["ro.product.system_ext.name"] = device["product"]
    props["ro.product.vendor.device"] = device["device"]
    props["ro.product.vendor.name"] = device["product"]
    props["ro.product.vendor_dlkm.device"] = device["device"]
    props["ro.product.vendor_dlkm.name"] = device["product"]

    # The platform the device claims to run.
    props["ro.hardware"] = device["hardware"]
    props["ro.boot.hardware"] = device["hardware"]
    # The GPU's NAME: the only part of the GPU a phone carries in a property,
    # and the one the game's own code reads (ro.hardware.egl).  The GPU's
    # MODEL -- "Adreno 730" -- is in no property at all, so it is the
    # profile's own header and not the table.
    if device.get("gpu"):
        props["ro.hardware.egl"] = device["gpu"]
        props["ro.hardware.vulkan"] = device["gpu"]
    props["ro.board.platform"] = device["platform"]
    props["ro.soc.manufacturer"] = device["soc_manufacturer"]
    props["ro.soc.model"] = device["soc_model"]
    # The SoC's own name, in the two names a phone carries it in.  The port
    # answered neither, and a game that asks for the chip's name found an
    # empty answer where a phone gives one.
    if device.get("chipname"):
        props["ro.chipname"] = device["chipname"]
        props["ro.hardware.chipname"] = device["chipname"]
    props["ro.display.series"] = device["title"]
    props["ro.build.characteristics"] = device["characteristics"]

    # The build layer.  The version names are the port's platform: the
    # framework does not let the table write Build.VERSION.SDK_INT or
    # Build.VERSION.RELEASE, so the table must not claim another Android.
    props["ro.build.version.release"] = device["android"]
    props["ro.build.version.sdk"] = device["sdk"]
    props["ro.build.version.release_or_codename"] = device["android"]
    props["ro.build.version.release_or_preview_display"] = device["android"]
    props["ro.build.version.security_patch"] = device["security_patch"]
    props["ro.build.date"] = device["build_date"]
    props["ro.build.date.utc"] = device["build_date_utc"]
    props["ro.build.fingerprint"] = out["fingerprint"]
    props["ro.build.description"] = out["description"]
    props["ro.build.display.id"] = out["display_id"]
    props["ro.build.flavor"] = out["flavor"]
    props["ro.build.host"] = device["build_host"]
    props["ro.build.product"] = device["device"]
    props["ro.build.tags"] = out["tags"]
    props["ro.build.type"] = out["build_type"]
    # The build id is NOT in the port's table: the port's table and the
    # image's build id are the same string today, so the table never had to
    # carry it.  A profile claims a different device, and a build id left out
    # of the table is the IMAGE's build id -- the port's own, and a leak.
    props["ro.build.id"] = out["build_id"]

    # Every partition carries the same build.
    #
    # The INCREMENTAL is one of them: the port's own table carries it, and a
    # profile that left the port's own there would answer the game with the
    # port's build number while its fingerprint named the device's.
    for part in PARTITIONS:
        prefix = "ro.%sbuild." % part
        props[prefix + "fingerprint"] = out["fingerprint"]
        props[prefix + "date"] = device["build_date"]
        props[prefix + "date.utc"] = device["build_date_utc"]
        props[prefix + "version.incremental"] = out["incremental"]
    props["ro.vendor.build.security_patch"] = device["security_patch"]

    if device.get("official_release"):
        props["ro.build.official.release"] = "true"

    return props, out


def header(device, out, reboot):
    """The profile's own header: the reader skips it, and a person reads it."""
    lines = [
        "# aopc identity profile: 1",
        "# name: %s" % device["name"],
        "# title: %s" % device["title"],
        "# android: %s (sdk %s)" % (device["android"], device["sdk"]),
        "# soc: %s %s" % (device["soc_manufacturer"], device["soc_model"]),
        "# fingerprint: %s" % out["fingerprint"],
        "# needs: %s" % (reboot or "none"),
        "#",
        "# The port's own table with this device's values in it.  Every",
        "# \"absent.\" entry below is the port's own hygiene and it stays:",
        "# those are the properties that must NOT exist for an armed app,",
        "# and they are what hides the port from the games.",
        "#",
        "# source: %s" % device["source"],
    ]
    # The GPU's own half: the name, the model's name and the three strings the
    # driver tells the app (the vendor, the renderer and the version's tail).
    extra = []
    if device.get("gpu_model"):
        extra.append("# gpu: %s" % device["gpu_model"])
    if device.get("gl_vendor"):
        extra.append("# gl vendor: %s" % device["gl_vendor"])
    if device.get("gl_renderer"):
        extra.append("# gl renderer: %s" % device["gl_renderer"])
    if device.get("gl_version_suffix"):
        extra.append("# gl version suffix: %s" % device["gl_version_suffix"])
    lines[5:5] = extra
    if device.get("notes"):
        lines.append("#")
        for note in device["notes"].splitlines():
            lines.append("# %s" % note)
    return lines


def render(props, device, out, reboot):
    lines = header(device, out, reboot)
    lines.append("")
    for name in sorted(props):
        value = props[name]
        if value is None:
            lines.append("absent.%s" % name)
        else:
            lines.append("%s=%s" % (name, value))
    return "\n".join(lines) + "\n"


def main(argv):
    parser = argparse.ArgumentParser(
        description="Build an identity profile out of the port's own table.")
    parser.add_argument("device", help="the device's own facts (JSON)")
    parser.add_argument("table", help="the port's own identity table")
    parser.add_argument("out", help="the profile to write")
    parser.add_argument("--cpuinfo", help="the port's own guest cpuinfo")
    args = parser.parse_args(argv)

    with open(args.device, encoding="utf-8") as handle:
        device = json.load(handle)
    base = read_table(args.table)
    props, out = build(base, device)

    # The guest's cpuinfo: the port's own file names one SoC, and a
    # profile whose SoC is a different one carries its own.  The file is the
    # port's own with the Hardware line's SoC changed -- the shape, the core
    # count and the Features line are the translator's.
    needs = "none"
    side = os.path.splitext(args.out)[0] + ".cpuinfo.txt"

    # The device's OWN cpuinfo, when the facts name one: the cores of a phone are
    # not the port's own, so the file is the device's own and it is written whole.
    own_cpuinfo = device.get("cpuinfo")
    if own_cpuinfo:
        path = os.path.join(os.path.dirname(os.path.abspath(args.device)), own_cpuinfo)
        with open(path, encoding="utf-8") as handle:
            text = handle.read()
        with open(side, "w", encoding="utf-8") as handle:
            handle.write(text)
        needs = "cpuinfo"
        print("%s: the guest cpuinfo for %s" % (side, device["soc_model"]))
    else:
        cpuinfo = args.cpuinfo or os.path.join(
            os.path.dirname(os.path.abspath(args.table)), "..", "houdini", "etc",
            "houdini", "cpuinfo.arm64.txt")
        if os.path.isfile(cpuinfo):
            with open(cpuinfo, encoding="utf-8") as handle:
                text = handle.read()
            match = re.search(r"^Hardware\s*:\s*(.+)$", text, re.MULTILINE)
            if match and device["soc_model"] not in match.group(1):
                needs = "cpuinfo"
                own = re.sub(r"^(Hardware\s*:\s*).+$",
                             r"\g<1>Qualcomm Technologies, Inc " + device["soc_model"],
                             text, count=1, flags=re.MULTILINE)
                with open(side, "w", encoding="utf-8") as handle:
                    handle.write(own)
                print("%s: the guest cpuinfo for %s" % (side, device["soc_model"]))

    text = render(props, device, out, needs)
    # The directory is made here and not expected to be there: the tool is run
    # on a fresh checkout as often as not.
    directory = os.path.dirname(os.path.abspath(args.out))
    if directory:
        os.makedirs(directory, exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as handle:
        handle.write(text)
    print("%s: %d names, needs %s" % (args.out, len(props), needs))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))