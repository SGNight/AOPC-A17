# 39. The Play Store, the armed property area, and the switch

**Arming the Play Store killed it — an armed app could not read 427 of the port's 781
properties at all. The fix made the store run again, and the store then **installed an
arm64 game** on the port: Stumble Guys, with its `config.arm64_v8a` split, recorded by
the package manager as `primaryCpuAbi=arm64-v8a`. What the store still refuses is
named on Google's side, not the port's.**

## The store's verdict

Measured on the port (2026-12-12), the real store, the real device record, the app
installed and signed in:

| the app | the store says |
|---|---|
| YouTube (it is served normally) | **Install** |
| Clash of Clans (arm64 only) | **"This app isn't compatible with your device anymore"** |
| Free Fire MAX (arm64 only) | **"This app isn't compatible with your device anymore"** |
| Pokémon GO (arm64 only, not installed) | **"Your device isn't compatible with this version"** |

`pm clear com.android.vending` did **not** change the verdict, so it is not a cached
answer: the store asks the catalogue, and the catalogue is asked with the device's ABI
list.

The split is the app's **ABI**: the apps that are served normally are the ones with an
x86_64 build (the Google apps are — the store's own installed APK carries an
`split_config.x86_64.apk`), and the arm64-only apps are the ones that are refused.

## What the store is told

The port claims `ro.product.cpu.abilist = x86_64,arm64-v8a` and
`ro.product.cpu.abi = x86_64` — the **global** half, which is what the port itself is.
The identity table (`android_17/device/aopc/aopc/identity/identity.env`) carries the
tablet's own list (`arm64-v8a,armeabi-v7a,armeabi`), and an **armed** app answers with
the table's values: `Build.SUPPORTED_ABIS` and the two ABI lists come from the zygote's
child, where the table is read (patch 0049/0050).

So the store has to be **armed** for it to be told the tablet's list. And arming it
killed it:

```
libc: Access denied finding property "servicemanager.ready"
libbinder.BackendUnifiedServiceManager: Waited for servicemanager.ready
failed to attach
Killing 5965:com.android.vending/u0a71 (adj -10000): start timeout
```

## Why an armed app could not read the properties

`servicemanager.ready` lives in the area `u:object_r:servicemanager_prop:s0`, and the
**zygote never maps that area**: it maps **56** of the port's **380** areas (52 area
files, plus `properties_serial` and `property_info`), and the areas it does not map are
the areas that hold the properties the app has never asked for.

An app that has not mapped an area opens it **on demand** —
`ContextsSerialized::GetPropAreaForName()` opens the area's file when it needs it — and
**an armed app cannot open it**: the port's own path policy hides `/dev/__properties__`
from the armed packages (the area is the port's own property surface, and the
anti-cheat reads it by path). So the open fails, the area is not there, and the property
is **not readable at all**.

Measured on the port: **329 of the 380** areas are never mapped by the zygote, and
**427 of the port's 781** properties live in them. The port's own code says so, in the
comment on `MakeAreasPrivate()`: *"The areas that were never mapped in this process are
left alone: there is nothing to replace, and an armed app cannot open one either (the
port's own path policy hides the area's files from the armed packages)."*

The same hole was visible in the port's own instrument long before the store was armed:
every armed app logged `Access denied finding property
"libc.debug.gwp_asan.sample_rate.aopc.osarch.probe"` — the framework does not care,
but the store does.

## The fix

`patches/android/bionic/0006` — **an armed process gets a private copy of EVERY area**,
not only of the ones the zygote had mapped:

- The areas are opened in the fork's **child**, where it is still **root** and its
  SELinux context is still the zygote's. The path policy hides nothing from root, and
  the zygote's own domain may read every area file (it already reads the 52 it maps).
- The copy is the child's own (`MAP_PRIVATE`), with the table's values written into it —
  so the port's own values are **not** in the child's memory, and the blindfold is
  unchanged.
- An area that cannot be copied is **skipped and counted**, with the reason in one log
  line: a missing property is a far better answer than a dead app. The size of the
  file is checked against the area size the property layer unmaps with, because a
  mapping that runs past the file's end is a SIGBUS.

The cost is **380 opens and 380 private copies** in the fork of an armed app: a few
milliseconds, and a few hundred kilobytes (the areas are 131 072 bytes each and mostly
empty). Unarmed apps pay nothing.

