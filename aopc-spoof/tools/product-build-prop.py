#!/usr/bin/env python3
"""Regenerate the product partition's build.prop the way the build would.

Why this exists: the identity the port reports is split between the IMAGE
(which carries the basics) and the RUNTIME MODULE (which carries the
retail-isation). Changing the image half means changing
`device/aopc/aopc/aopc.mk`, and the only way to see what that produces is to
build the image -- which takes a full AOSP build.

This script answers the question without the build. It takes the product
build.prop that is on the port, reverses `post_process_props.py` over it so the
raw generated file is recovered, swaps in the PRODUCT_PRODUCT_PROPERTIES that
the device makefile now defines, and runs the tree's own
`build/make/tools/post_process_props.py` over the result. The output is what
the build would put in `product/etc/build.prop`, byte for byte.

It does not touch the device. To try the result on the port:

    adb shell mount -o remount,rw /
    adb push product.build.prop /data/local/tmp/
    adb shell 'cp /data/local/tmp/product.build.prop /product/etc/build.prop && \\
               chown 0:0 /product/etc/build.prop && chmod 600 /product/etc/build.prop && \\
               restorecon /product/etc/build.prop'
    adb reboot

The root filesystem is mounted read-only by init (fstab.aopc), so the remount
is needed; `adb remount` does not work on this port ("Device must be
bootloader unlocked").

usage: tools/product-build-prop.py [--device SERIAL] [--current FILE]
                                   [--out FILE] [--diff]
"""

import argparse
import os
import re
import subprocess
import sys

REPO = os.environ.get("AOPC_PORT_ROOT") or os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TREE = os.path.join(REPO, "android_17")
AOPC_MK = os.path.join(TREE, "device/aopc/aopc/aopc.mk")
POST_PROCESS = os.path.join(TREE, "build/make/tools/post_process_props.py")
UFFD_UTILS = os.path.join(TREE, "build/soong/scripts")
UFFD_KERNEL_FILE = os.path.join(TREE, "out/soong/dexpreopt/kernel_version_for_uffd_gc.txt")
SECTION_HEADER = "# from variable PRODUCT_PRODUCT_PROPERTIES"

# The properties gen_build_prop.py writes with "?=" (optional), per partition.
# gen_build_prop.py:generate_common_build_props and generate_build_info.
OPTIONAL = {
    "ro.product.build.fingerprint", "ro.product.build.id", "ro.product.build.uuid",
    "ro.product.build.tags", "ro.build.id", "ro.build.uuid", "ro.build.display.id",
    "ro.build.tags", "ro.build.description",
}
REMOVED_RE = re.compile(r"^# Removed by post_process_props\.py because ")
OVERRIDDEN_RE = re.compile(r"^# Value overridden by post_process_props\.py\. Original value: (.*)$")


def read_mk_props():
    """PRODUCT_PRODUCT_PROPERTIES from the device makefile, in source order."""
    props = []
    in_block = False
    with open(AOPC_MK) as f:
        for raw in f:
            line = raw.rstrip("\n")
            if line.startswith("PRODUCT_PRODUCT_PROPERTIES +="):
                in_block = True
                body = line.split("+=", 1)[1].strip()
                if body and body != "\\":
                    props.append(body)
                continue
            if not in_block:
                continue
            if line.rstrip().endswith("\\"):
                props.append(line.rstrip()[:-1].strip())
                continue
            if line.strip() and not line.lstrip().startswith("#"):
                props.append(line.strip())
            in_block = False
    out = []
    for p in props:
        if "=" not in p:
            raise SystemExit("unparsable product property: %r" % p)
        name, value = p.split("=", 1)
        out.append((name.strip(), value.strip(), "?=" in p))
    return out


def to_raw(lines, restore_optionals=True):
    """Undo post_process_props.py: optionals back to ?=, removals restored.

    restore_optionals is False for the PRODUCT_PRODUCT_PROPERTIES section: the
    optionals there are whatever another makefile wrote, and gen_build_prop.py's
    own optional names are set mandatorily by aopc.mk.
    """
    raw = []
    i = 0
    while i < len(lines):
        line = lines[i]
        if REMOVED_RE.match(line):
            # The next line is the commented-out original: "#name?=value".
            nxt = lines[i + 1]
            m = re.match(r"^#([^=]+)\?=(.*)$", nxt)
            if not m:
                raise SystemExit("unexpected removed-prop pair: %r / %r" % (line, nxt))
            raw.append("%s?=%s" % (m.group(1), m.group(2)))
            i += 2
            continue
        m = OVERRIDDEN_RE.match(line)
        if m:
            # The next line is the property whose value the post-processor set.
            nxt = lines[i + 1]
            name, _ = nxt.split("=", 1)
            raw.append("%s=%s" % (name, m.group(1)))
            i += 2
            continue
        if restore_optionals and "=" in line and not line.startswith("#"):
            name, value = line.split("=", 1)
            if name in OPTIONAL:
                raw.append("%s?=%s" % (name, value))
                i += 1
                continue
        raw.append(line)
        i += 1
    return raw


