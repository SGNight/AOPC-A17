# Frida on this port

The frida scripts live in one folder now, and the folder is small on purpose:

| script | what it is |
|---|---|
| [`frida-guest-check.sh`](frida-guest-check.sh) | **the one command that matters**: it puts the agent in place before the anti-cheat scans and prints the verdict. It is the measurement the frida page carries |
| [`frida.sh`](frida.sh) | the server: `up`/`down`/`status`/`ps`/`trace`/`repl`/`run`/`objection`, and the liveness self-test |
| [`frida-run.py`](frida-run.py) | the standalone JS runner (frida 17's `Java` bridge is loaded by hand) |
| `houdini-mode-trace.js`, `houdini-mode-pin.js` | the translator's mode counter: the trace and the control experiment that forces it |
| `mesa-gbm-bo-trace.js`, `mesa-gralloc-import-trace.js`, `mesa-yuv-vk-trace.js`, `gl-video-texture-trace.js` | the graphics traces the drirc work was read with |

## The one thing to know before using any of it

**Frida's agent kills a guest process on this port.** The crash is inside
`/memfd:frida-agent-64.so` (`SEGV_MAPERR` at `0x58`), at any attach time, while the same
script works against `systemui`. It is the agent's **presence** and not any hook: a
zero-hook control reproduces the crash byte for byte (same fault address, same `rip`,
same 13 frames).

So the instrumentation of a game on this port has to be **a zygisk module that is in place
from the app's first instruction** — which is what the port's own tree does now — and not
frida. The page that explains it is [`docs/18-frida.md`](../../docs/18-frida.md), and the
command that measures it is `frida-guest-check.sh`.

*The frida payloads that are one-off investigations are gone; what is left is the machinery
and the four traces the surviving pages name.*
