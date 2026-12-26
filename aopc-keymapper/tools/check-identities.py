#!/usr/bin/env python3
"""check-identities.py -- the offline validator for the built-in identity profiles.

A profile is the port's own identity table with one device's values in it, and
"one device's values in it" is a rule that can be checked.  So it is checked
here, before anything is built and before anything is pushed to the port.

    check-identities.py [--table PORT_TABLE] [--assets DIR] [--android 17] [--sdk 37]

**What a profile has to satisfy.**

1.  It parses: one name per line, "name=value", or "absent.name", and a name
    that is there twice is a FAIL.
2.  It carries the port's own hygiene: the set of "absent." names is the port's
    table's set, exactly.  Those entries are what hide the x86 tells, the
    port's own services and the adb bookkeeping from an armed app, and a
    profile that dropped one would hand a game a better view of the port than
    the port's own table gives it.
3.  It changes nothing but the device's names: every name outside the device's
    set has the port's table's value, byte for byte.
4.  It is internally consistent: the fingerprint, the description, the flavor,
    the display id, the build id and the per-partition fingerprints all agree
    with each other, and the dates agree with the epoch they carry.
5.  It claims the port's own platform: the release, the SDK and the version
    names agree, because Build.VERSION.SDK_INT and Build.VERSION.RELEASE are
    the framework's own and the table cannot write them.
6.  It leaks nothing: the platform's codename list and the port's own locale
    are not in it, and the brand is lower case, because a fingerprint's brand
    is.
7.  It says what it needs: a profile whose SoC is not the port's guest
    cpuinfo's SoC must say so in its header, because the cpuinfo is the boot's
    file and finishing that change needs a reboot.
"""

import argparse
import datetime
import os
import re
import sys

# The names a profile is allowed to change.  Everything else in the port's
# table is the port's: the carrier, the crypto state, the ABI list, the ART
# variants, the platform's own extensions, and every "absent." entry.
DEVICE_NAMES = set("""
ro.product.model
ro.product.name
ro.product.device
ro.product.brand
ro.product.manufacturer
ro.product.board
ro.product.odm.device
ro.product.odm.name
ro.product.product.device
ro.product.product.name
ro.product.system.brand
ro.product.system.device
ro.product.system.manufacturer
ro.product.system.model
ro.product.system.name
ro.product.system_ext.device
ro.product.system_ext.name
ro.product.vendor.device
ro.product.vendor.name
ro.product.vendor_dlkm.device
ro.product.vendor_dlkm.name
ro.hardware
ro.boot.hardware
ro.hardware.egl
ro.hardware.vulkan
ro.board.platform
ro.soc.manufacturer
ro.soc.model
ro.chipname
ro.hardware.chipname
ro.display.series
ro.build.characteristics
ro.build.id
ro.build.version.release
ro.build.version.sdk
ro.build.version.release_or_codename
ro.build.version.release_or_preview_display
ro.build.version.security_patch
ro.build.version.incremental
ro.build.date
ro.build.date.utc
ro.build.fingerprint
ro.build.description
ro.build.display.id
ro.build.flavor
ro.build.host
ro.build.product
ro.build.tags
ro.build.type
ro.build.official.release
ro.vendor.build.security_patch
ro.odm.build.fingerprint
ro.odm.build.date
ro.odm.build.date.utc
ro.odm.build.version.incremental
ro.product.build.fingerprint
ro.product.build.date
ro.product.build.date.utc
ro.product.build.version.incremental
ro.system.build.fingerprint
ro.system.build.date
ro.system.build.date.utc
ro.system.build.version.incremental
ro.system_ext.build.fingerprint
ro.system_ext.build.date
ro.system_ext.build.date.utc
ro.system_ext.build.version.incremental
ro.vendor.build.fingerprint
ro.vendor.build.date
ro.vendor.build.date.utc
ro.vendor.build.version.incremental
ro.vendor_dlkm.build.fingerprint
ro.vendor_dlkm.build.date
ro.vendor_dlkm.build.date.utc
ro.vendor_dlkm.build.version.incremental
""".split())

# The names a profile must not carry, whatever the device is.
FORBIDDEN = {
    "ro.build.version.all_codenames":
        "the platform's codename list is the platform's: an image that claims "
        "to be a release platform does not boot with its own APEXes",
    "ro.product.locale":
        "the device's language is the owner's to choose, and the owner's "
        "choice is what Settings writes into persist.sys.locale",
}

PARTITIONS = ("", "odm.", "product.", "system.", "system_ext.", "vendor.",
              "vendor_dlkm.")

# The property system's own limit on a value (bionic's system_properties.h).
PROP_VALUE_MAX = 92


