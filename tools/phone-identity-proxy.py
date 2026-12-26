#!/usr/bin/env python3
"""phone-identity-proxy.py -- the one door the Device Manager's capture opens.

The Games Manager wants to read a phone's properties.  The phone is plugged into
the PC, the PC's adb server holds it, and the port (the device the app runs on)
is held by the same server.  The way from the app to the phone is **adb
reverse**: a tunnel that carries a connection on the port to a port on the PC.

**Why this script is here, and not the adb server itself.**  The tunnel does not
belong to the app: *every* process on the port can open the tunneled port, and
the adb server answers a shell request for **every device it holds** -- which
includes the port itself.  So a tunnel that pointed straight at the adb server
would hand a root shell on the port to any game that opened one loopback port,
and with it the identity table, the app list and the daemon's uid map.

So the tunnel points at **this**, and this is the whole surface:

  * "host:devices" -- answered, and the answer lists only the phones the player
    named.  The port's own serial is not in it, so the app never learns it.
  * "host-serial:<that phone>:shell:getprop" -- answered, and the only command
    that is answered.
  * everything else -- refused, and said out loud on this script's own log.

The port's own serial is refused **always**: it is the device on the port's adb
port, and the port is not a phone.

    tools/phone-identity-proxy.py --allow R5CT30ABCDE
    adb -s 192.168.31.182:33445 reverse tcp:5041 tcp:5041

**The wire format** is the adb server's own, because the app's client is an
ordinary adb client: a request line, and an answer that is four bytes --
"OKAY" or "FAIL" -- and then, when the answer is OKAY, the payload: four hex
digits and that many bytes for a framed answer, and the bytes themselves for a
shell's answer.

**The server side is the adb command**, not the adb server's socket: the
command is what the port's own tools use, it finds the server the same way they
do, and it answers.
"""

import argparse
import os
import re
import socket
import subprocess
import sys

# The port's own adb port: the device on it is the port, and the port is not a
# phone.  It is read out of the port's own tool when that tool is there.
DEFAULT_PORT_ADB_PORT = 33445

# The only command the capture needs, and the only one this proxy forwards.
#
# The WHOLE command is matched, not its first word.  The request is handed to
# "adb shell", and the phone's own shell reads ";" and "|": a request that
# starts with "getprop" and carries a second command ("getprop x; id") runs
# that second command on the phone.  This proxy exists to be the narrow door,
# so the pattern allows one property name and nothing else.
ALLOWED_COMMAND = re.compile(r"getprop( [A-Za-z0-9._]+)?")


def log(message):
    """The proxy's own log: it is what the player reads when it refuses."""
    sys.stderr.write("phone-identity-proxy: %s\n" % message)
    sys.stderr.flush()


def port_denials(root, adb_port):
    """The serials that are the port itself, and must never be answered.

    Two sources, and both are used: the port's adb port (the device on it is
    the port) and the port's own tool, which lists the addresses the port has
    been seen on.
    """
    denied = set()
    if adb_port:
        denied.add(":%d" % adb_port)

    tool = os.path.join(root, "tools", "port-device.sh")
    if not os.path.isfile(tool):
        return denied
    try:
        out = subprocess.run(
            ["bash", "-c", '. "$1" && printf "%s\n" "$PORT_SERIAL_CANDIDATES"',
             "bash", tool],
            capture_output=True, text=True, timeout=10)
    except (OSError, subprocess.SubprocessError):
        return denied
    for word in out.stdout.split():
        denied.add(word)
        # The candidates are "host:port" pairs; the serial alone is the host.
        denied.add(word.split(":")[0])
    return denied


def read_request(sock):
    """One request line, without its newline."""
    data = b""
    while not data.endswith(b"\n"):
        chunk = sock.recv(1)
        if not chunk:
            break
        data += chunk
        if len(data) > 4096:
            return None
    return data.decode("utf-8", "replace").strip()


def send_reply(sock, payload):
    """The framed answer: "OKAY", four hex digits and the bytes."""
    sock.sendall(b"OKAY" + b"%04x" % len(payload) + payload)


def send_failure(sock, message):
    """The protocol's failure: "FAIL" and a message."""
    sock.sendall(b"FAIL" + message.encode("utf-8", "replace") + b"\n")


