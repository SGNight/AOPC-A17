# The font crash in `system_server`

AOPC's framework occasionally crashed at boot, sometimes twice in a row, with a
`SIGSEGV` in minikin's font path, then recovered a few seconds later. This page
records the crash, where it occurred, how often it happened, and how the fix
works. It is unrelated to the `libnb` work and to the Intel translator: it came
from AOPC's early font-map load interacting with the framework's boot-time font
loading.

## Signature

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

The fault is in the framework's `Paint.cpp:610`:

```java
const Typeface* typeface = paint->getAndroidTypeface();
typeface = Typeface::resolveDefault(typeface);
minikin::FakedFont baseFont =
        typeface->getFontCollection()->baseFontFaked(typeface->getFontStyle());
```

`typeface->getFontCollection()` reads through an invalid pointer, producing
`fault addr 0x0 (read)` at `baseFontFaked+36`, early in the function. The call
stack above the fault is a text view being measured: `TextView.onMeasure` →
`BoringLayout.isBoring` → `TextLine.measure` → `expandMetricsFromPaint` →
`Paint.getFontMetricsInt`, on the `android.ui` thread in `system_server`.

## When it happened

Fourteen tombstones in AOPC's dropbox carried the symbolised frame:

| When (IST) | When (IST) | When (IST) |
|---|---|---|
| 2026-12-20 18:43 | 2026-12-22 07:33 | 2026-12-22 19:20 |
| 2026-12-20 19:59 | 2026-12-22 08:34 | 2026-12-22 19:48 |
| 2026-12-21 17:10 | 2026-12-22 09:40 | 2026-12-22 22:23 |
| 2026-12-21 20:21 | 2026-12-22 18:11 | 2026-12-23 07:34 |
| 2026-12-21 20:57 | | 2026-12-23 17:40 |

The oldest record (2026-12-20 18:43) already shows the same crash in the same
process with the same stack, three days before the `libnb` work; nothing in the
translator path is involved.

The boot at 2026-12-23 18:03 shows what it looks like within one boot: two
crashes in a row, then recovery:

| When | What happened |
|---|---|
| 18:03:54.936 | `Fatal signal 11 (SIGSEGV), code 128 (SI_KERNEL), fault addr 0x0 in tid 1463 (android.ui), pid 1417 (system_server)` |
| 18:03:57.896 | Same fault in the restarted `system_server`, pid 1984, with the frame above |
| 18:04:00.502 | Third `system_server` (pid 2825) logs `Loading pre-installed system font map for the boot message.` and does not crash |

The framework recovers: zygote restarts it, `sys.boot_completed` becomes 1, and
`system_server`, `zygote64` and `surfaceflinger` are alive. It is not a boot
wedge; the boot stutters.

The two crashes of that boot have no symbolised frame in their dropbox protos
because AOPC's 391 property areas truncate them (the same effect recorded in
`log.md` for Frida runs). The frames above come from the crash buffer.

## Cause

AOPC's patch is the trigger:
`patches/android/frameworks/base/0025-aopc-the-boot-message-s-font-map.patch`
loads the system font map early in `SystemServer.java:2013`:

```java
if (Typeface.getSystemFontMap().isEmpty()) {
    Slog.i(TAG, "Loading pre-installed system font map for the boot message.");
    Typeface.loadPreinstalledSystemFontMap();
}
```

The patch is needed because at r2 the platform's boot-time font loading is
always the optimized path, which leaves the map to `FontManagerService` later in
startup. Without a map the boot message cannot be inflated: pending typefaces
are unset, `Typeface.getNativeInstance()` throws "The Typeface is not fully
initialized", and `system_server` dies on the policy thread.

The early load fills only the Java side. Upstream's own javadoc in
`frameworks/base/graphics/java/android/graphics/Typeface.java:1901` notes:

```java
/**
 * {@link #loadPreinstalledSystemFontMap()} does not actually initialize the native
 * system font APIs. Add a new method to actually load the font files without going
 * through SharedMemory.
 */
public static void loadNativeSystemFonts() { ... }
```

The native side is initialized by `nativeAddFontCollections` →
`minikin::SystemFonts::addFontMap` (`frameworks/base/libs/hwui/jni/Typeface.cpp:377`).
Two paths call it: the platform's `Typeface.setSystemFontMap(SharedMemory)`,
driven by `FontManagerService` (`Typeface.java:1645`), and
`Typeface.loadNativeSystemFonts()`, which nobody in the platform calls (the
only caller in the tree is the Ravenwood test driver).

