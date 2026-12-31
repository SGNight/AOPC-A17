#!/usr/bin/env python3
"""Add or remove a kernel parameter in the port's default GRUB entry.

Why this is a tool and not a sed one-liner:

  * The ESP is the port's ONLY boot path, so an edit that goes wrong bricks
    the boot.  Every edit here takes a backup first and prints the result of
    the edit before it is written, so the change can be seen before it
    matters.
  * The default entry's command line is a multi-line GRUB continuation
    ("linux ... \\" on several lines).  A pattern that matches the parameter
    anywhere in the file would hit the wrong entry; this one only ever
    touches the entry that `set default` points at.
  * The edit is done on the HOST, on a copy that was pulled off the device,
    and the exact bytes are pushed back.  A device-side sed would be editing
    the live boot config in place, one typo away from an unbootable stick.

usage:
  tools/esp-cmdline.py add <param>          e.g. add aopc_trace=10131
  tools/esp-cmdline.py remove <param>
  tools/esp-cmdline.py show

options:
  --serial S     adb serial        (default: tools/port-device.sh)
  --entry NAME   menuentry to edit (default: the entry `set default` names)
  --no-backup    do not write a .bak (the backup is the point; use sparingly)
  --force-backup overwrite an existing .bak (the first one is the pristine file)
"""

import argparse
import hashlib
import os
import re
import subprocess
import sys
import tempfile
import time

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ESP = "/mnt/esp"
GRUB = ESP + "/grub.cfg"
BAK = ESP + "/grub.cfg.bak"


def info(msg):
    print("== %s" % msg, flush=True)


def die(msg):
    print("   die: %s" % msg, file=sys.stderr, flush=True)
    sys.exit(1)


def default_serial():
    out = subprocess.run(
        ["bash", "-c", ". tools/port-device.sh; port_serial"],
        cwd=REPO, capture_output=True, text=True, timeout=180)
    return out.stdout.strip().splitlines()[-1] if out.stdout.strip() else ""


def sh(serial, cmd, timeout=180):
    r = subprocess.run(["adb", "-s", serial, "shell", cmd],
                       capture_output=True, text=True, timeout=timeout)
    return r.stdout.replace("\r", "")


def pull(serial, remote):
    """The file's bytes, exactly as they are on the device."""
    out = subprocess.run(["adb", "-s", serial, "shell", "cat " + remote],
                         capture_output=True, timeout=180)
    if out.returncode != 0:
        return None
    return out.stdout


def push(serial, local, remote):
    subprocess.run(["adb", "-s", serial, "push", local, remote],
                   check=True, capture_output=True, timeout=300)


def top_entries(text):
    """The entries GRUB counts for `set default`.

    GRUB counts the TOP-LEVEL ones: the submenus, or the menuentries when
    the menu has no submenu.  They stand at the start of a line; the
    menuentries INSIDE a submenu are indented and are not counted.
    """
    return re.findall(r'^(submenu|menuentry)\s+"([^"]+)"', text, re.M)


def default_entry(text):
    """The title of the entry `set default` points at.

    `set default=N` names one by number, not by title.  The number counts
    the top-level entries, and a top-level entry can be a SUBMENU -- the
    port's menu is three submenus, and the default is the first of them --
    so the entry that actually boots is the submenu's FIRST menuentry.

    The menuentries inside a submenu are indented, which is why they are
    not what the number counts.
    """
    m = re.search(r"^set\s+default=(\d+)\s*$", text, re.M)
    if not m:
        return None
    index = int(m.group(1))
    entries = top_entries(text)
    if index >= len(entries):
        return None
    kind, title = entries[index]
    if kind == "menuentry":
        return title
    start = text.find('submenu "%s"' % title)
    if start < 0:
        return None
    inner = re.search(r'^[ \t]*menuentry\s+"([^"]+)"', text[start:], re.M)
    return inner.group(1) if inner else None


def entry_block(text, title):
    """The text of one menuentry block, braces included.

    The block ends at the brace that closes ITS OWN menuentry.  Counting
    the braces finds it: the menuentries are indented, so the submenu's
    closing brace -- which stands at the left margin -- is not the entry's
    own, and taking the first "\n}" would swallow the whole submenu.
    """
    m = re.search(r'^[ \t]*menuentry\s+"%s"' % re.escape(title), text, re.M)
    if not m:
        return None
    start = m.start()
    open_brace = text.find("{", m.start())
    if open_brace < 0:
        return None
    depth = 0
    for j in range(open_brace, len(text)):
        if text[j] == "{":
            depth += 1
        elif text[j] == "}":
            depth -= 1
            if depth == 0:
                return text[start:j + 1]
    return None