def pull_current(device, dest):
    res = subprocess.run(["adb", "-s", device, "pull", "/product/etc/build.prop", dest],
                         capture_output=True, text=True)
    if res.returncode != 0:
        raise SystemExit("adb pull failed: %s%s" % (res.stdout, res.stderr))


def rebuild(current_path):
    mk_props = read_mk_props()
    mk_names = {name for name, _, _ in mk_props}

    with open(current_path) as f:
        lines = f.read().split("\n")

    # Split at the PRODUCT_PRODUCT_PROPERTIES section: the part before it is
    # gen_build_prop.py's own output, the part after it is the makefiles'.
    try:
        cut = lines.index(SECTION_HEADER)
    except ValueError:
        raise SystemExit("no PRODUCT_PRODUCT_PROPERTIES section in %s" % current_path)
    before = to_raw(lines[:cut])
    section = to_raw(lines[cut + 1:], restore_optionals=False)

    tail = []
    if "# end of file" in section:
        idx = section.index("# end of file")
        tail = section[idx:]
        section = section[:idx]

    # Keep the props the other makefiles contribute, drop the ones aopc.mk
    # defines (they are re-added below, in source order).
    others = [l for l in section
              if "=" not in l or l.split("=", 1)[0].strip().rstrip("?") not in mk_names]

    out = list(before)
    out.append(SECTION_HEADER)
    out.extend([l for l in others if l.strip()])
    for name, value, optional in mk_props:
        out.append("%s%s=%s" % (name, "?=" if optional else "", value))
    out.extend(tail)

    sdk = "37"
    for l in out:
        if l.startswith("ro.build.version.sdk="):
            sdk = l.split("=", 1)[1]
    return out, sdk


def post_process(lines, sdk, workdir):
    os.makedirs(workdir, exist_ok=True)
    raw_path = os.path.join(workdir, "build.prop")
    with open(raw_path, "w") as f:
        f.write("\n".join(lines))
    cmd = [sys.executable, POST_PROCESS,
           "--sdk-version", sdk,
           "--kernel-version-file-for-uffd-gc", UFFD_KERNEL_FILE,
           raw_path]
    env = dict(os.environ)
    env["PYTHONPATH"] = UFFD_UTILS
    res = subprocess.run(cmd, env=env, capture_output=True, text=True)
    if res.returncode != 0:
        sys.stderr.write(res.stdout + res.stderr)
        raise SystemExit("post_process_props.py failed")
    if res.stderr.strip():
        sys.stderr.write(res.stderr)
    with open(raw_path) as f:
        return f.read()


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--device", default=os.environ.get("ADB_SERIAL", ""),
                    help="adb serial of the port (default: $ADB_SERIAL)")
    ap.add_argument("--current", help="the product build.prop to start from "
                                       "(default: pulled from the device)")
    ap.add_argument("--out", default="product.build.prop", help="where to write the result")
    ap.add_argument("--diff", action="store_true", help="diff the result against --current")
    args = ap.parse_args()

    current = args.current
    if not current:
        if not args.device:
            raise SystemExit("no --current and no --device to pull from")
        current = "/tmp/product.build.prop.current"
        pull_current(args.device, current)

    lines, sdk = rebuild(current)
    result = post_process(lines, sdk, "/tmp/aopc-product-prop")

    with open(args.out, "w") as f:
        f.write(result)
    print("wrote %s (%d bytes)" % (args.out, len(result)))

    if args.diff:
        import difflib
        with open(current) as f:
            old = f.read()
        diff = difflib.unified_diff(old.split("\n"), result.split("\n"),
                                    fromfile=current, tofile=args.out, lineterm="")
        sys.stdout.writelines(diff)


if __name__ == "__main__":
    main()