def adb(adb_binary, arguments, timeout=60):
    """The adb command, and its output."""
    try:
        done = subprocess.run([adb_binary] + arguments, capture_output=True,
                              timeout=timeout)
    except (OSError, subprocess.SubprocessError) as error:
        return None, str(error)
    if done.returncode != 0:
        message = done.stderr.decode("utf-8", "replace").strip()
        return None, message or "adb failed (%d)" % done.returncode
    return done.stdout, None


def device_list(adb_binary, allowed):
    """The devices the player named, and only those.

    The port's own serial is in the adb server's list, and the app must not
    learn it: the answer is filtered here, on the way out.
    """
    out, error = adb(adb_binary, ["devices"])
    if out is None:
        return None, error
    kept = []
    for line in out.decode("utf-8", "replace").splitlines():
        line = line.strip()
        if not line or line.startswith("List of devices"):
            continue
        parts = line.split()
        if len(parts) < 2:
            continue
        if parts[0] in allowed:
            kept.append("%s\t%s" % (parts[0], parts[1]))
    if not kept:
        return b"", None
    return ("\n".join(kept) + "\n").encode("utf-8"), None


def parse_request(line, allowed, denied):
    """What the request is, and whether it may be answered.

    Returns ("devices", None, None), ("getprop", command, serial) or
    (None, reason, None).
    """
    if line in ("host:devices", "host:devices-l"):
        return "devices", None, None

    if not line.startswith("host-serial:"):
        return None, "only host:devices and a phone's getprop are answered", None

    rest = line[len("host-serial:"):]
    # The serial may hold a colon of its own: the port's serial is
    # "host:port", and the port is the one device that must never be
    # answered.  So the split is on the LAST ":shell:", not the first colon.
    match = re.match(r"^(.+):shell:(.*)$", rest)
    if not match:
        return None, "that is not a request this proxy answers", None
    serial = match.group(1)
    command = match.group(2).strip()
    if serial in denied:
        return None, "%s is the port itself, and the port is not a phone" % serial, None
    if serial not in allowed:
        return None, "%s is not a phone this proxy was told about" % serial, None
    if not ALLOWED_COMMAND.fullmatch(command):
        return None, "only getprop is answered, and that was %r" % command, None
    return "getprop", command, serial


def serve(adb_binary, listen, allowed, denied):
    """The loop: a connection, one request, one answer."""
    host, _, port = listen.partition(":")
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind((host, int(port)))
    sock.listen(8)
    log("listening on %s" % listen)
    log("the phones are: %s" % (", ".join(sorted(allowed)) or "none"))
    log("run: adb -s <the port> reverse tcp:%s tcp:%s" % (port, port))
    while True:
        client, _ = sock.accept()
        try:
            line = read_request(client)
            if line is None:
                continue
            what, detail, serial = parse_request(line, allowed, denied)
            if what is None:
                log("refused %r: %s" % (line, detail))
                send_failure(client, detail)
                continue
            if what == "devices":
                payload, error = device_list(adb_binary, allowed)
                if payload is None:
                    send_failure(client, "the device list is not there: %s" % error)
                    continue
                send_reply(client, payload)
                log("answered the device list")
                continue
            out, error = adb(adb_binary, ["-s", serial, "shell"] + detail.split())
            if out is None:
                send_failure(client, error)
                continue
            send_reply(client, out)
            log("answered getprop for %s" % serial)
        except OSError as error:
            log("the connection failed: %s" % error)
        finally:
            client.close()


def main(argv):
    parser = argparse.ArgumentParser(
        description="The one door the Device Manager's capture opens.")
    parser.add_argument("--allow", action="append", default=[],
                        help="a phone's serial (more than one is allowed)")
    parser.add_argument("--adb", default="adb", help="the adb command")
    parser.add_argument("--listen", default="127.0.0.1:5041",
                        help="where this proxy listens (the tunnel's other end)")
    parser.add_argument("--port-adb-port", type=int, default=DEFAULT_PORT_ADB_PORT,
                        help="the port's own adb port: the device on it is the port")
    parser.add_argument("--root", default=os.path.dirname(
        os.path.dirname(os.path.abspath(__file__))),
        help="the port's own tree (the tool that lists the port's addresses)")
    args = parser.parse_args(argv)

    allowed = set(args.allow)
    denied = port_denials(args.root, args.port_adb_port)
    if not allowed:
        log("no phone was named: every request is refused")

    serve(args.adb, args.listen, allowed, denied)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
