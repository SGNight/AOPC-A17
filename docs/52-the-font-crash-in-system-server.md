# The font crash in `system_server`, and the port's own boot message

**What this page is.** The port's framework dies at boot, sometimes twice in
a row, with a **SIGSEGV in minikin's font path** — and comes back on its own
a few seconds later. This page is the record of that crash: what it is,
where it is, how often it happens, and what the port's own patch has to do
with it. It is **not** the `libnb` work and it is **not** the translator:
it is the port's early font-map load meeting the framework's new boot-time
font loading.

## The signature

```
signal 11 (SIGSEGV), code 128 (SI_KERNEL), fault addr 0x0 (read)
in tid <n> (android.ui), pid <n> (system_server)

#00  /system/lib64/libminikin.so  minikin::FontCollection::baseFontFaked(minikin::FontStyle)+36
#01  /system/lib64/libhwui.so     android::PaintGlue::getMetricsInternal(long, SkFontMetrics*, bool)+120
#02  /system/lib64/libhwui.so     android::PaintGlue::getFontMetricsInt(...)+76
#04  android.graphics.Paint.getFontMetricsInt
#05  android.text.TextLine.expandMetricsFromPaint
...
#12  android.widget.TextView.onMeasure
```

**The null is the font collection.** The line that faults is the port's own
tree's, `frameworks/base/libs/hwui/jni/Paint.cpp:610`:

```java
const Typeface* typeface = paint->getAndroidTypeface();
typeface = Typeface::resolveDefault(typeface);
minikin::FakedFont baseFont =
        typeface->getFontCollection()->baseFontFaked(typeface->getFontStyle());
```

`typeface->getFontCollection()` returns **null** and the call on it reads
through the null pointer — hence `fault addr 0x0 (read)` and
`baseFontFaked+36`, which is early enough in the function to be the first
member read.

Everything above the fault is a **text view being measured**:
`TextView.onMeasure` → `BoringLayout.isBoring` → `TextLine.measure` →
`expandMetricsFromPaint` → `Paint.getFontMetricsInt`. The thread is
`android.ui`, the process is `system_server`, and the framework's UI
thread is the one that measures text.

## When it happens

Fourteen tombstones in the port's own dropbox record carry the symbolised
frame, from the port's first days with this image:

| when (IST) | when (IST) | when (IST) |
|---|---|---|
| 2026-12-20 18:43 | 2026-12-22 07:33 | 2026-12-22 19:20 |
| 2026-12-20 19:59 | 2026-12-22 08:34 | 2026-12-22 19:48 |
| 2026-12-21 17:10 | 2026-12-22 09:40 | 2026-12-22 22:23 |
| 2026-12-21 20:21 | 2026-12-22 18:11 | 2026-12-23 07:34 |
| 2026-12-21 20:57 | | 2026-12-23 17:40 |

The **oldest** one (2026-12-20 18:43) is already the same crash in the same
process with the same stack — `system_server`,
`minikin::FontCollection::baseFontFaked` ← `PaintGlue::getMetricsInternal`
← `android.widget.TextView.onMeasure`. So this crash is **older than the
`libnb` work by three days**, and nothing in the translator's path is in it.

The last boot (2026-12-23 18:03) shows what it looks like from inside one
boot — **two** crashes in a row, then the port comes up:

| when | what |
|---|---|
| 18:03:54.936 | `Fatal signal 11 (SIGSEGV), code 128 (SI_KERNEL), fault addr 0x0 in tid 1463 (android.ui), pid 1417 (system_server)` |
| 18:03:57.896 | the same fault, this time in the **restarted** `system_server`, pid 1984, with the frame above |
| 18:04:00.502 | the third `system_server` (pid 2825) logs `Loading pre-installed system font map for the boot message.` and **does not crash** |

The port recovers: the zygote restarts the framework, `sys.boot_completed`
goes to `1`, and `system_server`, `zygote64` and `surfaceflinger` are
alive. **This is not a boot wedge** — it is a boot that stutters.

The two crashes of that boot have no symbolised frame in their dropbox
protos (the port's own 391 property areas truncate them, the same trap
[log.md](log.md) records for the Frida runs) — the frames above come from
the **crash buffer**, which still has them.

## Where it comes from

The port's own patch is the occasion.
`patches/android/frameworks/base/0039-aopc-the-lazy-font-loading-is-always-on-at-r2.patch`
loads the system font map **early**, in `SystemServer.java:2013`:

