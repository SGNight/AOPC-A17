# Frida on AOPC

The Frida scripts live in one folder, deliberately small:

| script | what it is |
|---|---|
| [`frida-guest-check.sh`](frida-guest-check.sh) | The primary check: places the agent before the anti-cheat scans and prints the verdict. This is the measurement described in the Frida page. |
| [`frida.sh`](frida.sh) | The server: `up`/`down`/`status`/`ps`/`trace`/`repl`/`run`/`objection`, plus the liveness self-test. |
| [`frida-run.py`](frida-run.py) | The standalone JS runner (Frida 17's `Java` bridge is loaded by hand). |
| `houdini-mode-trace.js`, `houdini-mode-pin.js` | The translator's mode counter: the trace and the control experiment that forces it. |
| `mesa-gbm-bo-trace.js`, `mesa-gralloc-import-trace.js`, `mesa-yuv-vk-trace.js`, `gl-video-texture-trace.js` | The graphics traces used for the drirc work. |

## Critical limitation

Frida's agent kills a guest process on AOPC. The crash is inside
`/memfd:frida-agent-64.so` (`SEGV_MAPERR` at `0x58`), at any attach time,
while the same script works against `systemui`. It is the agent's presence,
not any hook: a zero-hook control reproduces the crash byte for byte (same
fault address, same `rip`, same 13 frames).

Instrumentation of a game on AOPC therefore has to be in place from the app's
first instruction, through the system's own source and patches, rather than
attached with Frida. The explanation is in
[`docs/18-frida.md`](../../docs/18-frida.md), and the command that measures it
is `frida-guest-check.sh`.

The one-off investigation payloads are removed; what remains is the
machinery and the four traces referenced by the surviving pages.