Boot sequence:

1. AOPC loads the Java font map so the boot message can be inflated.
2. The boot message window is created and the UI thread measures its text.
3. `FontManagerService` starts later and initializes the native font APIs.

If measurement in step 2 happens before native initialization, the default
typeface has no usable font collection and the measurement faults. The third
`system_server` in the 18:03 boot performed the same three steps and did not
crash, so the initial hypothesis was a race.

Closing that race with the patch below did not stop the crash. The faulting
typeface was created before the map existed, and a later map cannot repair it.
Where that typeface is created remains a separate question; the zygote is one
candidate.

## First fix attempt: initialize native fonts early

The first fix called `Typeface.loadNativeSystemFonts()` right after the early
`loadPreinstalledSystemFontMap()`, so native font APIs would be initialized
before the boot message is measured. The change is carried by
`patches/android/frameworks/base/0025-aopc-the-boot-message-s-font-map.patch`
and was committed in the tree as `99c8584288119` on 2026-12-23;
`./tools/check-patch-series.sh` confirms the series matches the built tree.

Measurement on AOPC, 2026-12-23: the image was built, the new `services.jar`
(`sha256 2398dcea…`) was hot-swapped, and AOPC was rebooted twice. The crash
returned both times:

| Run | Result |
|---|---|
| Boot 1 (22:23:55) | Patched branch ran (`Loading pre-installed system font map for the boot message.`); 5.6 s later `system_server` died with `Fatal signal 11 (SIGSEGV), code 128 (SI_KERNEL), fault addr 0x0 in tid 1469 (android.ui)`, frame `baseFontFaked+36` |
| Boot 1 | Restarted `system_server` ran the same branch and did not crash |
| Boot 2 (22:32:32) | Same crash again, `baseFontFaked+36` |
| Boot 2 (22:32:40) | A second crash in the restarted server with a different fault: `code 1 (SEGV_MAPERR), fault addr 0x1f`, frame `baseFontFaked+27` |
| Boot 2 (22:32:43) | Third `system_server` ran the same branch and did not crash; `sys.boot_completed` became 1 |

Three crashes in two boots with the patch, against two in the 18:03 boot without
it. The rate did not change.

## Crash is in the boot message dialog

The frames between the native calls and the window:

```
#12  android.widget.TextView.onMeasure
#28  com.android.internal.widget.AlertDialogLayout.tryOnMeasure
#39  com.android.internal.policy.DecorView.onMeasure
#41  android.view.ViewRootImpl.performMeasure
#44  android.view.ViewRootImpl.performTraversals
#54  android.view.Choreographer.doFrame
#63  com.android.server.UiThread.run
```

That is the `ProgressDialog` that `PhoneWindowManager` shows for the boot
message on the `aopc_x86` path. The faulting measurement is the boot message's
own text, during the window's first traversal on the UI thread.

Two faults in the same function: the first reads address `0x0` at
`baseFontFaked+36`; the second reads `0x1f` at `baseFontFaked+27`.

Disassembly of the shipped `/system/lib64/libminikin.so`
(`_ZN7minikin14FontCollection13baseFontFakedENS_9FontStyleE` at `0x63bc0`):

```
63bdb:  48 8b 46 20          mov    0x20(%rsi),%rax     <- base+27   (mFamilyIndices)
63bdf:  48 85 c0             test   %rax,%rax
63be2:  74 59                je     63c3d
63be4:  8b 00                mov    (%rax),%eax        <- base+36
63be6:  48 8b 4e 08          mov    0x8(%rsi),%rcx      (mMaybeSharedFamilies)
```

`%rsi` is the collection and `%rdi` is the style. `base+27` reads `this+0x20`;
`base+36` reads through the pointer obtained there.

The fault is a wild pointer, not a null one:

| | First crash | Second crash |
|---|---|---|
| Code | `code 128 (SI_KERNEL)`, `fault addr 0x0` | `code 1 (SEGV_MAPERR)`, `fault addr 0x1f` |
| `rax` at fault | `98e6000000048005` | |
| Meaning | A tagged heap pointer; a non-canonical address is reported by the kernel with `si_addr` 0 | `0x1f` is `(uintptr_t)-1 + 0x20`: the collection pointer itself was `0xffffffffffffffff` |

