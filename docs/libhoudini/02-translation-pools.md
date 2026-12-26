# 02 — The translation-context pool deadlock

The original symptom: an ARM64 game shows its splash window and never
progresses. It is not a crash, not a GL fault, and not a GPU identity
problem — it is a **livelock inside the translator**.

## 1. The protocol, recovered

`libhoudini.so` runs guest ARM64 code by JIT-compiling it to x86_64. Three
structures matter:

| Structure | Address | Meaning |
|---|---|---|
| pending ring | `0x87AEF8` | requests handed to a translator worker |
| contexts ring | `0x87AF18` | the pool of *free* context objects |
| pool A / pool B | `0x87AF60` / `0x87AF48` | workspaces (stride 154 672 B) for workers / for inline translation |

Ring descriptor layout (from `sub_2923C0`, byte-accurate):

```
+0x00  array pointer        +0x10  writePub   (published write index)
+0x08  read index           +0x14  capacity
+0x0C  writeRes (reserved)  +0x18  count
```

* `sub_291A70` — **acquire**. Pops a context from the contexts ring, takes a
  pool-B workspace from the free bitmap `dword_87AF50`, and translates.
  It spins in the `sched_yield` helper `sub_321B50` at `0x291B49` (ring empty)
  and `0x291C25` (pool B exhausted).
* `sub_291810` — **inline path**. Takes a pool-B workspace itself; if none is
  free it marks the context done and republishes it.
* `sub_291CF0` — **worker thread**, `pthread_setname_np("dTi")`. Pops from the
  pending ring, then republishes into the contexts ring.
* `sub_291550` — **init**. Allocates the rings and spawns `dword_87AED8`
  workers. It creates exactly **three** context objects (`qword_87AF40`,
  `+32`, `+64`) and pushes all three into the contexts ring.
* `sub_472E10` — **get a context**. Takes a free context, fills it in, and
  decides between translating it inline and handing it to a worker.

### The startup race

`sub_445B70` calls `sub_291A70` (acquire) **before** `sub_472E10` (which is
the only caller of the initialiser `sub_291550`) whenever `dword_67466C >= 2`.
On this port `dword_67466C == 2`, so that ordering is taken.

## 2. Root cause, measured

The donor ships **one** pool-B workspace but the request ring can hold
**three** contexts. When two guest threads wanted a translation at once, one
got the workspace and the other spun forever in the pool-B wait. The frozen
process showed `poolBmap = 0x0` — every workspace checked out, none ever
returned.

That is the splash-window freeze.

## 3. The patch, and the bisection

`tools/patch-houdini-pool.py` (donor-sha-guarded; refuses any input that is
not the exact donor blob). The first version of this patcher was
`patch-houdini-pools.py`; it was removed in the 2026-10-28 tool cleanup and
the shipping patcher took its place.

| # | Change | Result |
|---|---|---|
| divisor only (`0x291ABA`, `0x291B6A`: `mov esi,[0x87AF2C]` → `mov esi,4`) | constant divisor | **pool never initialises** — poison, never ship alone |
| pool B = 4 only (`0x291357`, `0x2917CC`) | 1 → 4 | pre-existing donor race: `SIGFPE FPE_INTDIV` at `libhoudini+0x291AC0`, `rsi = 0`, app dies in ~1 s (`tombstone_19`) |
| **v2** = pool B 4 + constant divisor + **acquire wait-block calls the initialiser** | 14-byte exact fit at `0x291B42` | ❌ **DISPROVEN 2026-10-28** — it was read as "works" because the app *initialised* (`inited=1, poolB=4, cap=4, poolBmap=0x7`) and the request counter climbed. It never drew a frame. The wait-block call to the initialiser **self-deadlocks**: the initialiser takes the global mutex `0x87AED0` and then blocks in the pool-A claim loop at `0x291740` until every pool-A workspace is claimed by a guest thread — and the guest thread waiting for the ring is the one that has to claim it. The real cause of "never draws" was the translation-mode switch; see [07-translation-mode-switch.md](07-translation-mode-switch.md) |
| v3 = v2 + forced Pixelbook path | `--fugu` | identical to v2 → the fugu gate is not the blocker |
| v4 = v2 + pool A = 4 workers | `0x291794` | `poolA=4` confirmed, 4 `dTi` threads exist, but behaviour unchanged |

