#!/usr/bin/env python3
"""Stream a device logcat to a host file, flushed line by line.

Why this exists: `adb logcat > file` leaves adb's own stdout block-buffered
because stdout is a regular file, so the file on the host lags by kilobytes
and, worse, keeps only the last chunk that happened to be flushed. When the
device then hangs or reboots, the interesting part -- the crash, the spinning
process, the last words before the kernel spins -- is exactly what is missing.

The line-by-line flush here costs nothing at these log rates and means the
host file is always current. The device-side buffer is still lost on reboot;
pull `dmesg` too if the failure is in the kernel.

    ./tools/logcat-capture.py out/devicetest/sf-zink.log

Stops on SIGINT/SIGTERM, and on its own if adb dies.
"""
import os
import signal
import subprocess
import sys


def port_serial() -> str:
    """The port's address, resolved the way every other tool resolves it.

    The address moves with the network, so it is not written down here: the
    old default (192.168.1.44) was a stale address, and a capture against it
    streamed nothing from a port that was up and answering.  The candidate
    list lives in tools/port-device.sh, and this asks it.
    """
    here = os.path.dirname(os.path.abspath(__file__))
    script = os.path.join(here, "port-device.sh")
    found = subprocess.run(
        ["bash", "-c", f'. "{script}"; port_connect >/dev/null 2>&1; printf %s "$PORT_SERIAL"'],
        capture_output=True,
        text=True,
        check=False,
    )
    return found.stdout.strip()


SERIAL = os.environ.get("ADB_SERIAL") or port_serial()
if not SERIAL:
    print("logcat-capture: the port was not reachable", file=sys.stderr)
    sys.exit(1)


def main() -> int:
    out_path = sys.argv[1] if len(sys.argv) > 1 else "logcat.log"
    args = ["adb", "-s", SERIAL, "logcat", "-b", "all", "-v", "threadtime"]
    proc = subprocess.Popen(args, stdout=subprocess.PIPE, bufsize=1,
                            errors="replace")
    stopping = False

    def stop(_signum, _frame):
        nonlocal stopping
        stopping = True

    signal.signal(signal.SIGINT, stop)
    signal.signal(signal.SIGTERM, stop)

    with open(out_path, "w", encoding="utf-8", errors="replace") as out:
        out.write(f"# adb {' '.join(args)} -> {out_path}\n")
        out.flush()
        for raw in proc.stdout:
            out.write(raw)
            out.flush()
            if stopping:
                break
    if stopping:
        proc.terminate()
    return 0


if __name__ == "__main__":
    sys.exit(main())