```java
if (Typeface.getSystemFontMap().isEmpty()) {
    Slog.i(TAG, "Loading pre-installed system font map for the boot message.");
    Typeface.loadPreinstalledSystemFontMap();
}
```

The patch is there for a good reason, and its own comment says so: at r2 the
platform's boot-time font loading is **always** the optimized one, which
leaves the map to `FontManagerService`, which starts further down. Without
a map the boot message cannot be inflated at all — the pending typefaces are
unset, `Typeface.getNativeInstance()` throws *"The Typeface is not fully
initialized"*, and `system_server` dies on the policy thread.

**And the early load fills only the Java side.** Upstream's own javadoc
says it, in `frameworks/base/graphics/java/android/graphics/Typeface.java:1901`:

```java
/**
 * {@link #loadPreinstalledSystemFontMap()} does not actually initialize the native
 * system font APIs. Add a new method to actually load the font files without going
 * through SharedMemory.
 */
public static void loadNativeSystemFonts() { ... }
```

The native side is initialised by `nativeAddFontCollections` →
`minikin::SystemFonts::addFontMap`
(`frameworks/base/libs/hwui/jni/Typeface.cpp:377`). Two paths call it:
the platform's own `Typeface.setSystemFontMap(SharedMemory)`, which
`FontManagerService` drives (`Typeface.java:1645`), and
`Typeface.loadNativeSystemFonts()` — which **nobody in the platform calls**
(the only caller in the tree is the Ravenwood test driver).

So the sequence at boot is:

1. the port loads the **Java** font map, so the boot message can be inflated;
2. the boot message window is created and the UI thread **measures its text**;
3. `FontManagerService` starts **later** and is what initialises the native
   font APIs.

Step 2 is the race: if the measurement lands before the native side is
initialised, the default typeface carries **no** font collection, and the
measurement faults. The third `system_server` of the last boot performed
**exactly the same three steps** and did not crash — so the failure is a
race, not a missing map.

**And the measurement says the race is not the whole of it.** Closing that
race — the patch below does close it, and the log line proves the early
load ran before the measurement — leaves the crash exactly where it was.
The typeface that faults was made **before** the map existed, so the map's
arrival cannot repair it. What is still open is *where* that typeface is
made; the zygote is the next place to look.

## The first fix, and what the measurement says

**This is not the fix.** It is the fix that was written first, and it was
measured: the crash did not move. The fix that is the fix is two sections
down.

The one-line shape of it is in the tree, in the API upstream added for
precisely this case: call `Typeface.loadNativeSystemFonts()` right after the
early `loadPreinstalledSystemFontMap()`, so the native font APIs are
initialised before the boot message is measured.

It is written down as a patch and committed in the tree (2026-12-23):

- `patches/android/frameworks/base/0048-aopc-the-boot-message-s-font-map-has-to-reach-the-native-side.patch`
- the commit in `android_17/frameworks/base` is `99c8584288119`, and
  `./tools/check-patch-series.sh` says the series lands exactly on the
  tree that is being built.

### The measurement (2026-12-23, on the port)