## What the fix measured on the port

Measured on the live port (192.168.31.182:33445), with the runtime APEX hot-swapped
(`tools/identity-hotswap.sh --reboot`, the patched `libc.so` inside the APEX) and the
store armed:

| what | before | after |
|---|---|---|
| the areas an armed app owns | **50** | **378** |
| `Access denied finding property ...` in an armed app | every run | **none** |
| the armed Play Store | killed: `Killing 5965:com.android.vending/u0a71: start timeout` | **runs** (pid 4996) |
| the store's `Build.CPU_ABI` | x86_64 | **arm64-v8a** |

The store's own log says it, at its fork: `aopc: the identity's Build fields were written;
Build.CPU_ABI is now arm64-v8a`.

## What is still missing: the device record

The store's **verdict** did not change. An arm64-only game that is not installed (Pokémon
GO) still says **"Your device isn't compatible with this version"**, and the installed
Clash of Clans still says "This app isn't compatible with your device anymore".

The store is not the one that decides. With the store armed, this is what it tells Google
(measured on the port, the Finsky request's own headers and the store's cached device
spec):

| what the store tells Google | the value |
|---|---|
| the User-Agent's `device` / `model` / `product` | `SM-X910` |
| the User-Agent's `hardware` | `qcom` |
| the User-Agent's `supportedAbis` | `arm64-v8a;armeabi-v7a;armeabi` |
| the store's own cached device spec | `arm64-v8a`, `armeabi-v7a`, `armeabi`, `QTI`, `SM8550-AC`, `SM-X910` |

So the request that goes out is **fully armed**: the store says it is a Galaxy Tab S9
Ultra with an arm64 ABI list. The answer that comes back is not:

```
D Finsky: com.nianticlabs.pokemongo not available availableViaToc=true availabilityStatus=6
I Finsky: # ckce@4af83ff2 not available [restriction=9]
I Finsky: Item is not available. Reason: 6
```

An app that is **not** arm64-only (YouTube) is served normally, so what is refused is the
**app's ABI** — against a device the server still knows as x86_64.

The store's own **Settings → About** says the other half:

> **Play Protect certification — Certification status unavailable**

On a phone that line reads "Device is certified" or "Device is not certified". The port
has no certified profile at all, and the certified profile is what the catalogue is keyed
on.

## What the store installed

The store's own **Games** tab offers an **Install** button, and pressing it works. Measured
on the port (2026-12-12), the real store, the real account:

| what | the answer |
|---|---|
| the app | **Stumble Guys** (`com.kitkagames.fallbuddies`), 303 MB |
| the variant the store asked for and got | **`config.arm64_v8a`** — the **arm64** native libraries (39 MB) |
| what the package manager recorded | `primaryCpuAbi=arm64-v8a` |
| the native libraries on the device | `libil2cpp.so`, `libunity.so`, `libmain.so` — the arm64 ones |
| the install | `installation completed for package:com.kitkagames.fallbuddies`, `success=true` |

So the answer to "is an arm64 game installable through the real store" is **yes**: the
store served the **arm64** build of a game, and the port's package manager took it (the
port's own `ro.product.cpu.abilist` carries `arm64-v8a`, so the ABI check passes) — the
game then runs on the port's own translator.

What the game does when it starts is a **different** question, and it is the port's
graphics, not the store:

```
F DEBUG: pid: 5952, tid: 6102, name: UnityGfxDeviceW
F DEBUG: signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x1ed (write)
F DEBUG: #13 pc ... /system/lib64/libhoudini.so
```

The port's own reader says who did it: `tools/games/ace-crashes.py --pkg
com.kitkagames.fallbuddies` → **"decided by: the platform (libEGL.so)"**, with the frames
in `/vendor/lib64/libgallium_dri.so` — the port's own **Mesa** on the PC's GPU, on
Unity's graphics thread. That is the port's own graphics wall, in the family the port's
own crash record already knows.

## The GMS: armed, and it changed nothing

The device the catalogue is keyed on is registered by the **GMS**
(`com.google.android.gms`), so the GMS was armed too (37 rules of the kernel's 445) and
it did a fresh check-in after the boot (`CheckinService_lastCheckinSuccessTime` =
09:49:37, a successful check-in). The verdict did not move: Pokémon GO and Clash of Clans
still answer `availabilityStatus=6`.

The GMS is therefore **not** in the port's list: arming it changed the verdict by nothing,
and it puts a system-critical app (the one that hosts services the framework needs)
under the spoof.

## The switch

The identity is the port's own list of packages (`/data/aopc/identity/identity.apps`),
and the list is the player's: the framework reads it **at every fork**, and the path
policy follows it (the daemon republishes the kernel's table when the list moves, and
an empty list publishes an **empty** table — so nothing is hidden from anybody).

The **Games Manager** (the key mapper app) already had a switch for **one** game. It
now has one for **each** app: the switch stays on the app's **own page** — the one that
says "Enable/Disable AOPC-Spoof" — and it is in force at the next launch of that app.

A **global** switch on the home page was built and then **withdrawn** (the owner:
"aopc-spoof switch on the home page is a bad idea just just it on the individual app
level"). What the home page carries instead is a **mark**: Material's `visibility_off` —
the eye with the line through it — on the tile of every app that carries the identity,
and **nothing** on the tile of an app whose identity is off. So the state is visible at
a glance, without one switch that would turn the identity off for the whole port
underneath the games that need it.

- **On**: the app joins the list and is closed by the daemon, so it is forked with the
  identity.
- **Off**: the app leaves the list and is closed from the app, so it is forked without
  it, and the port's marks are visible to every app again.

One rule makes it safe to leave in the player's hands: the port's own list is **never
flipped by the global ABI list** (the owner's own finding: flipping
`ro.product.cpu.abilist` to arm64-first **boot-loops** the port).

## What is NOT claimed

- The **image** still ships the old libc until the next `./build.sh android`: the
  measurement below was made with a **hot-swapped** runtime APEX.
- The **server-side device record** belongs to the Play Store's own backend and to the
  GMS, and the port cannot see it.
- **Why** the catalogue refuses Pokémon GO, Clash of Clans and Free Fire MAX is not
  settled: the request that goes out is fully armed, a **fresh registration** (the
  GMS's registration state was thrown away and the GMS checked in again — `Checkin
  Succeeded`, `Checkin Operation finished with result: SUCCESS`) changed nothing, and
  the store's own Settings say **"Certification status unavailable"**. So the refusal
  is the server's, keyed on a profile the port's identity cannot reach. What is
  measured is the **split**: an app with an x86_64 build is served, an arm64-only app
  is refused — and the store's **Games** tab installs the arm64 build of the apps it
  does serve.
- The **GMS's** share of the work is not separated. The arm64 install above was measured
  with the GMS **armed and freshly registered**, so the GMS may have had a hand in it;
  the owner's decision is that the GMS stays **out** of the port's list anyway (arming
  it moved no verdict by itself, and it puts a system-critical app under the spoof).
- The installed Stumble Guys **does not run**: it dies in the port's own Mesa (the
  `UnityGfxDeviceW` thread), which is the port's graphics wall and not the store's
  business.

## The armed store pulled its own ARM64 build (2026-12-24)

The store's arm64 answer is not only about the apps it serves: **the store itself and
the Play Services it pulls are ARM64 on the port.** Measured: the installed Play Store
is **55.1.15-34** with `split_config.arm64_v8a.apk`, and the installed Play Services
is **26.49.65** with `lib/arm64-v8a/*.so` — both as **user-app updates over the
image's priv-apps** (`pm list packages -f` puts their codePath under `/data/app/…`).

The cause is this page's own mechanism: the store is **armed**, so it tells the
catalogue the device is an ARM64 tablet, and the ARM64 variants are what the
catalogue then serves — to the store itself included. The price is the translator:
the ARM64 Play Services runs under it, and its native module crashes (SIGSEGV in
`libtflite_gmscore_jni.so`, about one per boot session — docs/52).

The image's own native x86_64 build cannot take over, and the reason is a
**versionCode**, not a preference: the apps' clients require a newer Play Services
than LiteGapps' x86_64 release carries (`error 9`,
`SERVICE_VERSION_UPDATE_REQUIRED`), and an ARM64 app cannot load the x86_64 GMS's
native Dynamite module (`DynamiteModule: Invalid GmsCore APK`). The numbers and the
measurement are in [07-gapps](07-gapps.md).
