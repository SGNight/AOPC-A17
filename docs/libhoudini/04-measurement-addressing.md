# 04 — Reading `libhoudini.so` globals from a live process

**This is the single most important operational note in this folder.**
Almost every wrong conclusion in this investigation came from one bug:
reading a `.bss` global at the wrong address — or reading it in a way that
silently truncates.

## The ELF, exactly

`libhoudini.so` is a PIE with two `LOAD` segments:

```
  Type   Offset   VirtAddr           FileSiz MemSiz  Flg
  LOAD   0x000000 0x0000000000000000  0x63e8d8 0x63e8d8 R E
  LOAD   0x63f798 0x0000000000640798  0x0cc9e8 0x3be670 RW
```

Segment 0 holds `.text`, `.rodata` and `.eh_frame`; segment 1 holds
`.data.rel.ro`, `.data` and **`.bss`**:

```
  [10] .text       PROGBITS  0x00b9b60  size 0x3dc995  AX
  [12] .rodata     PROGBITS  0x0496520  size 0x18a260  A
  [17] .data.rel.ro PROGBITS 0x06407c0  size 0x02e3c8  WA
  [21] .data       PROGBITS  0x066f200  size 0x09df80  WA
  [22] .bss        NOBITS    0x070d180  size 0x2f1c88  WA
```

## The one rule: a PIE has a single load bias

Every segment of a PIE sits at `bias + p_vaddr`. The bias is recovered from
the one mapping the loader makes at **file offset 0**:

```
bias = map_start - p_vaddr(of the segment covering file offset 0)
```

There is no second bias, no per-segment arithmetic, and **`.bss` needs no
special case**: it is the tail of `LOAD1`, so `bias + vaddr` lands in it
exactly like every other address. The old resolver tried to find a file
offset for the `.bss` tail, found none (`.bss` has no file backing), and
raised *"vaddr 0x87aed4 not mapped"* — a failure caused by looking for
something that does not exist.

The mapping looks like this in a live app process (bias `0x71a2a4000000`):

```
  0x71a2a4000000-0x71a2a463f000  r-xp  file  off 0x000000  vaddr 0x000000-0x063f000
  0x71a2a4640000-0x71a2a4670000  r--p  file  off 0x063f000  vaddr 0x063f000-0x067f000  (gap page)
  0x71a2a4670000-0x71a2a470e000  rw-p  file  off 0x066e000  vaddr 0x066f000-0x070e000
  0x71a2a470e000-0x71a2a49ff000  rw-p  anon               vaddr 0x070e000-0x09ff000  (.bss)
```

Note the last line: the `.bss` tail is one **anonymous** region. In some
processes it is split, because the translator `mprotect`s part of its own
`.bss` to `r-x` for its JIT code cache — an `r-xp` anonymous island appears
inside the `.bss` range. That is expected, not corruption.

## Validate the bias, do not assume it

Never trust a global dump without confirming that the *code* you attribute to
it is really the code that ran. The cheapest check is a RIP-relative
displacement: `poolB` is stored by

```
0x291351  c7 05 81 9b 5e 00 04 00 00 00   movl $4, [rip+0x5e9b81]
```

The displacement is relative to the *end* of the instruction, so the target
must be `0x291351 + 10 + 0x5e9b81 = 0x87aedc` — the pool-B count word.
Read those 10 live bytes from `/proc/<pid>/mem` and the arithmetic either
lands on `0x87aedc` or the bias is wrong. This single check is what proved
the resolver correct on 2026-10-28, after a week of plausible-looking but
wrong tables.

```bash
adb exec-out "dd if=/proc/$PID/mem bs=1 skip=$((BASE+0x291351)) count=10 \
    iflag=skip_bytes,count_bytes 2>/dev/null" | xxd
```

## Read bytes, do not read text

`adb shell 'cat /proc/<pid>/mem'` + `od` **truncates on NUL bytes** and
loses the high bytes of a dword. A pool bitmap of `0x00000001` came back as
`0x01` and read as `0x0` — a healthy process looked deadlocked.

Always read with `adb exec-out` and unpack in Python:

```python
raw = subprocess.run(
    ['adb', '-s', SERIAL, 'exec-out',
     f'dd if=/proc/{pid}/mem bs=1 skip={addr} count={n} '
     f'iflag=skip_bytes,count_bytes 2>/dev/null'],
    capture_output=True).stdout
value = int.from_bytes(raw[:4], 'little')
```