The earlier interpretation ("the collection pointer is null") was wrong. The
collection was not null and no collection was there; the typeface's collection
held freed or uninitialized memory, and the two crashes read two kinds of
garbage.

A null collection is what a typeface never given a font map looks like; a wild
pointer is what a typeface whose native object was freed looks like. A Java
`Typeface` owns its native object through a `Cleaner`, and the native
`Typeface` is deleted when the Java object is collected, while `Paint` keeps a
raw pointer. The next question was who frees the typeface while a `Paint` still
holds it, not when the font map arrives.

The patched branch did run first: the log line appears in
`/data/local/tmp/bootlog.txt` at 22:23:55 and 22:24:07 in boot 1, so early load
and native registration ran before measurement. The race was closed and the
crash remained.

The faulting typeface was not created by the early load; it was created before
the font map existed, and `loadNativeSystemFonts()` cannot repair a typeface
that already has an empty native instance. The zygote was the next candidate:
the `Typeface` class initializes there, the native font map there is never
initialized, and `system_server` inherits class state by fork. That was not
tested further once the real cause was found.

`loadNativeSystemFonts()` risk: it walks `sSystemFontMap` and calls
`getNativeInstance()` on every value, the call that throws "The Typeface is not
fully initialized". It was safe here because the map was built by
`loadPreinstalledSystemFontMap()` from `SystemFonts.buildSystemTypefaces()`,
whose typefaces already carry a native instance. Pending typefaces are the
static fields (`SANS_SERIF`, `SERIF`, `MONOSPACE`), and `setSystemFontMap()`
completes those before returning.

A framework patch is only measured by a rebuilt image and rebooted system; the
first fix measurement did that with the hot-swapped `services.jar` and two
boots.

A side effect to watch: `loadNativeSystemFonts()` registers the pre-installed
collections, and `FontManagerService` later registers deserialized ones through
the SharedMemory path. Minikin's `addFontMapInternal` appends to a vector
without deduplication, so the fallback list can contain both sets. That is
cosmetic duplication, not a crash; the boot log is where to look for it.

## Real fix: keep replaced typefaces alive

The registers showed freed memory. The answer to who frees it is in the
framework.

The boot message's dialog paints with the default typeface, which is the
pending one (`Typeface.DEFAULT`, `SANS_SERIF`): a placeholder completed when the
map arrives. `Paint` extracts the native pointer from the Java typeface
(`android::Paint` keeps a raw `const Typeface*`), so the Paint holds the native
object the pending typeface pointed to at that moment: the "sans-serif" from
the early map.

When the map is replaced (early pre-installed map by the deserialized one),
`Typeface.setSystemFontMap()` completes the pending typefaces again and
`completeTypefaceInitialization()` re-points the pending typeface:

```java
mPendingTypeface.set(initializedTypeface);
```

The old typeface is now referenced only by the dialog's `Paint`. The native
object of a Java `Typeface` is freed by the `Cleaner` the Java object registers
(`NativeAllocationRegistry.registerNativeAllocation`, which registers a
`java.lang.ref.Cleaner` on the `Typeface`): the native object dies when the
Java object is collected. The dialog is still alive, its Paint still points to
the freed object, and the next measurement reads it in
`libs/hwui/jni/Paint.cpp:610`:

```cpp
const Typeface* typeface = paint->getAndroidTypeface();
typeface = Typeface::resolveDefault(typeface);
minikin::FakedFont baseFont =
        typeface->getFontCollection()->baseFontFaked(typeface->getFontStyle());
```

`getFontCollection()` reads a member of the freed object, producing `rax
98e6000000048005` (tagged heap pointer) in one crash and `0xffffffffffffffff`
in the next.

The fix keeps the dropped typefaces:

```java
@GuardedBy("SYSTEM_FONT_MAP_LOCK")
private static final List<Typeface> sRetiredTypefaces = new ArrayList<>();
```

`completeTypefaceInitialization()` adds the typeface it re-points away from to
that list, and `setSystemFontMap()` adds the map's old values before clearing.
A reachable Java `Typeface` is never collected, so its Cleaner never runs and
the native object stays alive for the Paint.

The fix is in the same patch:
`patches/android/frameworks/base/0025-aopc-the-boot-message-s-font-map.patch`
(tree commit `667362ce3109`).

Cost: replaced font-map typefaces stay in memory for the process lifetime; the
font data loaded by the early map is not released. This is the cost of not
freeing an object still referenced by a Paint, paid once at boot.