def linux_raw(block):
    """(first, last, text) of the linux command: the line and its "\\"
    continuations."""
    lines = block.split("\n")
    first = None
    for i, line in enumerate(lines):
        if re.match(r"^\s*linux\s+", line):
            first = i
            break
    if first is None:
        return None
    last = first
    while lines[last].rstrip().endswith("\\") and last + 1 < len(lines):
        last += 1
    return first, last, "\n".join(lines[first:last + 1])


def linux_cmdline(block):
    """The joined command line of a menuentry's linux line."""
    raw = linux_raw(block)
    if raw is None:
        return None
    text = raw[2].replace("\\\n", " ")
    return " ".join(text.split())


def add_param(raw, param):
    """Append a parameter to the end of the command line.

    It goes in BEFORE the line's trailing whitespace, so removing it again
    restores the line byte for byte.
    """
    lines = raw.split("\n")
    last = lines[-1]
    stripped = last.rstrip()
    trail = last[len(stripped):]
    lines[-1] = stripped + " " + param + trail
    return "\n".join(lines)


def remove_param(raw, param):
    """Take a parameter back out of the command line."""
    return re.sub(r"[ \t]+" + re.escape(param) + r"(?=[ \t]|$)", "", raw)


def rebuild(block, param, add):
    """Rebuild a menuentry block with `param` added to or removed from the
    linux line, keeping the original line layout.

    The command line of a GRUB entry is the linux line and its "\\"
    continuations joined by whitespace.  The parameter goes on the last
    continuation line -- the one with no trailing backslash -- because that
    is where the command line ends.
    """
    raw = linux_raw(block)
    if raw is None:
        return None, False
    first, last, text = raw

    if add:
        if param in text.split():
            return block, False
        new_text = add_param(text, param)
    else:
        if param not in text.split():
            return block, False
        new_text = remove_param(text, param)

    lines = block.split("\n")
    lines[first:last + 1] = new_text.split("\n")
    return "\n".join(lines), True


