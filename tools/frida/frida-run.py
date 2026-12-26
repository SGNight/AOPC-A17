#!/usr/bin/env python3
"""Run a Frida JS file against a process, with the Java bridge wired up.

    ./tools/frida/frida-run.py com.android.systemui hook.js
    ./tools/frida/frida-run.py 1260 hook.js          # system_server by pid
    ./tools/frida/frida-run.py --timeout 30 com.king.candycrushsaga hook.js
    ./tools/frida/frida-run.py --check               # liveness self-test, no script

Why this exists: frida 17 removed the Java bridge from the injected agent. The
`frida` CLI still has `Java` because frida-tools' repl_agent.js installs a lazy
getter that answers `frida:load-bridge` by Script.evaluate()-ing the bridge
source into a function that returns the `bridge` object. A standalone script
created through the Python API gets none of that, so `Java` is simply
undefined -- a confusing error that looks like the target's fault. This wraps
the same mechanic in the one line that matters.

Output is **timestamped and tagged**, because the failure mode this port
invites is "nothing happened and I cannot tell why":

    [12:34:56.789] probe   agent alive (event loop works)
    [12:34:57.001] send    {'hook': 'uptimeMillis'}

A liveness probe is injected with every script (disable with --no-probe). It
is the difference between "the hook did not fire" and "the agent never ran
anything" -- the `frida -q -e ...` trap, where the CLI exits as soon as the
expression is evaluated and no timer ever gets a turn. See docs/18-frida.md.

Use `./tools/frida/frida.sh repl` instead when you want the interactive REPL; use
this when you want a script to run and its output on stdout.
"""
import argparse
import json
import sys
import time
from pathlib import Path

try:
    import frida
    import frida_tools
except ImportError:
    sys.exit("frida-tools missing. See docs/18-frida.md for the venv setup.")

BRIDGE = Path(frida_tools.__file__).parent / "bridges" / "java.js"

T0 = time.monotonic()


def stamp() -> str:
    """Seconds since start, plus the wall clock. Both matter: the first is
    what you compare between events, the second is what you paste into a
    logcat timeline."""
    return "%8.3fs %s" % (time.monotonic() - T0, time.strftime("%H:%M:%S"))


def emit(tag: str, text: str) -> None:
    print("[%s] %-6s %s" % (stamp(), tag, text), flush=True)


def die(text: str, code: int = 1):
    print("[%s] %-6s %s" % (stamp(), "FATAL", text), file=sys.stderr, flush=True)
    sys.exit(code)


def explain_attach_error(exc: Exception, target: str) -> None:
    """The attach failures on this port have known causes; say which one."""
    text = str(exc)
    low = text.lower()
    if "timed out" in low or "timedout" in low:
        print("""\
This is the houdini failure mode, not a Frida bug: a process that runs under
houdini (the arm64 games: com.rovio.baba, com.king.candycrushsaga) cannot be
attached to -- the injector never gets a reply. See docs/18-frida.md.

Alternatives that do work on those processes:
  * /proc/<pid>/mem with tools/houdini_addr.py and tools/poolprobe.py
  * tools/vkprobe.c for the Vulkan HAL
  * simpleperf (a native process; see tools/houdini-sample.sh)""",
              file=sys.stderr)
    elif "not found" in low or "no such process" in low:
        print("Target %r does not exist. Check the pid with 'adb shell pidof %s'."
              % (target, target), file=sys.stderr)
    elif "permission" in low:
        print("Attach denied. 'adb root' first: the server needs root to ptrace "
              "another uid.", file=sys.stderr)
    else:
        print(text, file=sys.stderr)


def resolve(device, target: str) -> int:
    if target.isdigit():
        return int(target)
    return device.get_process(target).pid


def describe_target(device, pid: int) -> None:
    try:
        p = device.get_process(pid)
        arch = p.arch
        mods = p.enumerate_modules()
        emit("target", "pid %d  arch %s  %d modules  %s"
             % (pid, arch, len(mods), p.name))
        if arch not in ("x64", "ia32"):
            emit("target", "note: arch is %s -- on this port everything is x64 "
                 "at the OS level, even for arm64 apps (houdini translates)"
                 % arch)
    except Exception as exc:  # noqa: BLE001
        emit("target", "could not describe pid %d: %s" % (pid, exc))


