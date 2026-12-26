# Out-of-tree patches

Changes this port needs inside upstream projects. They are kept here as patch
files rather than as commits in a fork, because a fork means rebasing on every
uprev and leaves 1083 untouched AOSP projects looking touched.

None of these are upstreamable as they stand, so this directory is where they
live rather than a staging area on the way to a mailing list.

## Layout

**The directory a patch sits in is its destination.** Nothing reads the patch
to work out where it goes.

```
patches/
  linux/                              -> the kernel clone (linux/)
    0001-drm-virtio-....patch
  android/
    <repo manifest project path>/     -> android_17/<same path>
      0001-....patch
  libnb/                              -> android_17/device/aopc/aopc/libnb
    0001-....patch
```

`<repo manifest project path>` is the project path exactly as the manifest
spells it, so:

| Patch file | Applies to |
|---|---|
| `patches/android/external/minigbm/0001-….patch` | `android_17/external/minigbm` |
| `patches/android/frameworks/native/0001-….patch` | `android_17/frameworks/native` |
| `patches/linux/0001-….patch` | `linux/` |
| `patches/libnb/0001-….patch` | `android_17/device/aopc/aopc/libnb` |

The kernel sits beside `android/` rather than under it because it is a plain
git clone, not a manifest project.

The shim sits beside both because it is the port's OWN repository, and it is
**fetched** rather than tracked: the `.gitignore` keeps it out of this repo so
that `git add` cannot record it as an embedded-repository gitlink. That means
the port's work in it cannot live in this repo as commits either -- it has to
travel as a patch series, exactly like every other tree's work does. The
series is written against upstream's `v0.3.0` tag, which is the base
`tools/fetch-libnb.sh` takes. Upstream's `main` carries the same tree today,
but it does **not** carry the eight commits the series is made of.

## Licensing

The patch files in this directory are **not** under one license.

- **Android patches** (`patches/android/...`): each patch is a modification of
  the AOSP project it applies to and stays under that upstream project's license
  (AOSP is predominantly Apache-2.0; the file headers and the target project's
  own `LICENSE`/`NOTICE` govern). The patch text is a delta, not a relicensing.
- **Kernel patches** (`patches/linux/...`): modifications of the Linux kernel,
  under GPL-2.0 (see `linux/COPYING` in a synced tree). Patches carrying a
  `Signed-off-by` keep their authorship; none of this makes the kernel anything
  other than GPL-2.0.
- **libnb patches** (`patches/libnb/...`): modifications of libnb, under libnb's
  own upstream license.

The AOPC apps that ship beside these patches carry their own
[AOPC Non-Commercial Share-Alike 1.0](../LICENSE-AOPC-APPS.md) license; that
license does **not** apply to these patches or to the upstream code they modify.

## Adding one

Commit in the project, then export with `git format-patch`:

```sh
cd android_17/external/minigbm
git format-patch -o ../../../patches/android/external/minigbm <base>..HEAD
```

The shim is the same, with its own base -- but its path back to
the repo root is **five** levels, not three, because the shim sits at
`android_17/device/aopc/aopc/libnb`:

```sh
cd android_17/device/aopc/aopc/libnb
git format-patch -o ../../../../../patches/libnb v0.3.0..HEAD
```

Numbering is per directory and patches apply in sorted order, so keep the
`NNNN-` prefixes sequential when a later patch depends on an earlier one.

The AOSP series was **folded** on 2026-12-24: 185 patches became 87.
The patches that built one thing were merged into one, the ones that were
a fixup of an earlier patch went into the patch they fixed, and every series
was renumbered from `0001` with no gaps. A merged patch carries the diff
between the tree state before its group and the tree state after it, so the
tree the series lands on did not change by one byte --
`tools/check-patch-series.sh` is what proves that, and it is green for every
series.

The kernel's series is the exception, and on purpose: it was **folded** on
2026-12-15 (29 patches -> 17) and a folded patch keeps the number of the
first patch it absorbed, so the numbers have gaps in them. A gap is a
patch that is now part of an earlier one, not a patch that was lost:
`0008` carries the maps filter and everything that came after it,
`0010` the path policy, `0016` the table's size, `0017` the memory
body and `0022` the uid. The tree the series lands on did not change by
one byte.

## Applying

```sh
./build.sh sync patches
```