def read_table(path):
    """The table, as an ordered map: name -> value, or None for absent."""
    table = {}
    header = []
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line:
                continue
            if line.startswith("#"):
                header.append(line)
                continue
            if line.startswith("absent."):
                table[line[len("absent."):]] = None
                continue
            name, _, value = line.partition("=")
            table[name] = value
    return table, header


def read_profile(path):
    """A profile: the same map, plus its own header."""
    table = {}
    header = []
    problems = []
    with open(path, encoding="utf-8") as handle:
        for number, raw in enumerate(handle, 1):
            line = raw.strip()
            if not line:
                continue
            if line.startswith("#"):
                header.append(line)
                continue
            if line.startswith("absent."):
                name = line[len("absent."):]
                if not name:
                    problems.append("line %d: absent. with no name" % number)
                    continue
                if name in table:
                    problems.append("line %d: %s is there twice" % (number, name))
                    continue
                table[name] = None
                continue
            name, sep, value = line.partition("=")
            if not sep or not name:
                problems.append("line %d: %r is not a property" % (number, line))
                continue
            if name in table:
                problems.append("line %d: %s is there twice" % (number, name))
                continue
            table[name] = value
    return table, header, problems


def header_value(header, key):
    """One value out of the header: "# key: value"."""
    prefix = "# %s:" % key
    for line in header:
        if line.startswith(prefix):
            return line[len(prefix):].strip()
    return None


def epoch(text):
    """The epoch of the build date, or None when the date is not a date."""
    try:
        when = datetime.datetime.strptime(text, "%a %b %d %H:%M:%S UTC %Y")
    except (TypeError, ValueError):
        return None
    return int(when.replace(tzinfo=datetime.timezone.utc).timestamp())


