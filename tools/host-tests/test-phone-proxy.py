#!/usr/bin/env python3
"""test-phone-proxy.py -- the phone proxy's door, and the requests it refuses.

The proxy is the one door the Device Manager's capture opens, and every process
on the port can open it.  The request is handed to "adb shell", and the phone's
own shell reads ";" and "|", so a request that starts with "getprop" and
carries a second command runs that second command on the phone.  These are the
cases that keep the door narrow.

Run it:  python3.11 tools/host-tests/test-phone-proxy.py
"""

import importlib.util
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PROXY = os.path.join(ROOT, "tools", "phone-identity-proxy.py")

# The proxy's file name has dashes in it, so it is loaded by its path and not
# by an import.
_spec = importlib.util.spec_from_file_location("phone_identity_proxy", PROXY)
proxy = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(proxy)

PHONE = "R5CT30ABCDE"
PORT = "192.168.31.182:33445"

ALLOWED = {PHONE}
DENIED = {PORT, "192.168.31.182"}


def parse(line):
    return proxy.parse_request(line, ALLOWED, DENIED)


CASES = [
    # (the request, what it must be, what it carries)
    ("host:devices", "devices", None),
    ("host-serial:%s:shell:getprop" % PHONE, "getprop", "getprop"),
    ("host-serial:%s:shell:getprop ro.soc.model" % PHONE, "getprop", "getprop ro.soc.model"),
    # The second command on the phone's own shell.
    ("host-serial:%s:shell:getprop x; id" % PHONE, None, None),
    ("host-serial:%s:shell:getprop x | sh" % PHONE, None, None),
    ("host-serial:%s:shell:getprop x$(id)" % PHONE, None, None),
    ("host-serial:%s:shell:getprop && id" % PHONE, None, None),
    # Anything that is not getprop.
    ("host-serial:%s:shell:sh" % PHONE, None, None),
    ("host-serial:%s:shell:id" % PHONE, None, None),
    ("host-serial:%s:shell:getprop;id" % PHONE, None, None),
    ("host-serial:%s:shell:GETPROP" % PHONE, None, None),
    # The port itself is never answered, and a phone nobody named is not either.
    ("host-serial:%s:shell:getprop" % PORT, None, None),
    ("host-serial:%s:shell:getprop" % "192.168.31.182", None, None),
    ("host-serial:OTHER:shell:getprop", None, None),
    ("host:transport:any", None, None),
]


def main():
    failures = []
    for line, what, detail in CASES:
        got_what, got_detail, _ = parse(line)
        if got_what != what or (what is not None and got_detail != detail):
            failures.append("%r: expected (%r, %r) and got (%r, %r)"
                            % (line, what, detail, got_what, got_detail))
    if failures:
        for failure in failures:
            sys.stderr.write("FAIL %s\n" % failure)
        return 1
    print("the proxy's door: %d requests, %d answered, the rest refused"
          % (len(CASES), sum(1 for _, what, _ in CASES if what is not None)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
