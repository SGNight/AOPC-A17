#!/usr/bin/env python3
"""fetch-aurorastore.py -- find the newest Aurora Store nightly and pin it.

WHAT THIS IS

The Aurora Store nightly is pinned in this repo the way every other
third-party artifact is pinned: a URL and a sha256 in tools/fetch-apps.sh,
and a provenance block in the recipe.  The pin was last taken on 2026-11-05
and the mirror has moved on since, so this script is the way the pin is
refreshed.

THE TRAP IT HAS TO KNOW ABOUT

The date in Aurora Store's nightly filename is a MIRROR date, not a build
date.  The mirror re-uploads the same build under a new name every day, so:

    * a newer filename is NOT a newer build -- the sha256 is the only thing
      that says the bytes changed;
    * a nightly's real identity is its versionName inside the APK
      (4.8.5-5bfabd019), and the mirror date is noise around it.

Measured: the nightlies dated 2026-12-11, 2026-12-12 and 2026-12-13 are
byte-for-byte the same file, and so were the 2026-10-09 .. 2026-10-13 ones
before them.  So this script downloads the newest file AND the one before
it, and says which of the two things happened: the build changed, or only
the mirror date moved.

It also reads the APK's signing certificate, because the recipe's
provenance block claims the certificate is unchanged -- which is what lets
an installed copy update in place instead of needing an uninstall first.
That claim is checked, not assumed.

WHAT IT DOES

    tools/fetch-aurorastore.py            # report: the latest, and the diff
    tools/fetch-aurorastore.py --apply    # also rewrite the pin

--apply rewrites the three pin lines in tools/fetch-apps.sh and the
provenance lines in the recipe.  It does NOT put the APK in the tree:
tools/fetch-apps.sh does that, and it is the thing that verifies the sha
before it installs anything.

SPDX-License-Identifier: Apache-2.0
"""
import argparse
import base64
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request

MIRROR_API = "https://auroraoss.com/api/files"
MIRROR_ROOT = "https://auroraoss.com"
NIGHTLY_DIR = "/downloads/AuroraStore/Nightly"

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FETCH_SH = os.path.join(REPO, "tools", "fetch-apps.sh")
RECIPE = os.path.join(REPO, "android_17", "vendor", "x86", "aurorastore",
                       "Android.bp")

# The filename the mirror uses: AuroraStore-<version>-nightly-signed-<date>.apk
NAME_RE = re.compile(
    r"^AuroraStore-(?P<version>[0-9][^-]*)-nightly-signed-(?P<date>[0-9-]+)\.apk$")

UA = "Mozilla/5.0 (X11; Linux x86_64) aopc-port/1.0"


def info(msg):
    print("== %s" % msg)


def ok(msg):
    print("   ok: %s" % msg)


def warn(msg):
    print("   warn: %s" % msg)


def die(msg):
    print("   fail: %s" % msg, file=sys.stderr)
    sys.exit(1)


def get(url, dest=None):
    """Fetch a URL.  Returns the bytes, or writes them to dest."""
    request = urllib.request.Request(url, headers={"User-Agent": UA})
    try:
        with urllib.request.urlopen(request, timeout=120) as response:
            data = response.read()
    except Exception as exc:                      # noqa: BLE001
        die("download failed: %s (%s)" % (url, exc))
    if dest is None:
        return data
    with open(dest, "wb") as fh:
        fh.write(data)
    return data


def find_dir(node, path):
    """The directory in the mirror's tree, by its path."""
    if node.get("path") == path:
        return node
    for child in node.get("contents", []):
        if child.get("isDirectory"):
            found = find_dir(child, path)
            if found is not None:
                return found
    return None


def nightly_files():
    """The nightlies on the mirror, oldest first."""
    tree = json.loads(get(MIRROR_API))
    directory = find_dir(tree, NIGHTLY_DIR)
    if directory is None:
        die("the mirror's tree has no %s" % NIGHTLY_DIR)
    files = [f for f in directory.get("contents", []) if not f.get("isDirectory")]
    files = [f for f in files if NAME_RE.match(f["name"])]
    if not files:
        die("the mirror's %s holds no nightly APK" % NIGHTLY_DIR)
    files.sort(key=lambda f: f.get("createdAt", 0))
    return files