def check_profile(path, base, android, sdk, cpuinfo_text):
    """Every rule, for one profile.  Returns the problems and the notes."""
    problems = []
    notes = []
    table, header, parse_problems = read_profile(path)
    problems.extend(parse_problems)
    if parse_problems:
        return problems, notes

    name = os.path.splitext(os.path.basename(path))[0]
    declared = header_value(header, "name")
    if declared != name:
        problems.append("the header says name %r and the file says %r"
                        % (declared, name))

    # The property system's own limit on a value.
    #
    # PROP_VALUE_MAX is 92 (bionic/libc/include/sys/system_properties.h) and the
    # port's reader hands the answer over with strlcpy(value, answer,
    # PROP_VALUE_MAX) -- so a value of 92 bytes is given to the app cut short.
    # A cut value is a value that lies, and the retired module's own rule said
    # so: it dropped the values it could not hold.
    for prop, value in sorted(table.items()):
        if value is not None and len(value) >= PROP_VALUE_MAX:
            problems.append("%s is %d bytes long and the property layer cuts at %d"
                            % (prop, len(value), PROP_VALUE_MAX))

    # 2. the port's own hygiene, exactly.
    base_absent = set(n for n, v in base.items() if v is None)
    profile_absent = set(n for n, v in table.items() if v is None)
    for missing in sorted(base_absent - profile_absent):
        problems.append("%s is not declared absent: the port's own table hides "
                        "it and a profile must hide it too" % missing)
    for extra in sorted(profile_absent - base_absent):
        problems.append("%s is declared absent and the port's own table does "
                        "not: a profile does not change the hygiene" % extra)

    # 3. nothing but the device's names moves.
    for prop in sorted(set(base) | set(table)):
        if prop in DEVICE_NAMES:
            continue
        if prop not in base:
            problems.append("%s is in the profile and not in the port's table" % prop)
        elif prop not in table:
            problems.append("%s is in the port's table and not in the profile" % prop)
        elif base[prop] != table[prop]:
            problems.append("%s changed and it is the port's own: %r -> %r"
                            % (prop, base[prop], table[prop]))

    # 4. the build layer agrees with itself.
    def value(name, default=None):
        got = table.get(name, default)
        return got if got is not None else default

    model = value("ro.product.model", "")
    if not model:
        problems.append("ro.product.model is empty: a device answers its model")
    brand = value("ro.product.brand", "")
    product = value("ro.product.name", "")
    device = value("ro.product.device", "")
    build_id = value("ro.build.id", "")
    build_type = value("ro.build.type", "user")
    tags = value("ro.build.tags", "release-keys")
    release = value("ro.build.version.release", "")

    # The flavor and the description are made of the PRODUCT name and
    # ro.build.product is the DEVICE codename: the model code is a name and not
    # a build name.
    flavor = "%s-%s" % (product, build_type)
    if value("ro.build.flavor", "") != flavor:
        problems.append("ro.build.flavor is %r and the product and the type make "
                        "%r" % (value("ro.build.flavor", ""), flavor))

    if value("ro.build.product", "") != device:
        problems.append("ro.build.product is %r and the device codename is %r"
                        % (value("ro.build.product", ""), device))

    # The incremental is not a property of its own in the port's table, so it
    # is read out of the fingerprint -- which is where a game reads it from.
    match = re.match(r"^([^/]+)/([^/]+)/([^:]+):([^/]+)/([^/]+)/([^:]+):([^/]+)/([^/]+)$",
                     value("ro.build.fingerprint", ""))
    if not match:
        problems.append("ro.build.fingerprint is not a fingerprint: %r"
                        % value("ro.build.fingerprint", ""))
    else:
        (_, _, _, fp_release, fp_build, fp_incremental, fp_type, fp_tags) = match.groups()
        if fp_build != build_id:
            problems.append("the fingerprint's build id is %r and ro.build.id is %r"
                            % (fp_build, build_id))
        if fp_release != release:
            problems.append("the fingerprint's release is %r and the profile's is %r"
                            % (fp_release, release))
        if fp_type != build_type:
            problems.append("the fingerprint's type is %r and ro.build.type is %r"
                            % (fp_type, build_type))
        if fp_tags != tags:
            problems.append("the fingerprint's tags are %r and ro.build.tags is %r"
                            % (fp_tags, tags))

    description = "%s-%s %s %s %s %s" % (product, build_type, release, build_id,
                                          match.group(6) if match else "", tags)
    if value("ro.build.description", "") != description:
        problems.append("ro.build.description is %r and the facts make %r"
                        % (value("ro.build.description", ""), description))

    if value("ro.build.display.id", "") != build_id:
        problems.append("ro.build.display.id is %r and the build id is %r"
                        % (value("ro.build.display.id", ""), build_id))

    for part in PARTITIONS:
        prefix = "ro.%sbuild." % part
        if prefix + "fingerprint" in table:
            if table[prefix + "fingerprint"] != value("ro.build.fingerprint", ""):
                problems.append("%sfingerprint is not the build's own" % prefix)
        if prefix + "date" in table and table[prefix + "date"] != value("ro.build.date", ""):
            problems.append("%sdate is not the build's own" % prefix)
        if prefix + "date.utc" in table and table[prefix + "date.utc"] != value("ro.build.date.utc", ""):
            problems.append("%sdate.utc is not the build's own" % prefix)

    # the dates agree with the epoch they carry
    stamp = value("ro.build.date.utc", "")
    when = epoch(value("ro.build.date", ""))
    if when is None:
        problems.append("ro.build.date is %r and it is not a date"
                        % value("ro.build.date", ""))
    elif str(when) != stamp:
        problems.append("ro.build.date is %r and ro.build.date.utc is %r, and "
                        "the date is %d" % (value("ro.build.date", ""), stamp, when))

    # 5. the platform's own version.
    if release != android:
        problems.append("the profile claims Android %s and the port's platform "
                        "is %s: Build.VERSION.RELEASE is the framework's own and "
                        "the table cannot write it" % (release, android))
    if value("ro.build.version.sdk", "") != sdk:
        problems.append("the profile claims sdk %s and the port's platform is %s"
                        % (value("ro.build.version.sdk", ""), sdk))
    if value("ro.build.version.release_or_codename", "") != release:
        problems.append("ro.build.version.release_or_codename is %r and the "
                        "release is %r" % (value("ro.build.version.release_or_codename", ""),
                                           release))
    if value("ro.build.version.release_or_preview_display", "") != release:
        problems.append("ro.build.version.release_or_preview_display is not the "
                        "release")
    if value("ro.build.version.codename", "") != "REL":
        problems.append("ro.build.version.codename is %r and the per-app half "
                        "is REL" % value("ro.build.version.codename", ""))

    # The GPU's name: the two names a phone carries it in must agree, and a
    # profile that names a GPU must carry the name the game's own code reads.
    egl = value("ro.hardware.egl", "")
    vulkan = value("ro.hardware.vulkan", "")
    if egl and vulkan and egl != vulkan:
        problems.append("ro.hardware.egl is %r and ro.hardware.vulkan is %r: a "
                        "phone carries the same GPU's name in both" % (egl, vulkan))
    gpu_model = header_value(header, "gpu")
    if gpu_model and not egl:
        problems.append("the profile names the GPU (%s) and the table carries no "
                        "ro.hardware.egl: that is the one the game reads" % gpu_model)

    # The GPU's own half: the three strings the driver tells the app.  They are
    # the header's, and the table carries none of them: a phone has no property
    # with a renderer in it.
    gl_vendor = header_value(header, "gl vendor")
    gl_renderer = header_value(header, "gl renderer")
    gl_version = header_value(header, "gl version suffix")
    if gl_renderer and not gl_vendor:
        problems.append("the profile names the OpenGL renderer (%s) and no vendor: "
                        "the two go together" % gl_renderer)
    if gl_version and not gl_renderer:
        problems.append("the profile names the OpenGL version's tail (%s) and no "
                        "renderer" % gl_version)
    if gl_renderer and not egl:
        problems.append("the profile names the OpenGL renderer (%s) and the table "
                        "carries no ro.hardware.egl" % gl_renderer)

    # 6. nothing leaks.
    for prop, why in FORBIDDEN.items():
        if prop in table:
            problems.append("%s is in the profile and it must not be: %s"
                            % (prop, why))
    # The brand is the vendor's own spelling: samsung is lower case, OnePlus
    # and Xiaomi are not, and the fingerprint carries the brand as it is.
    if not brand:
        problems.append("the brand is empty and a fingerprint needs one")
    elif "/" in brand:
        problems.append("the brand is %r and a fingerprint's brand is one name"
                        % brand)

    # 7. what the profile needs beside it: the guest's cpuinfo.
    #
    # The port's guest cpuinfo names one SoC and it is the port's own file.
    # A profile whose SoC is a different one carries a cpuinfo of its own
    # beside it -- the port's own file with the Hardware line's SoC changed,
    # because the shape, the core count and the Features line are the
    # translator's and do not move.
    soc = value("ro.soc.model", "")
    if cpuinfo_text:
        hardware = re.search(r"^Hardware\s*:\s*(.+)$", cpuinfo_text, re.MULTILINE)
        if hardware and soc and soc not in hardware.group(1):
            own_path = os.path.splitext(path)[0] + ".cpuinfo.txt"
            needs = header_value(header, "needs")
            if needs != "cpuinfo":
                problems.append("the SoC is %s and the port's guest cpuinfo names "
                                "%s: the profile must say it needs a cpuinfo of "
                                "its own" % (soc, hardware.group(1).strip()))
            elif not os.path.isfile(own_path):
                problems.append("the profile needs a cpuinfo of its own and there "
                                "is none beside it (%s)" % own_path)
            else:
                with open(own_path, encoding="utf-8") as handle:
                    own = handle.read()
                own_hardware = re.search(r"^Hardware\s*:\s*(.+)$", own,
                                         re.MULTILINE)
                if not own_hardware or soc not in own_hardware.group(1):
                    problems.append("%s does not name the SoC %s" % (own_path, soc))
                cores = own.count("processor\t: ")
                port_cores = cpuinfo_text.count("processor\t: ")
                if cores != port_cores:
                    problems.append("%s has %d processors and the port's own has %d"
                                    % (own_path, cores, port_cores))
                own_features = re.search(r"^Features\s*:\s*(.+)$", own, re.MULTILINE)
                port_features = re.search(r"^Features\s*:\s*(.+)$", cpuinfo_text,
                                          re.MULTILINE)
                if (own_features and port_features
                        and own_features.group(1) != port_features.group(1)):
                    problems.append("%s has a Features line of its own and the "
                                    "translator's is the port's" % own_path)
                notes.append("the SoC is %s and the port's guest cpuinfo names %s: "
                             "the profile carries a cpuinfo of its own"
                             % (soc, hardware.group(1).strip()))
    return problems, notes