## The resolver

`tools/houdini_addr.py` implements the single-bias rule from the live
`/proc/<pid>/maps` plus the ELF program headers:

```python
from houdini_addr import HoudiniImage
img = HoudiniImage.from_device(pid, '/run/media/lenovo/Dev/libhoudini/lib64/libhoudini.so')
print(hex(img.addr(0x87AED4)), hex(img.u32(0x87AED4)))
```

`tools/poolprobe.py` wraps it and prints the whole pool block as
machine-readable `KEY=VALUE` lines, exiting **2** on any failure so that
callers can tell "unreadable" from "zero":

```
inited=0x1
poolAcnt=0x1
poolBcnt=0x1
ringCap=0x4
pend=0x3
poolBmap=0x1
poolBmsk=0x1
poolAmap=0x1
modecnt=0x1
cpu_jiffies_per_sec=101
deadlock_signature=0
```

## A trap that is not an addressing trap

A table that looks wrong is often a **different experiment** than the one you
think you are running. One table read

```
inited=1 poolA=4 poolB=4 poolBmap=7 poolAmap=15
```

which looked like a mis-address. It was not: it was exactly the state of the
**v4 patched blob** (pool B = 4 ⇒ `poolBmap = 0x7`). The address was right;
the blob under test was the patched one. Always record the sha256 of the blob
the process is running next to the table:

```bash
adb shell sha256sum /system/lib64/libhoudini.so
```

## Other gotchas in this area

| Gotcha | Detail |
|---|---|
| `pid` lookup | `pidof` races and exits 1 when the app is gone; with `set -o pipefail` that kills a script. Use `|| true` around the assignment. |
| `dd` on `/proc/<pid>/mem` | needs `iflag=skip_bytes,count_bytes` for byte offsets; a plain `cat` reads from 0 and fails. |
| toybox | 32-bit `sh` arithmetic, no `strtonum` in `awk`, no `join`. |
| `debuggerd -b <pid>` | gives every thread's frame #00 **without** killing the app. |
| Frida | the `Java` bridge needs the packaged agent (`tools/frida/frida-run.py`); a `-q` CLI run exits before any callback fires. See [../18-frida.md](../18-frida.md). |
| r2frida | `r2 frida://attach/usb//<pid>` gives a **file** view; the process view needs the `:`-prefixed agent commands (`:dm`, `:dr`, `:dpt`) or `:. script.js`. See [../18-frida.md](../18-frida.md) and `tools/r2.sh`. |

## The globals, once and for all

Measured on the donor blob in a live, healthy Candy Crush process.

```
0x87AED4  byte      inited
0x87AED8  dword     pool A (worker) count        = 1
0x87AEDC  dword     pool B (inline workspace) count = 1
0x87AEF8  qword     pending ring: array pointer
0x87AF00  dword       " read index
0x87AF04  dword       " writeRes (reserved write index)
0x87AF08  dword       " writePub (published write index)
0x87AF0C  dword       " capacity
0x87AF10  dword       " count
0x87AF18  qword     contexts ring: array pointer
0x87AF20  dword       " read index
0x87AF24  dword       " writeRes
0x87AF28  dword       " writePub
0x87AF2C  dword       " capacity   = 4
0x87AF30  dword       " count
0x87AF38  byte      mode flags
0x87AF40  qword     the context objects
0x87AF48  qword     pool B workspace table (stride 154 672)
0x87AF50  dword     pool B free bitmap   (bit set = available)
0x87AF54  dword     pool B mask
0x87AF58  dword     copy of the pool B count
0x87AF60  qword     pool A workspace table (stride 154 672)
0x87AF68  dword     pool A free bitmap
0x87AF6C  dword     pool A mask
0x87AF70  dword     copy of the pool A count
0x67466C  dword     global mode counter (1 in the app, >= 2 enables the ring consumer)
0x67C560  dword     runtime pool-A count source (1 on this port)
0x87B7F4  byte      "I am a Pixelbook" flag
```

**Both pools hold exactly one workspace.** The donor does not have spare pool-A
slots to fall back on — see [06-pool-b-deadlock.md](06-pool-b-deadlock.md).