This is re-runnable. It reverse-applies each patch first to see whether it is
already present and skips those, so it is safe to run against a tree that is
partly or fully patched. A patch that neither applies nor reverse-applies is a
hard error rather than a warning: it means the project is at a revision the
patch was not written against, which is exactly the case where silently
continuing would produce a subtly wrong build.

The shim's series is applied the same way, and the shim is **fetched first**
if it is not there: it is not tracked, so a clone that has never run
`tools/fetch-libnb.sh` has no shim to patch. The order matters -- the
translator's payload is fetched after the patches, and its fetch reads the
shim's own patch table, so the table has to be the port's and not upstream's
by the time it runs.

## What is here

| Patch | Why |
|---|---|
| `linux/0001-drm-virtio-accept-ABGR8888-and-XBGR8888-framebuffers` | virtio-gpu advertises only the ARGB orderings, so a guest composing into `RGBA_8888` (`DRM_FORMAT_ABGR8888`) cannot scan out at all |
| `linux/0006-proc-keep-kallsyms-iomem-ioports-and-misc-out-of-an-apps-reach` | a phone's SELinux policy denies `/proc/kallsyms`, `/proc/iomem`, `/proc/ioports` and `/proc/misc` to apps; a PC has no such policy and served all four world readable. The game's device-profiling SDK grepped the symbol table, found `ohci_quirk_qemu` and 188 `kvm_*` symbols and logged *"vm info qemu"* — a fingerprint, not just information leakage |
| `linux/0007-trace-an-opt-in-tracer-for-the-file-syscalls-an-app-makes` | the instrument that found out **whose** file reads matter: an arm64 guest under Houdini does not go through libc, so the port's own module never saw the reads that decided the verdict. A kprobe on the syscall entry sees every attempt, from libc or from the translator, and prints the user-space caller so the two worlds can be told apart |
| `linux/0008-proc-the-maps-filter-keeps-the-host-s-libraries-and-hides-its-binaries` | the fix for that, narrowed by what was measured. The anti-cheat counts the app's mapped files whose ELF `e_machine` is x86 and reports an emulator when a third of them are; on a phone none of an arm64 app's modules is x86, and on this port every host library is. The kernel's `seq_file` machinery already has a "skip this record" answer that `show_map()` had never used, and the guest's reads cannot bypass the kernel — so the x86 **binaries** are dropped from the maps of **one uid** and of nobody else, and the x86 **libraries** stay: the translator needs its own mappings to run, and the coarse filter that hid them killed the game |
| `android/art/aopc-native-bridge-cli` | a bare `app_process` cannot load a guest-ABI library, for two independent reasons: ART passes the **host** ISA to `InitializeNativeBridge`, which libhoudini declines, and its parentless namespace is classed "native" (its search path holds only host libs) so guest libraries never reach the bridged system namespace. Both changes are inert until `persist.aopc.nb.cli` arms the bridge, so the zygote path apps actually use is untouched |
| `android/build/soong/0002-aopc-let-the-heap-limit-reach-the-builder-that-needs-it` | the bootstrap's rule runs the builder under `env -i`, so the builder's environment is EXACTLY what the edge's `env =` says -- and that binding was empty. A `GOMEMLIMIT` set around `m` was therefore dropped on the floor, and soong_build -- the one process in the build that needs a limit, because the Android.bp graph is big enough that its heap reached ~25 GB resident and pushed ~36 GB through the swap -- was never told. The patch passes `GOMEMLIMIT` and `GOGC` through the map the bootstrap already has, and `build.sh` sets the limit to half of the host's RAM. Measured on the same tree with one variable changed: the bootstrap took **8m57s** with the limit and **13m20s** without, and the swap traffic went from ~36 GB to 4.5 GB -- the limit made the build a third faster, because the stall was the builder waiting for the kernel to give pages back |
| `android/external/minigbm/0001-minigbm-the-PC-s-platform-linear-only-and-the-virgl-context-first` | a linear-only `pc` gralloc platform for bare-metal x86, so buffers are not tiled for a GPU that is not doing the compositing create the virgl context before allocating buffers; on a context-init host the kernel makes no virgl context otherwise |
| `android/external/minigbm/0002-minigbm-the-dumb-buffer-backend-for-the-two-drivers-the-PC-has` | Nothing in `drv_backend_list` matches the `amdgpu` kernel driver name (`INIT_DUMB_DRIVER(radeon)` covers pre-GCN only), so gralloc exits at init on any Radeon. Adds a dumb-buffer backend, the same one NVIDIA gets. `-DDRV_AMDGPU` is *not* the fix: `dri.c` is in no build file, and `amdgpu.c` resolves `__driDriverGetExtensions_radeonsi`, which Mesa 26.1 does not export simpledrm owns the UEFI framebuffer until a real GPU driver binds, and nothing matched the name `simpledrm`, so gralloc failed at init and SurfaceFlinger crash-looped instead of falling back to software rendering — 749 restarts in 62 minutes on the AMD workstation. A fallback, never a destination: once amdgpu or i915 binds, simpledrm is evicted and this backend is never consulted |
| `android/external/minigbm/0003-minigbm-the-node-the-gralloc-picks` | `init_try_node()` discarded the one fact that matters when gralloc ends up with no backend: a failed `open()` was a silent `return NULL`, so a card node **refused** looked identical to one never reached. Each attempt now names the node, the kernel driver, and the decoded errno `0005`'s CREATE_DUMB probe is the right test for a process that must **allocate** and the wrong one for a process that only **maps**. Every app links the mapper in-process; the render node is declined, the card node is correctly refused (`private/app.te:606` neverallows it), and the mapper ends up with no driver — so HWUI aborts. Falls back to a render node with the probe suppressed gralloc must allocate on the GPU that scans out, and `init_try_nodes()` took the first node that merely worked. On a two-GPU box that meant amdgpu buffers handed to nouveau: `sync_wait` ETIME, atomic commit EBUSY, `wndw-0: timeout`, blank screen — while every component looked healthy alone. Prefers a card node with a connected connector |
| `android/frameworks/base/0001-aopc_x86-the-desktop-s-own-shell-its-keys-and-the-lock-screen-s-boot-contract` | "the keyguard is showing" is false both *before* the keyguard has ever been shown and *after* the user has dismissed it, so it cannot answer the question the boot order needs answered: has the lock screen been up yet? The delegate sets `sys.aopc.keyguard_shown=1` when the keyguard comes up, and also when there is no keyguard to come up (the binding failed, the service went away, the keyguard is disabled), so a reader is never left waiting for a lock screen that is not coming. A "sys." property does not survive a reboot: it is absent at every boot, and the state it carries is boot-scoped by construction |
| `android/frameworks/base/0004-input-the-game-key-mapper-is-native-so-the-engine-lives-in-the-input-stack` | Android 17 has no supported way for an app to see input destined for another app, which is why third-party key mappers read `/dev/input` and inject from a helper process with root or ADB. This puts the mapper inside `system_server`: it installs itself as the system input filter only while a package with a layout is active, consumes the keys, mouse buttons, wheel ticks and gamepad axes a layout claims, and injects the touches it synthesises through the same native call the stock filter host uses. The control surface is two `IInputManager` methods behind a `signature` permission, so the app needs neither `INJECT_EVENTS` nor root. `setGameKeyMap` returns false for a document it rejected, both methods sit at the end of `IInputManager` because AIDL transaction codes are declaration order, and the engine uninstalls itself on Home so a map cannot outlive the game |
| `android/frameworks/base/0004-input-the-game-key-mapper-is-native-so-the-engine-lives-in-the-input-stack` | the Java half of the above, reduced to a shim: the old `GameKeyMapper.java` engine (1157 lines) is deleted and replaced by five `IInputManager` methods that call straight into the native mapper. The app keeps a plain numeric wire format (`AOPCKEYMAP1 …`) so the native side needs no JSON parser and no new library dependency. `setGameKeyMapperEnabled` is appended **last** in the AIDL because transaction codes are positional, so the existing codes do not move |
| `android/frameworks/base/0004-input-the-game-key-mapper-is-native-so-the-engine-lives-in-the-input-stack` | the mapper's five native methods were declared **static** on `InputManagerService`, but the native code reads the input manager's pointer out of the object that carries it -- the native holder inside `NativeInputManagerService`. A static method is handed the class, not the instance, so the C++ read the pointer from the wrong object and the file did not compile at all. They are instance methods on the native holder now, with the interface carrying them, and `InputManagerService` calls them through the interface it already holds |
| `android/frameworks/native/0002-input-a-native-game-key-mapper-keys-and-mouse-become-touches` | the mapping engine itself, in C++ inside `libinputflinger`: the key → touch translation, the pointer state machine, the timer thread and the injection all run in the input stack, so no key or mouse event passes through Java. The foreground check uses the **focused window's** package rather than the resumed activity, because on a desktop the resumed activity is not what the player is looking at — the old Java engine disarmed itself whenever the resumed activity was a launcher. Mouse aim uses the **raw, pre-acceleration** delta, captured in `CursorInputMapper` before the velocity control runs and plumbed through `NotifyMotionArgs.rawRelativeX/rawRelativeY` |
| `android/frameworks/native/0003-input-the-mapper-the-focused-window-the-aim-the-modifiers-a-refused-lift-and-a-focus-change` | the mapper recorded the focused window's package and never read it, so it stayed armed in every window: a key press in the desktop, in a browser or in the game list was mapped as if the game were in front, and the status line claimed a game was armed when none was. The package is now the mapper's **gate** — a layout is only active while the focused window belongs to the app it was pushed for — and the mapper lets go of the fingers it is holding when the focus moves elsewhere, so the game is not left with a touch it never saw the end of. The dispatcher only updates the package when the focus moves, not on every focus cycle, and clears it when the focus is lost three engine bugs and the mouse sensitivity split in two. The **aim never moved**: `onMouseMoveLocked()` worked the mouse's offset out and put it nowhere, so the finger sat on its anchor while the mouse moved. A **rapid repeat outlived its key**: the queued timer put the finger straight back down and tapped for ever, so the chain now belongs to a run and a run ends with the key. A **pointer that went down beside another one was announced at the wrong index**: the index in the action is the pointer's place in the array, which is sorted by id, so it is the number of pointers with a smaller id and not the number of pointers. And the **mouse sensitivity is per axis** — a 16:9 desktop is not square, so one value cannot serve both — which grows the spec to `AOPCKEYMAP2`. The test module also could not see the mapper's header, so the suite had never been built a binding names the modifier that has to be held for it, and the same key can be in several places at once: the press decides which bindings it fires and remembers them, so the release lifts exactly those, and the engine keeps every binding a code owns and fires all of them. The new **lock** type keeps the POV down with nothing held, which is the middle mouse button toggling the view a refused lift is the frozen screen. The dispatcher refuses an event when its own view of the stream does not match it, and the mapper used to forget the lift anyway: it dropped the pointer from its own view while the dispatcher kept the finger, so the two views disagreed from then on, every later event was refused as well, and the game was left holding a touch it never got the end of. A refused lift or cancel is now kept and tried again (20 ms, fifty times); a refused press is rolled back instead, and the gesture's start time goes back with it the mapper lets go of the fingers it is holding when the game loses the focus, and the thread that does it is woken by a notification. A notification that arrives while the thread is busy is lost, so the thread went to sleep without ever looking at the new focus, and the finger it was holding stayed down in a game that was no longer in front -- a touch the game never gets the end of. The flag goes up before the notification and is read before the thread sleeps, so the change cannot be missed |
| `android/hardware/interfaces/0001-audio-the-PC-s-built-in-mic-the-VINTF-fragment-and-the-ALSA-card-by-capability` | the AIDL audio HAL overwrites the built-in mic's configured address, which is what selects the ALSA capture device; on a PC that pins capture to the analog jack instead of the internal DMIC array |
| `android/packages/apps/Launcher3/0006-launcher3-the-home-screen-waits-for-the-device-and-the-shell-puts-an-app-on-it` | the home screen is the desktop, and the lock screen has to come first: on a phone the launcher runs behind the keyguard from the first moment. Here the lock screen is late -- the keyguard cannot be shown before SystemUI's keyguard services run, and SystemUI's cold start is over ten seconds -- while the launcher draws its window about five seconds into the boot, so the user saw the desktop first and the lock screen after it. The root view is not drawn until the lock screen has been up once, and it is revealed on `ACTION_USER_PRESENT`, so unlocking the device shows a home screen that is already running instead of one that has to be built |
| `libnb/0001-libnb-the-shim-owns-the-translator-and-the-guest-hooks-are-a-contract` (and the seven after it) | the shim is the port's own repository and it is **fetched**, not tracked, so the port's work in it travels as a patch series like every other tree's work. Upstream's `main` carries the tree the port had built against but **not** these eight commits: without the series the tree builds a bridge nobody patches, the pool-B deadlock comes back, and nothing anywhere says so |

Everything else this port needs lives in `android_17/device/aopc/aopc/`,
which is a new device directory rather than a change to an existing project.
That is why this list is short: the kernel is otherwise stock mainline and
AOSP is otherwise stock `android17-release`.