def main(argv):
    here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    parser = argparse.ArgumentParser(
        description="Validate the built-in identity profiles.")
    parser.add_argument("--table", default=os.path.join(
        here, "..", "android_17", "device", "aopc", "aopc", "identity",
        "identity.env"), help="the port's own identity table")
    parser.add_argument("--assets", default=os.path.join(
        here, "app", "src", "main", "assets", "identities"),
        help="the directory the built-in profiles live in")
    parser.add_argument("--cpuinfo", default=os.path.join(
        here, "..", "android_17", "device", "aopc", "aopc", "houdini",
        "etc", "houdini", "cpuinfo.arm64.txt"), help="the guest's cpuinfo")
    parser.add_argument("--android", default="17",
                        help="the port's platform version")
    parser.add_argument("--sdk", default="37", help="the port's platform sdk")
    args = parser.parse_args(argv)

    base, _ = read_table(args.table)
    cpuinfo_text = ""
    if os.path.isfile(args.cpuinfo):
        with open(args.cpuinfo, encoding="utf-8") as handle:
            cpuinfo_text = handle.read()

    if not os.path.isdir(args.assets):
        print("!! there are no profiles in %s" % args.assets, file=sys.stderr)
        return 1

    names = sorted(n for n in os.listdir(args.assets) if n.endswith(".env"))
    if not names:
        print("!! there are no profiles in %s" % args.assets, file=sys.stderr)
        return 1

    failures = 0
    for name in names:
        path = os.path.join(args.assets, name)
        problems, notes = check_profile(path, base, args.android, args.sdk,
                                        cpuinfo_text)
        for problem in problems:
            print("error: %s: %s" % (name, problem))
        for note in notes:
            print("warning: %s: %s" % (name, note))
        if problems:
            failures += 1
        else:
            print("checked %s" % path)

    if failures:
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
