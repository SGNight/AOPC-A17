# 39: The Play Store, the armed property area, and the per-app switch

Arming the Play Store killed it because an armed app could not read 427 of AOPC's 781 properties. The fix let the store run again, and the store then installed an arm64 game on AOPC: Stumble Guys, with its `config.arm64_v8a` split, recorded by the package manager as `primaryCpuAbi=arm64-v8a`. The store still refuses some arm64-only catalogue entries for server-side reasons.

## Store verdicts

Measured on AOPC on 2026-12-12, with the real store, the real device record and the app installed and signed in:

| app | store result |
|---|---|
| YouTube (served normally) | **Install** |
| Clash of Clans (arm64 only) | "This app isn't compatible with your device anymore" |
| Free Fire MAX (arm64 only) | "This app isn't compatible with your device anymore" |
| Pokémon GO (arm64 only, not installed) | "Your device isn't compatible with this version" |

`pm clear com.android.vending` did not change the verdict, so it is not cached. The store queries the catalogue with the system's ABI list. The split is the app's ABI: apps served normally have an x86_64 build (Google's apps do; the store's own installed APK carries a `split_config.x86_64.apk`), while arm64-only apps are refused.

## What the store is told about ABI

AOPC claims `ro.product.cpu.abilist = x86_64,arm64-v8a` and `ro.product.cpu.abi = x86_64` globally, matching the real x86_64 system. The identity table (`android_17/device/aopc/aopc/identity/identity.env`) carries the tablet's list (`arm64-v8a,armeabi-v7a,armeabi`), and an armed app answers with the table's values: `Build.SUPPORTED_ABIS` and the two ABI lists come from the zygote's child, where the table is read (patches 0049/0050).

The store must be armed to be told the tablet's list. Arming it killed it:

```
libc: Access denied finding property "servicemanager.ready"
libbinder.BackendUnifiedServiceManager: Waited for servicemanager.ready
failed to attach
Killing 5965:com.android.vending/u0a71 (adj -10000): start timeout
```

## Why an armed app could not read properties

`servicemanager.ready` lives in the area `u:object_r:servicemanager_prop:s0`, and the zygote never maps that area. It maps 56 of AOPC's 380 areas (52 area files plus `properties_serial` and `property_info`), and the unmapped areas hold properties the app has not asked for yet.

An app whose area was not mapped opens it on demand: `ContextsSerialized::GetPropAreaForName()` opens the area file when needed. An armed app cannot do that because AOPC's path policy hides `/dev/__properties__` from armed packages; the area is the property surface the anti-cheat reads by path. The open fails, the area is absent, and the property is unreadable.

Measured on AOPC: 329 of the 380 areas are never mapped by the zygote, and 427 of AOPC's 781 properties live in them. AOPC's code comments on `MakeAreasPrivate()` explain that areas never mapped in this process are left alone because there is nothing to replace, and an armed app cannot open one either because AOPC's path policy hides the area files from armed packages.

The same hole appeared in AOPC's own instrument before the store was armed: every armed app logged `Access denied finding property "libc.debug.gwp_asan.sample_rate.aopc.osarch.probe"`. The framework did not care; the store did.

## Fix: a private copy of every property area

`patches/android/bionic/0006` gives an armed process a private copy of every area, not only the ones the zygote had mapped:

- Areas are opened in the fork's child, where it is still root and its SELinux context is still the zygote's. The path policy hides nothing from root, and the zygote's domain may read every area file (it already reads the 52 it maps).
- The copy belongs to the child (`MAP_PRIVATE`), with the table's values written into it, so AOPC's real values are not in the child's memory and the blindfold is unchanged.
- An area that cannot be copied is skipped and counted, with the reason in one log line: a missing property is better than a dead app. The file size is checked against the area size the property layer unmaps with, because a mapping extending past the file's end causes SIGBUS.

The cost is 380 opens and 380 private copies in the fork of an armed app: a few milliseconds and a few hundred kilobytes (areas are 131 072 bytes each and mostly empty). Unarmed apps pay nothing.

## Measurement on AOPC