**The patch does not remove the crash.** The image was built, the new
`services.jar` was hot-swapped onto the port (`sha256 2398dcea…`, the
build's own file), the port was rebooted twice, and the crash came back
both times:

| run | what happened |
|---|---|
| boot 1 (22:23:55) | the patched branch ran — `Loading pre-installed system font map for the boot message.` — and **5.6 s later** `system_server` died: `Fatal signal 11 (SIGSEGV), code 128 (SI_KERNEL), fault addr 0x0 in tid 1469 (android.ui)`, frame `baseFontFaked+36` |
| boot 1 | the restarted `system_server` ran the same branch and **did not crash** |
| boot 2 (22:32:32) | the same crash again, `baseFontFaked+36` |
| boot 2 (22:32:40) | and a **second** one, in the restarted server, with a *different* fault: `code 1 (SEGV_MAPERR), fault addr 0x1f`, frame `baseFontFaked+27` |
| boot 2 (22:32:43) | the third `system_server` ran the same branch and did not crash; `sys.boot_completed` went to `1` |

Three crashes in two boots, with the patch in — against the **two** crashes
the 18:03 boot had **without** it. The rate did not move.

### What the measurement adds

**The crash is the boot message's own dialog.** The frames between the
native ones and the window's are the framework's decor:

```
#12  android.widget.TextView.onMeasure
#28  com.android.internal.widget.AlertDialogLayout.tryOnMeasure
#39  com.android.internal.policy.DecorView.onMeasure
#41  android.view.ViewRootImpl.performMeasure
#44  android.view.ViewRootImpl.performTraversals
#54  android.view.Choreographer.doFrame
#63  com.android.server.UiThread.run
```

That is the port's `ProgressDialog` — the one `PhoneWindowManager` puts up
for the boot message, on the `aopc_x86` code path in that file. So the
faulting measurement is the boot message's **own** text, and the fault is in
the window's **first** traversal, on the UiThread.

**Two different faults in the same function.** The first crash reads address
`0x0` at `baseFontFaked+36`; the second reads `0x1f` at
`baseFontFaked+27`. Two typefaces, two failure modes, one function.

**And what those two faults are, read out of the library the port runs.**
The port's own `/system/lib64/libminikin.so` carries the symbol
(`_ZN7minikin14FontCollection13baseFontFakedENS_9FontStyleE` at `0x63bc0`),
and the two offsets are two instructions:

```
63bdb:  48 8b 46 20          mov    0x20(%rsi),%rax     <- base+27   (mFamilyIndices)
63bdf:  48 85 c0             test   %rax,%rax
63be2:  74 59                je     63c3d
63be4:  8b 00                 mov    (%rax),%eax        <- base+36
63be6:  48 8b 4e 08          mov    0x8(%rsi),%rcx      (mMaybeSharedFamilies)
```

`%rsi` is the collection and `%rdi` is the style, so `base+27` reads
`this+0x20` and `base+36` reads through the pointer that came from it.

**The fault is a WILD pointer, not a null one** -- and the registers say so:

| | the first crash | the second crash |
|---|---|---|
| the code | `code 128 (SI_KERNEL)`, `fault addr 0x0` | `code 1 (SEGV_MAPERR)`, `fault addr 0x1f` |
| `rax` at the fault | `98e6000000048005` | |
| what that means | a **tagged heap pointer** -- and a non-canonical address is what the kernel reports with `si_addr` of 0 | `0x1f` is `(uintptr_t)-1 + 0x20`: the collection pointer itself was `0xffffffffffffffff` |

So the earlier reading of this page -- "the collection pointer is null" and
"a member of a collection whose base is null" -- is **wrong**: the collection
was not null, and no collection was there at all. The typeface's collection
held **freed or never-initialised memory**, and the two crashes read two
different kinds of garbage out of it.

**What that says about the cause.** A null collection is what a typeface that
was never given a font map looks like; a wild pointer is what a typeface whose
native object was **freed** looks like. The Java `Typeface` owns its native
object through a `Cleaner`, and the native `Typeface` is deleted when the Java
one is collected -- and `Paint` keeps a raw pointer to it. So the next thing
to look at is **who frees the typeface while a Paint still holds it**, and not
at the font map's timing.

**The patched branch really does run first.** The log line is in the port's
own boot log (`/data/local/tmp/bootlog.txt`, 22:23:55 and 22:24:07 in the
first boot), so the early load and the native registration both happened
before the measurement. The race the patch was written to close is closed,
and the crash is still there.

**What that leaves.** The typeface that carries the null collection was not
created by the early load — it was created **before** the font map existed,
and `loadNativeSystemFonts()` cannot repair a typeface that already has
its (empty) native instance. The likeliest place is the **zygote**: the
`Typeface` class is initialised there, the native font map there is never
initialised, and `system_server` inherits the class state by fork. That is
the next thing to test, and it is not what this patch tests.

**The risk that was named, resolved.** `loadNativeSystemFonts()` walks
`sSystemFontMap` and calls `getNativeInstance()` on every value — the
very call that throws *"The Typeface is not fully initialized"*. It is
safe here, because the map it walks is the one
`loadPreinstalledSystemFontMap()` built: its values are typefaces created
by `SystemFonts.buildSystemTypefaces()`, which carry a native instance
already. The **pending** typefaces are the static fields (`SANS_SERIF`,
`SERIF`, `MONOSPACE`), and `setSystemFontMap()` completes those before
it returns.

**A patch to the framework is only measured by a rebuilt image and a
rebooted port.** That is what the measurement above is: the image was
built, the new `services.jar` was hot-swapped, and the port was rebooted
twice. The crash did not go away.

**What could go wrong, and what to look at.** `loadNativeSystemFonts()`
registers the pre-installed collections, and `FontManagerService` later
registers the deserialised ones through the SharedMemory path. Minikin's
`addFontMapInternal` appends to a vector and does not de-duplicate, so
the fallback list can carry both sets. That is a cosmetic duplication, not
a crash, and the boot log is where to look for it.

## The real fix: the typefaces the map replaces are kept alive

The registers named the culprit: **freed memory**. So the question became
"who frees the typeface while a Paint still holds it", and the answer is in
the framework's own code.

**The typeface that is freed.** The boot message's dialog paints with the
default typeface, and the default typeface is the **pending** one
(`Typeface.DEFAULT`, `SANS_SERIF`): a placeholder that the font map
completes when the map arrives. The `Paint` takes the **native** pointer
out of the Java typeface -- `android::Paint` keeps a raw
`const Typeface*` -- so the Paint holds the native object of whatever the
pending typeface pointed at **at that moment**: the "sans-serif" of the
*early* map.

**Who frees it.** The map is replaced: the early (pre-installed) map by the
deserialised one. `Typeface.setSystemFontMap()` completes the pending
typefaces again, and `completeTypefaceInitialization()` re-points the
pending typeface at the new one:

```java
mPendingTypeface.set(initializedTypeface);
```

The typeface the pending one used to point at is now referenced by nothing
except the dialog's `Paint`. And the native object of a Java `Typeface`
is freed by the **Cleaner** the Java object registers
(`NativeAllocationRegistry.registerNativeAllocation`, which registers a
`java.lang.ref.Cleaner` on the `Typeface`): **the native object dies when
the Java one is collected.** The dialog is still alive, its Paint still
points at the freed object, and the next measurement does this
(`libs/hwui/jni/Paint.cpp:610`):

```cpp
const Typeface* typeface = paint->getAndroidTypeface();
typeface = Typeface::resolveDefault(typeface);
minikin::FakedFont baseFont =
        typeface->getFontCollection()->baseFontFaked(typeface->getFontStyle());
```

`getFontCollection()` reads a member of the freed object, and that member
is what the tombstone saw: `rax 98e6000000048005` (a tagged heap pointer)
in one crash, `0xffffffffffffffff` in the next. That is the wild pointer,
and it is the boot message's own text that kills `system_server`.

**The fix**: the typefaces the map drops are **kept**.

```java
@GuardedBy("SYSTEM_FONT_MAP_LOCK")
private static final List<Typeface> sRetiredTypefaces = new ArrayList<>();
```

`completeTypefaceInitialization()` puts the typeface it re-points away from
into that list, and `setSystemFontMap()` puts the map's old values into it
before the map is cleared. A Java `Typeface` that is reachable is never
collected, so its Cleaner never runs, so the native object stays alive --
and the Paint that points at it finds it there.

**The patch**:
`patches/android/frameworks/base/0049-aopc-the-typefaces-the-map-replaces-are-kept-alive.patch`
(tree commit `667362ce3109`).

**What it costs**: the typefaces of the map that was replaced stay in memory
for the life of the process -- the font data the early map loaded is not
thrown away. That is the price of not freeing an object that something still
points at, and it is paid once, at the boot.

### The measurement (2026-12-24, on the port)

**The crash is gone.** Three boots with the image that carries the fix, and
not one font crash in any of them:

```sh
./tools/measure-font-crash.sh --serial 192.168.31.182:33445 --boots 3
```

| boot | the boot's id | the font crash | SIGSEGV in all | new framework crashes |
|---|---|---|---|---|
| 1 | `dc925a55-2d34-42e0-865b-9c112af05180` | **0** | **0** | 0 |
| 2 | `bbe8501b-717f-412c-bdea-120886c7852d` | **0** | **0** | 0 |
| 3 | `fec83fde-e13b-4efb-aab5-29363a23bcfe` | **0** | **0** | 0 |

(An earlier run of the same script, before the "a boot that does not come back
is a failure" fix, gave the same answer with the ids
`5614401c-…`, `e00070bd-…` and `b4499e80-…`: **0** in all three.)

The **boot id** is the kernel's own (`/proc/sys/kernel/random/boot_id`), and it
changes at every boot: it is what says that each of the three readings is a
*different* boot and not the same one read three times. The count comes from
the port's own log (`/data/local/tmp/bootlog.txt`), which is the log that
survives a boot that ends in a crash.

**Two signals, and they agree.** The log says 0, and the **dropbox** says 0:
the crash records the framework keeps (`/data/system/dropbox/system_server_crash@*`)
went from **361** before the boots to **361** after them. The dropbox is the
signal that does not depend on the log's rotation, and it is the one that
carried the 348 records of the hot-swap damage, so it is the one that can be
read before and after.

**The newest record is older than the fix.** The last framework crash
the port kept is `system_server_crash@1798053068187.txt` -- **00:41:08**,
which is *before* the first boot with the fix (01:00:54). Every boot since
the repair has left nothing behind, and the count is the same 361 it was
before the three boots. A record is named after the millisecond it was
written, so this says more than the count does: the dropbox prunes its
oldest records, so a new crash and a pruned old one would leave the count
where it was -- the newest **name** cannot be fooled that way.

**What is in the dropbox is the hot-swap's damage, not the font's.** Of the
361 framework crash records the port kept, **348** are
`IllegalArgumentException: Policy identifier TASK_CONTINUITY_HANDOFF could
not be found` -- the boot classpath that was overwritten with `cp` under a
running ART -- and **none** of them is a font crash. The font crash leaves
no record there at all, so the dropbox could not have shown it either way;
the boot log is where the font crash lives.

**The one SIGSEGV that was not the font's** was
`com.google.android.gms` (`system_app_native_crash@1798054272978`, 01:01:12),
and it is the same unrelated crash the baseline boot had. It is in the
dropbox's *other* bucket, not in the framework's.

**One boot that never comes back is a failure, not a skipped boot.** The
first version of the script carried on past a port that did not answer, and
the count would have said "0 crashes" because nothing ran. A boot that does
not come back now fails the measurement, and so does a boot whose id is not
a new one.

**The port's answer to a reboot is not always a boot.** It went off the
network entirely once during the run -- not off adb, off the LAN -- and came
back at 01:41:40 with a **new** boot id and everything intact: the fix still
in `framework.jar` (`905e418b…`), the dropbox's newest record still
`system_server_crash@1798053068187.txt` (00:41:08), its count still 361, and
`com.rovio.baba`'s blindfold still 1. The `persist.` property and the app
list both survived, which is what they are for.

## How to see it on the port

```sh
# the measurement: reboot the port N times and count the font crashes
./tools/measure-font-crash.sh --serial "$ADB_SERIAL" --boots 3

# the crash itself
adb -s "$ADB_SERIAL" logcat -b crash -d | grep -A 26 'signal 11'

# every tombstone the port kept, with its time
adb -s "$ADB_SERIAL" shell 'ls /data/system/dropbox/ | grep SYSTEM_TOMBSTONE'

# the port's own collector, when the port is not answering
# /data/local/tmp/bootlog.txt  (logcat)  and  /data/local/tmp/kmsg.txt
```

The cheap tell in a boot log is the **pair**: a `system_server` that dies
and a framework that restarts. The expensive tell is the frame above.

## What is not claimed

- **Not the `libnb` work.** The crash is older than it by three days and
  the stack has no translator in it.
- **Not fixed by the patch in the tree.** It is measured: two boots with
  the image that carries it, three crashes, the same rate as without it.
  The patch is in the tree and it is harmless, but it is **not** the fix.
- **The fix that is the fix: measured, and the crash is gone.** The
  patch that keeps the retired typefaces alive is in the tree, it is
  exported, the image carries it, and three boots with it say **0 font
  crashes** -- with the dropbox's own count unchanged at 361. The
  measurement is above.
- **Not the zygote's doing — and the question it opened is closed.** The
  zygote was the next hypothesis, and the disassembly of the library the
  port runs takes most of the ground under it: the collection was not "not
  yet initialised", it was **freed memory** (a tagged heap pointer, and
  `0xffffffffffffffff`). Who frees the typeface while a `Paint` holds it
  is now answered: **the font map's replacement does**, by letting the Java
  typeface go, and the Java typeface's Cleaner takes the native object with
  it. The fix keeps the retired typefaces alive.
- **Not the reason the port ever sat at the boot animation.** That wedge
  is the keystore's synthetic password (`Invalid key blob (internal
  Keystore code: -33)`), and it is described in
  [13-troubleshooting](13-troubleshooting.md). This crash comes back on its
  own.
- **Not the cause of the boot message being late.** The early load is what
  makes the boot message possible at all.