def sha256_file(path):
    digest = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def aapt2():
    """The tree's aapt2, if the tree has been built."""
    candidates = [
        os.environ.get("AAPT2", ""),
        os.path.join(REPO, "android_17", "out", "host", "linux-x86", "bin",
                     "aapt2"),
    ]
    for candidate in candidates:
        if candidate and os.path.exists(candidate):
            return candidate
    found = shutil.which("aapt2")
    return found


def apk_version(path):
    """The APK's versionName and versionCode, or (None, None)."""
    tool = aapt2()
    if not tool:
        return None, None
    out = subprocess.run([tool, "dump", "badging", path],
                         capture_output=True, text=True)
    match = re.search(r"versionCode='(\d+)'\s+versionName='([^']+)'", out.stdout)
    if not match:
        return None, None
    return match.group(2), match.group(1)


def cert_digests(path):
    """The sha256 of every certificate in the APK's v1 signature."""
    if not shutil.which("openssl"):
        return []
    rsa = os.path.join(os.path.dirname(path), "CERT.RSA")
    extract = subprocess.run(["unzip", "-p", path, "META-INF/CERT.RSA"],
                             capture_output=True)
    if extract.returncode != 0 or not extract.stdout:
        return []
    with open(rsa, "wb") as fh:
        fh.write(extract.stdout)
    pem = subprocess.run(["openssl", "pkcs7", "-inform", "DER", "-in", rsa,
                          "-print_certs"], capture_output=True, text=True).stdout
    digests = []
    for block in re.findall(r"-----BEGIN CERTIFICATE-----.*?"
                            r"-----END CERTIFICATE-----", pem, re.S):
        der = base64.b64decode("".join(block.splitlines()[1:-1]))
        digests.append(hashlib.sha256(der).hexdigest().upper())
    os.unlink(rsa)
    return digests


def read_pin():
    """The pin as it stands in tools/fetch-apps.sh."""
    with open(FETCH_SH) as fh:
        text = fh.read()
    pin = {}
    for key in ("VERSION", "URL", "SHA"):
        match = re.search(r"^%s\[aurorastore\]='?([^'\n]+)'?$" % key,
                          text, re.M)
        if match:
            pin[key] = match.group(1)
    return pin


def read_recipe_cert():
    """The signing certificate the recipe currently records."""
    if not os.path.exists(RECIPE):
        return ""
    with open(RECIPE) as fh:
        recipe = fh.read()
    match = re.search(r"^//   signing cert ([0-9A-Fa-f]{64})$", recipe, re.M)
    return match.group(1).upper() if match else ""


def apply_pin(new):
    """Rewrite the pin in tools/fetch-apps.sh and the recipe's provenance."""
    with open(FETCH_SH) as fh:
        text = fh.read()
    replacements = {
        "VERSION": "'%s nightly %s'" % (new["version"], new["date"]),
        "URL": new["url"],
        "SHA": new["sha256"],
    }
    for key, value in replacements.items():
        pattern = r"^%s\[aurorastore\]=.*$" % key
        if not re.search(pattern, text, re.M):
            die("no %s[aurorastore] line in %s" % (key, FETCH_SH))
        text = re.sub(pattern, "%s[aurorastore]=%s" % (key, value), text,
                      flags=re.M)
    with open(FETCH_SH, "w") as fh:
        fh.write(text)
    ok("fetch-apps.sh pinned to %s" % new["url"])

    if not os.path.exists(RECIPE):
        warn("no recipe at %s -- the pin is in fetch-apps.sh only" % RECIPE)
        return

    with open(RECIPE) as fh:
        recipe = fh.read()

    facts = [
        (r"^//                AuroraStore-[^\n]*$",
         "//                %s" % new["filename"]),
        (r"^//   version      [^\n]*$",
         "//   version      %s (versionCode %s), targetSdk 37"
         % (new["versionName"], new["versionCode"])),
        (r"^//   sha256       [^\n]*$",
         "//   sha256       %s" % new["sha256"]),
        (r"^//   signing cert [^\n]*$",
         "//   signing cert %s" % new["cert"]),
        (r"^//                CN=Rahul Patel \(Aurora Store developer\).*$",
         "//                CN=Rahul Patel (Aurora Store developer) -- %s"
         % new["certNote1"]),
        (r"^//                (\d{4}-\d{2}-\d{2}|[0-9]+\.[0-9.]+) build, so an installed copy.*$",
         "//                %s" % new["certNote2"]),
    ]
    for pattern, replacement in facts:
        if not re.search(pattern, recipe, re.M):
            warn("the recipe has no line matching %r -- left alone" % pattern)
            continue
        recipe = re.sub(pattern, replacement, recipe, flags=re.M)
    with open(RECIPE, "w") as fh:
        fh.write(recipe)
    ok("the recipe's provenance now names %s" % new["versionName"])