Measured on AOPC at 192.168.31.182:33445 with the runtime APEX hot-swapped (`tools/identity-hotswap.sh --reboot`, patched `libc.so` inside the APEX) and the store armed:

| what | before | after |
|---|---|---|
| areas an armed app owns | **50** | **378** |
| `Access denied finding property ...` in an armed app | every run | **none** |
| armed Play Store | killed: `Killing 5965:com.android.vending/u0a71: start timeout` | **runs** (pid 4996) |
| store's `Build.CPU_ABI` | x86_64 | **arm64-v8a** |

The store's own log at its fork:

```
aopc: the identity's Build fields were written; Build.CPU_ABI is now arm64-v8a
```

## Remaining gap: the device record

The store's verdict did not change. An arm64-only game that is not installed (Pokémon GO) still returns "Your device isn't compatible with this version", and installed Clash of Clans still returns "This app isn't compatible with your device anymore".

The store is not the decider. With the store armed, this is what it sends Google (measured from the Finsky request headers and the store's cached device spec):

| what the store tells Google | value |
|---|---|
| User-Agent `device` / `model` / `product` | `SM-X910` |
| User-Agent `hardware` | `qcom` |
| User-Agent `supportedAbis` | `arm64-v8a;armeabi-v7a;armeabi` |
| cached device spec | `arm64-v8a`, `armeabi-v7a`, `armeabi`, `QTI`, `SM8550-AC`, `SM-X910` |

The outgoing request is fully armed: a Galaxy Tab S9 Ultra with an arm64 ABI list. The reply is not:

```
D Finsky: com.nianticlabs.pokemongo not available availableViaToc=true availabilityStatus=6
I Finsky: # ckce@4af83ff2 not available [restriction=9]
I Finsky: Item is not available. Reason: 6
```

YouTube, which is not arm64-only, is served normally, so the refusal is tied to the app's ABI against a server-side device record still known as x86_64.

The store's Settings → About shows the other half:

> Play Protect certification - Certification status unavailable

On a phone this reads "Device is certified" or "Device is not certified". AOPC has no certified profile, and the catalogue is keyed on that profile.

## What the store installed

The store's Games tab offers an **Install** button, and pressing it works. Measured on AOPC on 2026-12-12 with the real store and account:

| what | result |
|---|---|
| app | Stumble Guys (`com.kitkagames.fallbuddies`), 303 MB |
| variant requested and received | `config.arm64_v8a`, the arm64 native libraries (39 MB) |
| package manager | `primaryCpuAbi=arm64-v8a` |
| native libraries | `libil2cpp.so`, `libunity.so`, `libmain.so`, arm64 |
| install | `installation completed for package:com.kitkagames.fallbuddies`, `success=true` |

An arm64 game is installable through the real store: the store served the arm64 build, and AOPC's package manager accepted it because `ro.product.cpu.abilist` includes `arm64-v8a`. The game then runs on AOPC's translator.

What happens at startup is a graphics problem, not a store problem:

```
F DEBUG: pid: 5952, tid: 6102, name: UnityGfxDeviceW
F DEBUG: signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x1ed (write)
F DEBUG: #13 pc ... /system/lib64/libhoudini.so
```

AOPC's crash reader reports `tools/games/ace-crashes.py --pkg com.kitkagames.fallbuddies` → "decided by: the platform (libEGL.so)", with frames in `/vendor/lib64/libgallium_dri.so`: AOPC's Mesa on the PC GPU, on Unity's graphics thread. This is the graphics wall in the same family as other recorded AOPC graphics crashes.

## Arming GMS changed nothing

The device record the catalogue keys on is registered by GMS (`com.google.android.gms`), so GMS was armed too (37 of the kernel's 445 rules), and it did a fresh check-in after boot (`CheckinService_lastCheckinSuccessTime` = 09:49:37). The verdict did not move: Pokémon GO and Clash of Clans still returned `availabilityStatus=6`.

GMS is therefore not in AOPC's list: arming it changed no verdict, and it places a system-critical app, which provides services the framework needs, under the spoof.

## The per-app switch

The identity is AOPC's list of packages (`/data/aopc/identity/identity.apps`). The list is controlled by the user: the framework reads it at every fork, and the path policy follows it. The daemon republishes the kernel's table when the list changes, and an empty list publishes an empty table, so nothing is hidden from anyone.

Games Manager (the key mapper app) already had a switch for one game. It now has one for each app. The switch is on the app's own page ("Enable/Disable AOPC-Spoof") and takes effect at the app's next launch.

A global switch on the home page was built and then withdrawn. Identity control is per app so a single switch cannot turn the identity off system-wide under games that need it. The home page instead shows a mark: Material's `visibility_off` icon on the tile of every app carrying the identity, and nothing on tiles of apps whose identity is off. The state is visible at a glance.

- On: the app joins the list and is closed by the daemon, so it is forked with the identity.
- Off: the app leaves the list and is closed from the app, so it is forked without it, and AOPC's properties are visible to every app again.

One rule keeps this safe in the player's hands: AOPC's own app list is never changed by the global ABI list. Flipping `ro.product.cpu.abilist` to arm64-first boot-loops AOPC.

## Limits and unclaimed results

- The image still ships the old libc until the next `./build.sh android`; the measurement above used a hot-swapped runtime APEX.
- The server-side device record belongs to the Play Store backend and GMS, and AOPC cannot see it.
- Why the catalogue refuses Pokémon GO, Clash of Clans and Free Fire MAX is not settled. The outgoing request is fully armed; a fresh registration (GMS registration state discarded and GMS checked in again, `Checkin Succeeded`, `Checkin Operation finished with result: SUCCESS`) changed nothing; the store's Settings show "Certification status unavailable". The refusal is server-side, keyed on a profile AOPC's identity cannot reach. What is measured is the split: an app with an x86_64 build is served, an arm64-only app is refused, and the Games tab installs the arm64 build of apps it does serve.
- GMS's contribution is not separated. The arm64 install was measured with GMS armed and freshly registered, so GMS may have contributed; the decision is that GMS stays out of AOPC's list because arming it moved no verdict by itself and puts a system-critical app under the spoof.
- Installed Stumble Guys does not run: it dies in AOPC's Mesa on the `UnityGfxDeviceW` thread, a graphics issue rather than a store issue.

## The armed store pulled its own ARM64 build (2026-12-24)

The store's arm64 response also applies to itself and the Play Services it updates. Measured on AOPC: the installed Play Store is 55.1.15-34 with `split_config.arm64_v8a.apk`, and installed Play Services is 26.49.65 with `lib/arm64-v8a/*.so`. Both are user-app updates over the image's priv-apps (`pm list packages -f` places their `codePath` under `/data/app/…`).

The cause is the same mechanism: the store is armed, so it tells the catalogue the system is an ARM64 tablet, and the catalogue serves ARM64 variants, including to the store itself. The cost is the translator: ARM64 Play Services runs under it, and its native module crashes with SIGSEGV in `libtflite_gmscore_jni.so` about once per boot session (docs/52).

The image's native x86_64 build cannot take over because of a versionCode: app clients require a newer Play Services than LiteGapps' x86_64 release provides (`error 9`, `SERVICE_VERSION_UPDATE_REQUIRED`), and an ARM64 app cannot load the x86_64 GMS native Dynamite module (`DynamiteModule: Invalid GmsCore APK`). Details and measurements are in [07-gapps](07-gapps.md).


## The store is unarmed again (2027-01-01)

`com.android.vending` is no longer in the identity app list
(`android_17/device/aopc/aopc/identity/identity.apps`). Armed, the store told
the catalogue the device was an ARM64 tablet and pulled its own ARM64 build and
ARM64 Play Services; Play Services then ran under the translator and its
native module crashed on every boot session ([doc 07](07-gapps.md)). Unarmed,
the store sees the system's `x86_64` ABI list again, and the arm64 catalogue
path documented above no longer applies. Its drirc entry stays, so its GL and
Vulkan identity is unchanged. The catalogue result and the installed versions
after this change are unmeasured until an image built from it boots.