### Fix measurement (2026-12-24)

Three boots with the fixed image had no font crashes:

```sh
./tools/measure-font-crash.sh --serial 192.168.31.182:33445 --boots 3
```

| Boot | Boot ID | Font crashes | SIGSEGV overall | New framework crashes |
|---|---|---|---|---|
| 1 | `dc925a55-2d34-42e0-865b-9c112af05180` | 0 | 0 | 0 |
| 2 | `bbe8501b-717f-412c-bdea-120886c7852d` | 0 | 0 | 0 |
| 3 | `fec83fde-e13b-4efb-aab5-29363a23bcfe` | 0 | 0 | 0 |

An earlier run of the same script, before the fix that fails a boot that does
not return, produced the same result with boot IDs `5614401c-…`, `e00070bd-…`
and `b4499e80-…`: 0 in all three.

The boot ID comes from `/proc/sys/kernel/random/boot_id`, which changes every
boot and proves each reading is a different boot. The count comes from
`/data/local/tmp/bootlog.txt`, which survives a crashing boot.

The dropbox agrees: framework crash records
(`/data/system/dropbox/system_server_crash@*`) were 361 before the boots and 361
after. The dropbox is independent of log rotation and carried the 348
hot-swap-damage records, so it can be read before and after.

The newest record predates the fix: the last framework crash kept is
`system_server_crash@1798053068187.txt` at 00:41:08, before the first fixed
boot at 01:00:54. A record name includes the millisecond it was written, so
pruning oldest records cannot hide a new crash by keeping the count constant.

Most dropbox records are hot-swap damage, not font crashes: of 361 framework
crash records, 348 are
`IllegalArgumentException: Policy identifier TASK_CONTINUITY_HANDOFF could not
be found` from overwriting the boot classpath with `cp` under running ART. None
is a font crash; the font crash leaves no dropbox record, so the boot log is
where it appears.

One SIGSEGV not related to fonts was `com.google.android.gms`
(`system_app_native_crash@1798054272978`, 01:01:12), the same unrelated crash
present in the baseline boot; it is in the dropbox's other bucket, not the
framework's.

A boot that never returns is a failure, not a skipped boot: the first script
version continued past an unresponsive system and would have reported 0 crashes
because nothing ran. The script now fails a boot that does not return or whose
ID is not new.

One reboot left the network entirely (not just adb, the LAN), then returned at
01:41:40 with a new boot ID and everything intact: the fix in `framework.jar`
(`905e418b…`), dropbox newest record still
`system_server_crash@1798053068187.txt` (00:41:08), count 361, and
`com.rovio.baba`'s blindfold still 1. Persistent properties and the app list
survived.

## Checking on AOPC

```sh
# Measurement: reboot N times and count font crashes
./tools/measure-font-crash.sh --serial "$ADB_SERIAL" --boots 3

# The crash itself
adb -s "$ADB_SERIAL" logcat -b crash -d | grep -A 26 'signal 11'

# Every tombstone kept, with its time
adb -s "$ADB_SERIAL" shell 'ls /data/system/dropbox/ | grep SYSTEM_TOMBSTONE'

# Collectors when the system is not answering:
# /data/local/tmp/bootlog.txt (logcat) and /data/local/tmp/kmsg.txt
```

The cheap sign in a boot log is the pair: a `system_server` that dies and a
framework that restarts. The expensive sign is the frame above.

## Not claimed

- It is not the `libnb` work: the crash predates it by three days and the
  stack contains no translator.
- It is not fixed by patch 0048. Two boots with that image produced three
  crashes, the same rate as without it. The patch is harmless but is not the
  fix.
- The fix in patch 0049 is measured: it is exported, the image carries it, and
  three boots had 0 font crashes with the dropbox count unchanged at 361.
- The zygote hypothesis is closed: the collection was freed memory (a tagged
  heap pointer and `0xffffffffffffffff`), not uninitialized state. The font
  map's replacement frees the Java typeface, and its Cleaner frees the native
  object; the fix keeps retired typefaces alive.
- It is not the cause of the boot animation wedge. That wedge is the keystore's
  synthetic password (`Invalid key blob (internal Keystore code: -33)`), covered
  in [Troubleshooting](13-troubleshooting.md). This crash recovers on its own.
- It is not why the boot message is late. The early load is what makes the boot
  message possible.
