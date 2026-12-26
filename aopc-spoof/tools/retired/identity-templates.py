#!/usr/bin/env python3
"""identity-templates.py -- project the port's identity into the runtime's flat files.

The runtime reads two flat files:

    identity.env    the properties: name=value, and absent.name for the ones that
                    must not exist
    identity.apps   the packages that carry the identity, one name per line

The reason for the projection is bionic: there is no JSON parser in libc.

The table is the module's OWN merged table -- the module's template with the
default profile's identity merged into it -- because that is the table the port
already measures (tools/precheck.sh makes the same merge, with the module's own
make-config.py, and compares the result with the image). The two cannot drift
apart, because they are the same call.

    identity-templates.py <module-dir> <out-dir>

A null value in the table means the property must NOT exist, and it is written
as absent.<name>.
"""

import json
import os
import subprocess
import sys
import tempfile


def main(argv):
    if len(argv) != 3:
        print("usage: identity-templates.py <module-dir> <out-dir>", file=sys.stderr)
        return 2
    module_dir, out_dir = argv[1], argv[2]

    spoof_path = os.path.join(module_dir, "spoof.json")
    apps_path = os.path.join(module_dir, "spoof-apps.json")
    make_config = os.path.join(module_dir, "make-config.py")

    # The module's own merge: the template with the default profile's identity
    # merged into it. Unset AOPC_PROFILE means the profile whose meta.json says
    # "default": true, which is the port's own identity.
    merged = tempfile.NamedTemporaryFile(suffix=".json", delete=False)
    merged.close()
    try:
        subprocess.run(
            [sys.executable, make_config, "--identity-only", spoof_path, merged.name],
            check=True,
            stdout=subprocess.DEVNULL,
        )
        with open(merged.name, encoding="utf-8") as handle:
            spoof = json.load(handle)
    finally:
        os.unlink(merged.name)

    with open(apps_path, encoding="utf-8") as handle:
        apps = json.load(handle)

    os.makedirs(out_dir, exist_ok=True)

    props = spoof.get("defaults", {}).get("props", {})
    with open(os.path.join(out_dir, "identity.env"), "w", encoding="utf-8") as handle:
        handle.write("# the port's identity, in the port's own format\n")
        for name in sorted(props):
            value = props[name]
            if value is None:
                handle.write("absent.%s\n" % name)
            else:
                handle.write("%s=%s\n" % (name, value))

    with open(os.path.join(out_dir, "identity.apps"), "w", encoding="utf-8") as handle:
        handle.write("# the packages that carry the identity\n")
        for package in sorted(apps.get("apps", {})):
            if apps["apps"][package].get("enabled"):
                handle.write("%s\n" % package)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