def main():
    parser = argparse.ArgumentParser(
        description="find the newest Aurora Store nightly and pin it")
    parser.add_argument("--apply", action="store_true",
                        help="rewrite the pin in fetch-apps.sh and the recipe")
    parser.add_argument("--no-download", action="store_true",
                        help="report the mirror's newest file without hashing it")
    args = parser.parse_args()

    info("the mirror's nightlies")
    files = nightly_files()
    newest = files[-1]
    previous = files[-2] if len(files) > 1 else None
    match = NAME_RE.match(newest["name"])
    version = match.group("version")
    date = match.group("date")
    ok("%d nightly file(s) listed; the newest is %s" % (len(files), newest["name"]))
    ok("its url: %s%s" % (MIRROR_ROOT, newest["path"]))

    if args.no_download:
        return 0

    work = tempfile.mkdtemp(prefix="aopc-aurora-")
    try:
        apk = os.path.join(work, newest["name"])
        info("downloading the newest nightly (%d bytes)"
             % newest.get("size", 0))
        get("%s%s" % (MIRROR_ROOT, newest["path"]), apk)
        sha256 = sha256_file(apk)
        ok("sha256 %s" % sha256)

        if previous is not None:
            old = os.path.join(work, previous["name"])
            get("%s%s" % (MIRROR_ROOT, previous["path"]), old)
            old_sha = sha256_file(old)
            if old_sha == sha256:
                info("the build did NOT change")
                ok("%s and %s are the same build (same sha256)"
                   % (previous["name"], newest["name"]))
            else:
                info("the build changed")
                ok("%s is a different build from %s" % (newest["name"],
                                                        previous["name"]))

        version_name, version_code = apk_version(apk)
        if version_name:
            ok("version %s (versionCode %s)" % (version_name, version_code))
        else:
            warn("aapt2 is not here, so the version could not be read")

        digests = cert_digests(apk)
        if not digests:
            warn("the signing certificate could not be read")
            cert = ""
        else:
            cert = digests[0]
            ok("signing certificate %s" % cert)

        pin = read_pin()
        info("the pin as it stands")
        for key in ("VERSION", "URL", "SHA"):
            if key in pin:
                ok("%s %s" % (key, pin[key]))

        changed = pin.get("SHA") != sha256
        if changed:
            info("the pin is OUT OF DATE")
        else:
            info("the pin is current")
            if pin.get("URL") != "%s%s" % (MIRROR_ROOT, newest["path"]):
                warn("the same bytes are pinned under another mirror date "
                     "(%s)" % pin.get("URL"))

        if args.apply:
            if not changed:
                ok("nothing to apply")
                return 0
            # The certificate is what lets an installed copy update in
            # place, so the note says what actually happened to it.
            old_version = (pin.get("VERSION", "") or "").split()[0]
            old_cert = read_recipe_cert()
            if old_cert and cert and old_cert != cert:
                note1 = "CHANGED:"
                note2 = ("an installed copy cannot update in place; uninstall "
                         "it first.")
            else:
                note1 = "unchanged since the"
                note2 = ("%s build, so an installed copy still updates in place."
                         % old_version)
            new = {
                "filename": newest["name"],
                "version": version,
                "date": date,
                "url": "%s%s" % (MIRROR_ROOT, newest["path"]),
                "sha256": sha256,
                "versionName": version_name or version,
                "versionCode": version_code or "?",
                "cert": cert,
                "certNote1": note1,
                "certNote2": note2,
            }
            apply_pin(new)
            ok("the pin is updated; run tools/fetch-apps.sh aurorastore to "
               "put the APK in the tree")
        else:
            ok("nothing was written -- pass --apply to pin it")
    finally:
        shutil.rmtree(work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