v2 sha256 `166995acd14d4e314f8fbe158261f4b20d6f392f2d6bb1773be7a72292e55259`
v4 sha256 `13381476dd4fa13d5af73dfc7ae2325135e13db6474825c3995f0db87e7fa8a1`

### The exact 14-byte wait-block replacement

`0x291B42`..`0x291B4F` was

```
eb 0c bf 18 00 00 00 e8 02 00 09 00 66 90
```

and became

```
e8 09 fa ff ff   call  sub_291550      ; make sure the pool exists
b8 18 00 00 00   mov   eax, 24         ; sched_yield
0f 05            syscall
90 90            nop nop
```

The two branches that enter the block had to be re-pointed, because its entry
point moved: `0x291B7E` `74 c4` → `74 c2`, and `0x291BE5`
`0f 84 59 ff ff ff` → `0f 84 57 ff ff ff`.

**The rule this establishes:** the divisor patch and the wait-block patch are
a pair. Without the initialiser call, the constant divisor divides by a
capacity that was never written and the pool silently never comes up.

> **SUPERSEDED 2026-10-28.** The rule above is true but it is not the rule
> that matters. The shipped patch is `--pool-b 16 --no-ring-path`: the
> divisor and the wait block are left **alone**, and the translation-mode
> switch is disabled instead. The "pool never initialises" symptom and the
> "never draws" symptom have the same root cause and neither of those
> patches is the answer. See
> [07-translation-mode-switch.md](07-translation-mode-switch.md) for the
> measurement that separates them.

## 4. Why pool A = 4 changed nothing

`dword_87AED8` (the worker count) is *not* a free parameter:

```
00291794  8b 89 78 05 00 00   mov 0x578(%rcx),%ecx   ; ecx = [0x67c560]
0029179a  83 f9 20            cmp $0x20,%ecx
0029179d  0f 42 d1            cmovb %ecx,%edx        ; edx = min(ecx,32)
002917a4  0f 44 da            cmove %edx,%ebx        ; pool A = edx
```

`0x67C560` is a runtime word that is **1** on this port, so the translator
runs with a single worker and a single pool-A workspace. `--pool-a N` replaces
the load with `mov ecx,N` (same length) and does create N workers — verified:
`dword_87AED8 = 4` and four `dTi` threads exist.

But the workers **never receive work**. See
[03-startup-timeout.md](03-startup-timeout.md).

## 5. Constraints on any further pool work

* **Pool B ≤ 31.** The free bitmap `dword_87AF50` is a single `u32`.
* **Raising pool A risks the 4-slot contexts ring.** `sub_2923C0` drops a
  context when the ring is full, and only three context objects exist.
* Never patch the divisor alone.
* A bind-mount must be followed by a framework restart, and zygote's own
  mapped bytes must be verified — apps inherit zygote's mapping.

## 6. How to reproduce

```bash
export ADB_SERIAL=192.168.1.59:33445
adb root && adb wait-for-device

python3 tools/patch-houdini-pool.py --pool-b 4 --pool-a 4 --out /tmp/libhoudini.v4.so
adb push /tmp/libhoudini.v4.so /data/local/tmp/libhoudini.v4.so
./tools/houdini-swap.sh /data/local/tmp/libhoudini.v4.so patched   # mounts + restarts zygote

python3 tools/poolprobe.py <pid>
```

`tools/poolprobe.py` is the live view; read
[04-measurement-addressing.md](04-measurement-addressing.md) first.