def main():
    ap = argparse.ArgumentParser(
        description=__doc__.splitlines()[0],
        formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("target", nargs="?",
                    help="pid, or a process/package name (omit with --check)")
    ap.add_argument("script", nargs="?", type=Path, help="JS file to load")
    ap.add_argument("--serial", default="",
                    help="adb serial (default: frida's only adb device)")
    ap.add_argument("--timeout", type=float, default=0,
                    help="detach after N seconds (0 = until Ctrl-C)")
    ap.add_argument("--no-probe", action="store_true",
                    help="do not inject the liveness probe")
    ap.add_argument("--check", action="store_true",
                    help="liveness self-test: prove the agent's event loop runs")
    ap.add_argument("--spawn", action="store_true",
                    help="SPAWN the target instead of attaching to a running one. "
                         "The script is loaded while the process is still paused, so "
                         "it is in place before the app's first code runs -- which is "
                         "the only way to catch a gate that fires in onCreate().")
    ap.add_argument("--no-bridge", action="store_true",
                    help="do NOT inject the Java bridge. The agent and the user's "
                         "script then run with no ART method-replacement machinery "
                         "at all -- which is how you tell 'the agent is here' from "
                         "'the Java bridge is here' from 'a hook is installed'.")
    args = ap.parse_args()

    if not args.check and not (args.target and args.script):
        ap.error("need a target and a script (or --check)")

    try:
        device = (frida.get_device(args.serial, timeout=15)
                  if args.serial else frida.get_usb_device(timeout=15))
    except Exception as exc:  # noqa: BLE001
        die("cannot reach the device: %s" % exc)

    if args.check:
        # system_server is the best liveness target: it is always there, it is
        # Java, and it is the process the port's own tooling hooks.
        target = args.target or "system_server"
        try:
            pid = resolve(device, target)
        except Exception as exc:  # noqa: BLE001
            die("cannot resolve %s: %s" % (target, exc))
        src = ("setTimeout(function () { send({ probe: 'agent-alive' }); }, 250);"
               "setTimeout(function () { send({ probe: 'timer-1s' }); }, 1000);")
    else:
        src = args.script.read_text(encoding="utf-8")
        if args.spawn:
            # Spawning leaves the process PAUSED, so the script is in place
            # before the app's own code runs. That matters for a gate that
            # fires in onCreate(): attaching to a running app is always too
            # late for it.
            try:
                pid = device.spawn([args.target])
            except Exception as exc:  # noqa: BLE001
                die("cannot spawn %s: %s" % (args.target, exc))
        else:
            pid = resolve(device, args.target)

    try:
        session = device.attach(pid)
    except Exception as exc:  # noqa: BLE001
        explain_attach_error(exc, args.target or "system_server")
        sys.exit(1)

    if not args.check:
        # The Java bridge first, then the liveness probe, then the user's
        # script -- so the probe cannot be shadowed by a user error.
        head = ""
        if not args.no_probe:
            head = ("setTimeout(function () { send({ probe: 'agent-alive' }); }, 250);\n")
        if args.no_bridge:
            src = head + src
        else:
            src = ("const Java = (function () {\n"
                   + BRIDGE.read_text(encoding="utf-8")
                   + "\nreturn bridge; })();\n"
                   + head + src)

    state = {"messages": 0, "probe": False, "error": None, "detached": False}

    def on_message(message, data):
        state["messages"] += 1
        kind = message.get("type")
        if kind == "send":
            payload = message.get("payload")
            if isinstance(payload, (dict, list)):
                if isinstance(payload, dict) and payload.get("probe"):
                    state["probe"] = True
                    emit("probe", "agent alive (the event loop works)")
                    if args.check:
                        return
                    # the probe is our own message -- do not echo it raw
                    return
                try:
                    text = json.dumps(payload, default=str)
                except (TypeError, ValueError):
                    text = repr(payload)
            else:
                text = repr(payload)
            emit("send", text)
        elif kind == "error":
            state["error"] = message
            emit("ERROR", str(message.get("description")))
            if message.get("stack"):
                print(message["stack"], file=sys.stderr, flush=True)
        else:
            emit("msg", json.dumps(message, default=str))

    def on_detached(reason, crash):
        state["detached"] = True
        emit("detach", "reason=%s%s" % (reason, " (crash)" if crash else ""))

    script = session.create_script(src)
    script.on("message", on_message)
    session.on("detached", on_detached)

    # Announce before loading: the script's own messages can arrive while
    # load() is still running, and "attached" printed after them reads as
    # nonsense in a log.
    emit("attached", "pid %d" % pid)
    if not args.check:
        emit("attached", "script %s loaded; Ctrl-C to detach"
             % (args.script.name if args.script else "?"))

    try:
        script.load()
    except Exception as exc:  # noqa: BLE001
        die("script.load() failed: %s" % exc)

    if args.spawn:
        try:
            device.resume(pid)
        except Exception as exc:  # noqa: BLE001
            die("cannot resume the spawned process: %s" % exc)

    deadline = time.monotonic() + args.timeout if args.timeout else None
    try:
        while True:
            if deadline and time.monotonic() > deadline:
                emit("timeout", "%gs elapsed, detaching" % args.timeout)
                break
            if state["error"] is not None:
                break
            if args.check and state["probe"]:
                break
            time.sleep(0.05)
    except KeyboardInterrupt:
        emit("int", "Ctrl-C")
    finally:
        try:
            session.detach()
        except Exception:  # noqa: BLE001
            pass

    if args.check:
        if state["probe"]:
            emit("result", "PASS -- frida attaches and the agent's event loop runs")
            sys.exit(0)
        die("FAIL -- attached to pid %d, but no callback fired in 5 s.\n"
            "The agent is not running callbacks. Known causes, in order:\n"
            "  1. the CLI exited immediately (frida -q -e ... quits after\n"
            "     evaluating, so no timer gets a turn)\n"
            "  2. the target is a houdini process (arm64 apps) -- attach\n"
            "     times out instead\n"
            "  3. frida-server and the client are different versions" % pid)


if __name__ == "__main__":
    main()