def deploy_bzimage(serial, local):
    """Put a new kernel on the ESP.

    This is the riskiest edit there is: the ESP holds the only boot path, and
    a kernel that does not boot leaves a stick that boots to nothing.  So the
    old one is kept, the new one is written through a copy (a failed push
    cannot leave half a kernel behind), and the bytes are compared after the
    write -- the size and the digest, not the tool's exit code.

    GRUB loads "/bzImage" from the ESP: the default entry's command line
    starts with "linux /bzImage", so that is the name the file must have.
    """
    if not local or not os.path.isfile(local):
        die("no such file: %s" % local)
    size = os.path.getsize(local)
    if size < 1024 * 1024:
        die("%s is %d bytes -- that is not a kernel" % (local, size))
    with open(local, "rb") as fh:
        digest = hashlib.sha256(fh.read()).hexdigest()
    info("new kernel: %s (%d bytes, sha256 %s)" % (local, size, digest[:16]))

    remote = ESP + "/bzImage"
    old = sh(serial, "stat -c %%s %s 2>/dev/null" % remote).strip()
    if old:
        info("the kernel on the ESP now: %s bytes" % old)
        if not sh(serial, "[ -f %s ] && echo yes" % (ESP + "/bzImage.bak")).strip():
            info("backup: keeping the current kernel as %s/bzImage.bak" % ESP)
            sh(serial, "cp %s %s/bzImage.bak" % (remote, ESP))
            sh(serial, "sync")
        else:
            info("backup: %s/bzImage.bak already exists and is kept"
                 % ESP)
    else:
        die("there is no %s on the ESP -- is this the right stick?" % remote)

    push(serial, local, "/data/local/tmp/bzImage.new")
    sh(serial, "cp /data/local/tmp/bzImage.new %s" % remote)
    sh(serial, "sync")

    back = sh(serial, "stat -c %%s %s 2>/dev/null" % remote).strip()
    if back != str(size):
        die("the file on the ESP is %s bytes, expected %d -- restore %s/bzImage.bak"
            % (back, size, ESP))
    remote_digest = sh(serial, "sha256sum %s 2>/dev/null" % remote).split()
    if remote_digest and remote_digest[0] != digest:
        die("the digest on the ESP (%s) is not the one that was pushed (%s) -- "
            "restore %s/bzImage.bak" % (remote_digest[0][:16], digest[:16], ESP))
    info("written and verified")
    info("reboot the port for this to take effect")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("action", choices=["add", "remove", "show", "bzimage"])
    ap.add_argument("param", nargs="?", default="")
    ap.add_argument("--serial", default=None)
    ap.add_argument("--entry", default=None)
    ap.add_argument("--no-backup", action="store_true")
    ap.add_argument("--force-backup", action="store_true")
    args = ap.parse_args()

    serial = args.serial or default_serial()
    if not serial:
        die("no adb serial (the port is not answering)")
    info("device %s" % serial)

    sh(serial, "root")
    time.sleep(3)
    subprocess.run(["adb", "-s", serial, "wait-for-device"],
                   capture_output=True, timeout=180)

    # The port does NOT mount its own ESP at boot: /mnt/esp is somewhere the
    # port's tooling mounts it by hand, so it has to be created and mounted
    # here too.
    if "on /mnt/esp " not in sh(serial, "mount | grep esp"):
        info("mounting the ESP")
        sh(serial, "mkdir -p %s" % ESP)
        sh(serial, "mount -t vfat /dev/block/sda1 %s" % ESP)
    if "on /mnt/esp " not in sh(serial, "mount | grep esp"):
        die("the ESP is not mounted at %s" % ESP)

    if args.action == "bzimage":
        deploy_bzimage(serial, args.param)
        return

    raw = pull(serial, GRUB)
    if raw is None:
        die("could not read %s" % GRUB)
    # surrogateescape so the bytes round trip exactly, whatever they are.
    original = raw.decode("utf-8", "surrogateescape")
    text = original

    title = args.entry or default_entry(text)
    if not title:
        die("could not work out which entry `set default` names")
    info("default entry: %s" % title)

    block = entry_block(text, title)
    if block is None:
        die("no block for the entry %r" % title)

    before = linux_cmdline(block)

    if args.action == "show":
        info("cmdline: %s" % before)
        return

    if not args.param:
        die("add and remove need a parameter")

    new_block, changed = rebuild(block, args.param, args.action == "add")
    if not changed:
        info("the parameter %r is already %s -- nothing to do"
             % (args.param, "present" if args.action == "add" else "absent"))
        return

    new_text = text.replace(block, new_block, 1)
    after = linux_cmdline(entry_block(new_text, title))

    info("cmdline before: %s" % before)
    info("cmdline after : %s" % after)

    if not args.no_backup:
        # The FIRST backup is the pristine file, and it is the only copy of it:
        # a second `add` would otherwise back up the already-edited file over
        # it and lose the original.  Keep the first one unless told otherwise.
        have = sh(serial, "[ -f %s ] && echo yes" % BAK).strip() == "yes"
        if have and not args.force_backup:
            info("keeping the existing backup at %s (it is the pristine file; "
                 "--force-backup overwrites it)" % BAK)
        else:
            info("backup: %s and /data/local/tmp/grub.cfg.bak" % BAK)
            with tempfile.NamedTemporaryFile("wb", suffix=".grub", delete=False) as f:
                f.write(original.encode("utf-8", "surrogateescape"))
                tmp_bak = f.name
            push(serial, tmp_bak, "/data/local/tmp/grub.cfg.bak")
            sh(serial, "cp /data/local/tmp/grub.cfg.bak %s" % BAK)
            os.unlink(tmp_bak)

    with tempfile.NamedTemporaryFile("wb", suffix=".grub", delete=False) as f:
        f.write(new_text.encode("utf-8", "surrogateescape"))
        tmp_new = f.name
    push(serial, tmp_new, "/data/local/tmp/grub.cfg.new")
    os.unlink(tmp_new)

    # Write it through a copy so a failure cannot leave a half-written file.
    sh(serial, "cp /data/local/tmp/grub.cfg.new %s" % GRUB)
    sh(serial, "sync")

    back = pull(serial, GRUB)
    if back != new_text.encode("utf-8", "surrogateescape"):
        die("the file on the device does not match what was written -- "
            "restore it from %s" % BAK)

    info("written and verified")
    info("cmdline now: %s" % after)
    info("reboot the port for this to take effect")


if __name__ == "__main__":
    main()
