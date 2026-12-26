# AGENTS.md

Native **Android 17** on bare-metal x86_64 PCs — a port layer of out-of-tree patches, device recipes and build tooling over a pinned AOSP tree and a mainline Linux kernel. Lunch target: **`aopc-trunk_staging-userdebug`**. Real hardware (Intel iGPU + AMD), not Cuttlefish, not the emulator.

**The scripts are the executable truth.** `build.sh` and `tools/*.sh` outrank every doc, including this file. When they disagree, the scripts win and the docs get fixed.

## Start here

**What this project is.** A port layer — out-of-tree patches, device recipes and build
tooling over a pinned AOSP tree and a mainline Linux kernel, on real x86_64 hardware. The
rules below are the ones an agent breaks most often; the detail is in the sections after.

**Live versions.** Kernel **v7.3.11** + 20 patches (KernelSU built in), **Mesa 26.3.3**,
adb over TCP on guest port **33445** (the host IP moves — use `tools/port-device.sh`).

**The five rules that break the most when they are broken** — each one is written out
once, in *Agent guardrails*; this is the digest, not a second copy of the rule:

1. **Ask the owner before you build.** *Agent guardrails* → *The build*.
2. **A change in an upstream tree is a patch, not an edit.** *Agent guardrails* → *The trees*.
3. **Commit only your own work.** *Agent guardrails* → *The commits*.
4. **Never touch the port's userdata while the port runs.** *Agent guardrails* → *The trees*.
5. **Measure on the device.** *Agent guardrails* → *The verification*.

**This file, section by section:**

| you want to know | the section |
|---|---|
| the rules an agent must not break | *Agent guardrails* |
| which folder a change belongs in | *The repository, folder by folder* |
| the command for each build step | *Setup commands* |
| the code conventions | *Code style* |
| what to run to test | *Testing instructions* |
| how a commit looks | *PR & commit conventions* |
| the traps that have already bitten | *Hard-won rules* |
| what must never be committed | *Security* |
| the deeper documentation | *Where to read more* |

## Agent guardrails

How an AI agent works in this tree. These rules keep a session from damaging the port, from damaging another agent's work, and from wrecking the user's own PC.

**Each rule lives in one place.** The four subsections below are the short, always-read form of the house rules: *The build* (what a build costs and how to run it), *The trees* (where a change goes), *The commits* (how to commit) and *The verification* (what to run before you commit). The topical sections after them carry the detail — *Setup commands*, *The repository, folder by folder*, *Code style*, *Testing instructions*, *PR & commit conventions*, *Hard-won rules*, *Security* — and where a rule is stated twice, the topical section is the one that says it best. Nothing here contradicts anything there; if you find a contradiction, that is a bug in this file: fix it in the same commit as the change that exposed it.

### The build

- **Ask the owner before you run a build.** `./build.sh android` takes **3-4 hours** on this host (24 cores, 31 GB) and an incremental `m` **1-2 hours** — and `soong_build` OOMs at ~28 GB RSS, so **one build at a time, `JOBS=4` on this host** (the clamps are enforced in code: kernel ≤16, soong ≤4). Ask before `android`, `image`, `kernel`, `mesa`, `sync` (it hits the network and re-applies the patch series), a reboot of the port, or anything that writes the port's disk. **The cheap local checks need no permission** — run them as often as you like: `./tools/precheck.sh`, `./tools/typecheck-aopc-ui.sh`, `./tools/typecheck-java.sh`, `./tools/check-aopc-rules.sh`, `tools/host-tests/run-host-tests.sh`, `aopc-keymapper/tools/check-keymaps.py`.
- **Go incremental first, full build last.** The narrow paths exist for exactly this reason, and each is **seconds to minutes** against the shipping path's **1-4 hours**:
  - the key mapper app — `tools/build-keymapper-apk.sh` (aapt2 + kotlinc + javac + d8 + sign, no Soong)
  - the key mapper's tests — `tools/build-keymapper-tests.sh` (builds, installs, runs on the device)
  - the help app — `tools/build-aopchelp-apk.sh`
  - the build tester — `aopc-build-tester/build.sh` (`--abi arm64-v8a` or `--abi armeabi-v7a`)
  - the native engine (`libinputflinger`) — `tools/build-native-module.sh --device libinputflinger`
  - the desktop shell — `tools/typecheck-aopc-ui.sh` + `tools/check-aopc-rules.sh` (both offline)
  - the shell's pure rules — `tools/check-aopc-rules.sh`, no device, no build, no minutes
  - the port's identity at runtime — `tools/identity-hotswap.sh`, `tools/hot-swap-keymapper.sh` (push to the live port, no image)
- **An individual project does not need the system build.** The key mapper, its test harness, the help app and the build tester each build a **signed, installable APK without Soong and without the tree** — the first three carry the **platform certificate**, so `adb install -r` gives them the same signature the framework sees in the image (and the key mapper's hidden-API and signature permissions with it); the build tester signs with its own keystore. The shipping path is still `./build.sh android`, and an app-only build is *not* the image: the APK is what lands on the device, the image is what ships.
- **Never run two builds at once**, never pass `-j$(nproc)` (max `-j16`; soong is already clamped to 4), and never `m` without the right `ANDROID_TARGET` — a wrong target *succeeds* and writes to another product dir.
- **Do not edit a script while it is running.** bash re-reads the file it is executing, so an edit that moves the file under it leaves the shell reading from the wrong offset: a green `./build.sh android` died with `line 814: unexpected EOF`. Make the edit, then start the run.
- **Run the build detached, and work while it runs.** A build is **3-4 hours** of wall clock; do not sit in the foreground waiting for it. Start it in the background with its output to a log file (`nohup ./build.sh android > /tmp/build-android.log 2>&1 &`, or the harness's own background task), then **fetch its progress** — `tail` the log, or read the task's output — at intervals, and **update the docs while it runs**: the `CHANGELOG.md` line and the `docs/log.md` append do not need the build to have finished. A build watched only at the end is a build that wasted the session.

### The trees

- **Keep the upstream AOSP trees clean — every fix in them becomes a patch.** The port's repo tracks **no upstream AOSP project**: `android_17/` is a pinned upstream checkout whose port changes live in `patches/android/<manifest project path>/NNNN-*.patch`, applied by `./build.sh sync patches`. So a change to `frameworks/base`, `bionic`, `external/minigbm`, `system/core` or any other upstream tree is: commit it **in that tree**, then export it with `git format-patch` into `patches/android/<manifest project path>/`, keeping the `NNNN-` prefixes sequential per directory. **The relative path back to the repo root depends on the tree's depth** — `android_17/art` and `android_17/bionic` are two levels down, `android_17/frameworks/base` is three — so count it rather than copying a constant; `patches/README.md` carries the command and the layout. The kernel is the same: `linux/` is upstream, `patches/linux/` carries the deltas. **A hand edit left in the tree is not a fix, it is a fix that the next `sync` deletes.**
- **The port's own trees are tracked in this repo and are edited in place**: `android_17/device/aopc/` (the device target), `android_17/vendor/<x>` (the *recipe* — the APK and blob binaries are not in git), `aopc-ui/`, `aopc-keymapper/`, `aopc-help/`, `aopc-build-tester/`, `tools/`, `docs/`, `patches/`.
- **`aopc-spoof/` is the spoof's mirror, and it is tracked in this repository.** It was a repository of its own until 2026-12-13 — and a clone of this tree then carried an empty `aopc-spoof/` directory and no way to obtain its contents, so the mirror (768 KB of text) is tracked here instead. It must stay a **plain directory**: a `.git` inside it would make git record it as an embedded-repository gitlink. After any change to the spoof's files, **`aopc-spoof/tools/check-drift.sh` must come back clean** — the answer is one of the two syncs, never a merge.
- **Never touch the port's userdata partition while the port runs**, and never leave the disk attached to the host while the port boots: two read-write writers on it tear the keystore's key blobs and the port wedges in the boot animation. Use `tools/port-disk-hotswap.sh` (`attach` / `release` / `check`) and check `findmnt -S /dev/sdX5` before the port boots.

### The commits

- **Commit only your own work.** Read `git status` **before you start** and again before you commit: this tree is shared, and another agent's uncommitted work must survive your session untouched. Stage **explicit paths** (`git add <path> <path>`), never `git add -A` and never `git add .` — under an ignored directory those exit 0 having silently dropped the file. Never `git checkout`, `git restore`, `git stash`, `git reset --hard` or `git clean` over a path you did not change: those are how another agent's work disappears.
- **Never rewrite history that is not yours.** Do not rebase, amend, squash or reword a commit you did not author. Branch from `main` and never push to it directly.
- **Ask the owner before you push.** The port was published at `github.com/SGNight/AOPC-A17`, but **on 2026-12-15 that address answers 404** (signed in as `SGNight` and anonymously) and this clone has **no remote configured**, so there is nowhere to push to until the owner says where. The owner wants the project **kept locally for now**. The history was squashed to a single commit on 2026-12-13, so there is nothing to rewrite and nothing to rebase.
- **Every change ships with its two records**: a line in `CHANGELOG.md` (newest at the bottom) and an append to `docs/log.md` (**append-only — never "fix" history**). A change without them is half-made.
- **Never commit a binary** — *Security* has the rule and the check.

### The verification

- **Review before you write the patch, not after.** `./tools/precheck.sh` is the mechanical gate (fast; it catches the whole-file errors Soong reports only after a multi-minute compile) — run it before the build *and* before asking for a review. Then **read the changed code, not just the diff**, and write the review up as `docs/reviews/YYYY-MM-DD-<kind>-<slug>.md` (`<kind>` is `ponytail-review` or `ponytail-audit`). The existing reviews are the shape to copy.
- **Measure it on the device.** Real hardware beats QEMU: a live port on adb TCP (guest port 33445) is the strongest signal available, so **check the device before starting a QEMU run** — and QEMU is not a test target yet (`GPU=virgl` kernel-panics at `drm_crtc.c:161` before the launcher). `./build.sh test` boots the image and asserts the launcher came up. A patch series is not reproducible until `./tools/check-patch-series.sh` forward-applies it onto the pristine base and gets the tree's HEAD.
- **A patch that adds a method is not evidence the method is reached.** Verify at runtime; a green build and a loaded module are both weaker than one measurement.
- **Do not quote a `logs/…` path as evidence** — `logs/` and `out/` are pruned. Quote the command and the output.

## Setup commands

```sh
./build.sh deps      # host prerequisites (prints dnf packages — dnf, never apt)
./build.sh sync      # fetch AOSP + kernel at pinned revisions (needs network)
./build.sh mesa      # cross-build Mesa (iris,radeonsi,nouveau,virgl,softpipe,zink)
./build.sh kernel    # configure + build bzImage
./build.sh android   # build the AOSP target
./build.sh image     # assemble the bootable GPT disk image
./build.sh run       # boot the image in QEMU/KVM
./build.sh test      # boot it and assert the launcher came up
```

**Order is mandatory: `sync → mesa → kernel → android → image → run`.** `mesa` before `android` (without `libgallium_dri.so` Soong stops); `sync` before everything.

Env overrides: `JOBS`, `KERNEL_JOBS` (clamped ≤16), `SOONG_JOBS` (clamped ≤4), `ANDROID_TARGET`, `USE_LLVM=1` (must stay 1), `DRIVERS`, `VULKAN_DRIVERS`, `ABIS`.

Preflight gate before any build or review: `./tools/precheck.sh` (fast; catches the whole-file errors Soong reports only after a multi-minute compile). `build.sh kernel`, `build.sh android` and `build.sh image` run it themselves (`precheck.sh --all`) and stop on a FAIL — do not add a build path that skips it.

## The repository, folder by folder

### The port's own trees — tracked here, edited in place

| path | what it holds | what belongs in it |
|---|---|---|
| `android_17/device/aopc/aopc/` | our device target — init rc, sepolicy, overlays, `aopc.mk`, the identity tables, the control daemon, the libnb bridge | everything about **this device** |
| `android_17/vendor/` | third-party recipes; **the APK/blob binaries are not in git** | a module definition, never a binary |
| `aopc-ui/` | AOPC desktop shell (Compose) — linked into SystemUI, *not* a plugin APK | the shell's own code |
| `aopc-widgets/` | the macOS-style widgets for the Launcher3 wallpaper — a **real app**, not a SystemUI plugin (a widget provider is bound by name, so it has to be a package of its own); staged into the tree by `tools/stage-aopcwidgets.sh` | the widgets' own code |
| `aopc-keymapper/` | game key mapper app (Kotlin; Compose + Material 3 screens, framework views for the overlay, C native lib for the model) — `aopc-keymapper/AGENTS.md` is the guide to this app alone: its files, how to build and test it, and its traps | the mapper's own code |
| `aopc-help/` | the **AOPC Help** app: the port's own guide, in the port (Kotlin; Compose + Material 3, the articles are Markdown assets read by the tree's own small reader). A system app, **not privileged**, no permission at all, and static on purpose — it reads no property, no file and no network. `aopc-help/README.md` is the guide: the files, the Markdown the reader understands, how to add an article, and the app-only build (`tools/build-aopchelp-apk.sh`, the iteration path; the shipping path is `./build.sh android`) | the articles and the reader |
| `aopc-build-tester/` | the **AOPC Build Tester**: the port's own ARM instrument — the identity, the GPU half, the translator's answers, the DRM half and the anti-cheat's own three x86 scans, all in one armed process. It is an app with a build of its own, so it sits at the top of the tree with the other two. It builds for **arm64-v8a** and **armeabi-v7a** (`build.sh --abi`), licensed under [AOPC Non-Commercial Share-Alike 1.0](aopc-build-tester/LICENSE) (non-commercial, share-alike source; not OSI open source), `aopc-build-tester/README.md` is the standalone guide that travels, and `aopc-build-tester/PORT-RECORD.md` is the port's own long-form record | the instrument's own code |
| `aopc-spoof/` | the **identity** — the port's own "spoof", **as the tree carries it**: the control daemon's source, the property table, the app list, the path policy, the patch series (bionic, frameworks/base, linux) and the instruments. It was a repository of its own until 2026-12-13 and is now a **plain tracked directory** at the top of the tree (a `.git` inside it would make `git add` record it as a gitlink); it **mirrors** the port's copies of the same files, and the patch series the spoof needs is **linked** into the port tree's own `patches/` rather than copied; `aopc-spoof/tools/check-drift.sh` says whether the two still agree, and `aopc-spoof/README.md` is the guide: what each layer answers, how it is built, and how the key mapper talks to it | the **mirror** only — the build reads the port's copies |
| `patches/` | kernel + Android deltas, applied by `./build.sh sync patches` | every fix to an upstream tree |
| `tools/` | build, disk, QEMU, USB, log and instrumentation scripts | the scripts that do the work |
| `docs/` | the knowledge base — `docs/index.md` is the entry point | the prose |
| `docs/codm/`, `docs/games-debugging/`, `docs/reviews/`, `docs/superpowers/` | **local-only, gitignored** research, measurements, dated reviews and in-flight plans kept on the owner's machine — not in a fresh clone. The six check fixtures `tools/precheck.sh` needs are tracked in `tools/check-data/`. References to these paths below are to those local notes | local notes only |
| `manifests/` | AOSP pinned to exact SHAs; the tree is reproducible from this | the pins |
| `config/` | kernel config fragment | the config |
| `firmware/` | GPU blobs linked into the kernel | the blobs |
| `grub-theme/` | the port's GRUB menu theme (Elegant wave/window/right/dark, 1080p, AOPC icon and logo only) — copied onto the ESP by `tools/mkdisk.sh`; `grub-theme/README.md` has the provenance | the theme |
| `build.sh`, `qemu.sh` | the entry points | |

### The fetched trees — never committed; every fix becomes a patch

| path | what it is | how it is pinned |
|---|---|---|
| `linux/` | the mainline kernel clone (~4 GB) | tag `v7.3.11` + `patches/linux/` |
| `android_17/` | the pinned AOSP checkout — 1084 projects, ~350 GB | `manifests/` + `patches/android/<manifest project path>/` |
| `android_17/device/aopc/aopc/libnb/` | libnb, the port's own in-memory bridge patcher — **its own git repository**, fetched by `tools/fetch-libnb.sh`, and **gitignored** here so it cannot become a gitlink | its own upstream; the port's work in it is `patches/libnb/` |
| `android_17/device/aopc/aopc/mesa/` | build output: the cross-built Mesa | rebuilt by `./build.sh mesa` |

**Generated, and never committed:** `out/`, `release/`, `logs/`,
`android-pc.img`, `*.img`, `*.iso`, `*.zst`, `*.7z`.

### Where a change goes

| you want to change | do this |
|---|---|
| the device target — init, sepolicy, overlays, the identity, the control daemon | edit `android_17/device/aopc/aopc/` **in place**; it is tracked here |
| an upstream AOSP project | commit it **in that tree**, then export it with `git format-patch` into `patches/android/<manifest project path>/NNNN-*.patch` |
| the kernel | commit it **in `linux/`**, then export it into `patches/linux/NNNN-*.patch` |
| the identity — what the port claims to be | the port's own source: the patches, `android_17/device/aopc/aopc/identity/` and `aopc_control.c`; mirror it in `aopc-spoof/` and run `aopc-spoof/tools/check-drift.sh` |
| a third-party app | `android_17/vendor/<x>/` — the **recipe**; the binary is fetched and pinned by `tools/fetch-apps.sh` |
| a new port app | its own top-level directory, staged into the tree by a `tools/stage-*.sh` |

**The path back to the repo root depends on the tree's depth** — `android_17/art` and
`android_17/bionic` are two levels down, `android_17/frameworks/base` is three — so count
it rather than copying a constant; `patches/README.md` carries the command and the layout.

## Code style

- **Shell**: `set -euo pipefail`, 4-space indent, `info/ok/warn/die` helpers; fail loudly rather than silently.
- **Never shadow `grep`/`egrep`/`fgrep`** — the kernel and Soong parse their output and an agent/editor grep shim makes AOSP fail with a misleading "Cannot locate config makefile". `build.sh` unsets the wrappers; scripts should do the same.
- **Search with `rg`, and narrow the directory first.** The AOSP tree under `android_17/` is
  huge and `android_17/out` is 133 GB — a search with no path filter over it hangs and a search
  with no path filter over the tree burns the whole context. **Always pass an explicit path**, and
  make it the narrowest one that can hold the answer: the file, then its directory, then the
  module — `rg -n 'pattern' frameworks/native/services/inputflinger/dispatcher/`, never a bare
  `rg` over `android_17/`. Prefer `rg` over `grep` in the shell for the same reason: it skips
  binary files and ignored trees by itself, and it does not trip the `grep` shim rule above. For
  a file you already know, read it — do not search for it.
- **Python**: 3.11 must be first on `PATH` (the host default 3.14 breaks AOSP tooling).
- **Patches**: descriptive filenames, per-directory sequential `NNNN-` prefixes, applied in sorted order. `patches/README.md` has the workflow.
- **App code**: AOSP conventions — `android.bp` modules, no new dependencies without a reason, Compose for the AOPC shell, Kotlin + Compose for the key mapper's screens, framework views for its overlay window, and C for its native model library.
- **XML files: no comments at all.** An agent's comment is where the XML breaks. A double hyphen inside a comment is illegal and `tools/precheck.sh` rejects the **whole file** as "not well-formed" — not the comment, the file — and a comment that says what the code already says is noise. So: **do not write comments into XML**, not even short ones; the reasoning behind a change belongs in the commit message and in `docs/`, and the file itself says only what it has to say. (The port's own shipped XML carries comments written before this rule; leave those alone unless the owner asks for them to go.)

## Testing instructions

- Boot + launcher assertion: `./build.sh test` (QEMU; `TIMEOUT=600`).
- **QEMU is not a test target yet (2026-11-04).** The default `GPU=virgl` guest
  **kernel-panics** at `drivers/gpu/drm/drm_crtc.c:161` (`BUG_ON` in
  `fence_to_crtc`, virtio-gpu fence path), before the launcher; upstream 7.4-rc1
  does not fix it and the repo's own `docs/log.md` (2026-10-30) records the same
  crash family on real hardware. `GPU=simple` boots past GRUB but the guest's
  `eth0` never gets a lease, so adb never comes up. **Do not spend a QEMU run
  proving something the real device proves in seconds.**
- AOPC UI checks: `./tools/test-aopc-ui.sh`.
- Game startup/long-run: `tools/games/game-startup-test.sh`, `tools/games/game-long-test.sh` (the game's scripts live in one place, `tools/games/`: the launcher, the two tests, the health check, and the log and crash readers).
- Keymap presets: `aopc-keymapper/tools/check-keymaps.py` (offline validator for `keymaps.json`).
- Kernel config audit: `./build.sh kernel-config` — a DROPPED-symbol baseline is expected; anything else is a regression.
- Logcat and kernel logs come from `adb` or `./build.sh logs`.

## PR & commit conventions

- **The repository is not published at the moment.** (2026-12-15) It was published at `github.com/SGNight/AOPC-A17` on 2026-12-13 -- the old repository (`SGNight/aosp-pc-x86_64`) was deleted in 2026-12, and the port's history was squashed into a single commit when the port was published under its own name -- but that address **answers 404** now, and this clone carries **no remote at all**. The owner's word on 2026-12-15: **keep the project locally for now**. So a push needs a destination the owner names, and until then nothing goes out. The spoof's mirror is **inside this repository** (`aopc-spoof/`), not a repository of its own -- though `github.com/SGNight/aopc-spoof` (private) is still there.
- Branch from `main` and commit there; never push to it directly.
- Commit style: **lowercase, scope-prefixed, imperative** — `aopc-ui: …`, `aopc-keymapper: …`, `port: …`, `tools: …`, `docs: …`, `patches: …`, `houdini: …`.
- The two records a change ships with (`CHANGELOG.md` and `docs/log.md`) are in *Agent guardrails* → *The commits*.
- When a build or hardware run contradicts a page, fix the page and append to `docs/log.md`. Never let docs drift from the scripts.

## Hard-won rules

Each rule is one bullet with a **bold lead**, so the fastest way in is to grep for the lead
(`rg -n 'abilist|keystore|drirc' AGENTS.md`) rather than read all of it. They are grouped
under the headings below.

- **A patch that adds a method is not evidence the method is reached.** Verify at runtime.
- **Silent-failure traps** — all of these have bitten before: a wrong `ANDROID_TARGET` *succeeds* and writes to another product dir; a failed `mesa` build leaves the old `libgallium_dri.so` in place and the next `android` build still succeeds; `git add -A` under an ignored directory exits 0 having dropped the file.
- **A library that loads is not proof that the library you built is the one that loaded.**
  The port's adb address moves, so `tools/adbx.sh` once kept a stale candidate list of
  its own and every install pushed to *no device* while printing its usual progress —
  the device kept the old `.so` and a whole measurement round measured the wrong build.
  `adbx.sh` now sources `tools/port-device.sh` (one list), and
  `tools/identity-hotswap.sh` prints every file's sha256 **before and after** it pushes
  it. **Compare the digests after any install that changes a library.**
### The identity: what the port claims to be

- **KernelSU is the port's root, and no module is installed or needed.**
  The dispatcher is in the port's own kernel (`KernelSU: welcome to KernelSU version
  32680`, the `adb_root` feature) and the manager app (`me.weishu.kernelsu`) is
  installed. `/data/adb/modules/` and `/data/adb/modules_disabled/` are **both empty**,
  and there is nothing for a provider to inject: **the identity lives in the port's own
  source** (bionic, the framework, the kernel, the control daemon), so it is in place
  from the app's first instruction. **The port answering with no provider is
  load-bearing for the verdict**: the guest probes for
  `/system/lib*/libzygisk_loader.so` and `libzygisk_injector.so`, and all four paths
  are absent, so the guest's answer is the one a phone gives (page
  `docs/codm/README.md`).
- **An in-process property shadow cannot reach `android.os.Build`.** `Build.*` is filled in
  by the **zygote**, so its values are cached before the app process exists: a table
  inside `__system_property_get` never changes what the app sees. To change what a game
  reads from `Build`, the property has to be changed **before the zygote starts** — in
  the port's own case that means the reader in the runtime APEX's `libc.so` and the
  zygote's `libandroid_runtime.so`, which `tools/identity-hotswap.sh` pushes and then
  reboots the port for.
- **The image owns the identity's basics; the port's own table owns the rest.**
  (2026-11-21) The tablet's model, name, device, brand, manufacturer, the per-partition
  names and devices, the per-partition fingerprints and tags, `ro.build.tags`,
  `ro.build.description` and `ro.product.first_api_level` are written in the port's **own
  source** (`android_17/device/aopc/aopc/aopc.mk`, `PRODUCT_PRODUCT_PROPERTIES`), so they
  are in the image itself; the table (`android_17/device/aopc/aopc/identity/identity.env`)
  keeps the five values the build owns
  (`ro.build.type` — the **variant**, and the port must stay `userdebug` or `adb root`
  stops working, `ro.build.flavor`, `ro.build.host`,
  `ro.product.product.{name,device}`, and `ro.hardware`, which is not a build property at
  all but comes from the **kernel command line**, `tools/mkdisk.sh`). `ro.product.locale`
  is in **neither**: the image's own `en-US` is the **default** the framework falls back
  to, the owner's choice is what Settings writes into `persist.sys.locale`, and the
  table is refreshed at every boot (the seed copies `/system/etc/aopc/identity.env` into
  `/data/aopc/identity/`) — a locale in it would fix the device's default at
  every boot and leave the reported property disagreeing with the language the device was
  actually running in. The mechanism is
  init's load order: `PropertyLoadBootDefaults` reads the partitions into a map and
  **the later file wins** (`system/core/init/property_service.cpp:1148`), and the order
  ends with **product last** — so the product partition is the one whose values the device
  reports. `post_process_props.py` runs **per file**, so a name that belongs to another
  partition can be written in the product file, and the build's *optional* per-partition
  fingerprints (`ro.<p>.build.fingerprint?=`) are replaced by a mandatory assignment of the
  same name. **What the image cannot carry is what the build writes mandatorily in the
  same file** — a second mandatory assignment of one name with a different value is a hard
  build error (`post_process_props.py:128`).
- **The platform's codename list is not the device's to change.** (2026-12-01)
  `ro.build.version.all_codenames` looks like a device property — a retail phone
  carries `REL` in it — and the port's own table writes `REL` for the **per-app** half
  of it (`ro.build.version.codename`). It is the **platform's** list of active development
  codenames, and the framework reads it in `frameworks/base/core/java/android/os/Build.java:538`
  at r2 (`:554` at the R1 base):
  `"REL".equals(ALL_CODENAMES[0]) ? new String[0] : ALL_CODENAMES`. The port's
  image is a **development** platform (the tree's release config named it
  `Baklava` and calls it `AOPC` now — `docs/26-the-platform-is-called-aopc.md`),
  and its APEXes declare the platform's name as their `targetSdkVersion`, so an
  empty list makes the package parser refuse
  every one of them — *"Requires development platform Baklava but this is a
  release platform"* (`PackageParser.java:2637` at the R1 base).
  `PackageManagerService` threw
  that **inside its own constructor**, `system_server` crash-looped every five
  seconds, and the port sat at the "Tablet is starting…" animation forever: no
  framework, and with it **no wifi, no adb and no way in** — the port simply
  vanished from the network. The keystore was fine; that is the *other* boot-
  animation wedge, and the two are told apart by the evidence: this one is a
  repeating *"FATAL EXCEPTION IN SYSTEM PROCESS"* in
  `/data/local/tmp/bootlog.txt` with that cause, the keystore one is
  `Invalid key blob (internal Keystore code: -33)`.
  **At r2 the framework tolerates the mismatch instead of refusing it**: the
  parser logs *"Parsed package requires min development platform … but this is a
  release platform. Allowing anyway."* and installs the package
  (`frameworks/base/core/java/android/content/pm/parsing/FrameworkParsingPackageUtils.java:342`).
  So the wedge above is the R1 base's behaviour, not r2's — but **the rule is
  the same**: the image's own codename stays in the global half (it is `AOPC`
  now, and it comes out of the tree's release config, not out of a property —
  the name lands in the APEXes' `targetSdkVersion` too, so the two halves can
  only be changed together; the table's per-app half still says `REL` to the
  game — the game is the only reader that matters there), and the tree's writer
  patch must not write it either: an image that claims to be a release platform
  does not match its own APEXes.
- **A port that will not answer is measured from the disk, not from the port.**
  When the boot wedges, the port has no network and no adb, so the evidence is
  the disk: the port's own collectors write `/data/local/tmp/bootlog.txt`
  (logcat), `/data/local/tmp/kmsg.txt` (the kernel) and
  `/data/vendor/pc/pstore.txt` (the panics) there. `tools/port-disk-hotswap.sh
  attach` mounts the userdata partition here, and the log is a plain file. Do
  **not** go looking for the keystore first: the keystore's repair
  (`tools/reset-lock-key.sh`) is the *other* wedge, and it is not what a
  repeating *"FATAL EXCEPTION IN SYSTEM PROCESS"* is.
- **A change to the image's identity can be measured without a full build.**
  `tools/product-build-prop.py` regenerates `product/etc/build.prop` from the device
  makefile: it reverses the tree's own `build/make/tools/post_process_props.py` over the
  file that is on the port, swaps in the new `PRODUCT_PRODUCT_PROPERTIES`, and runs that
  same post-processor — so the output is byte-for-byte what the build would emit. Push it
  after `adb shell mount -o remount,rw /` (init mounts the root filesystem **read-only**,
  and `adb remount` fails with "Device must be bootloader unlocked"), reboot, and measure.
### The games and the anti-cheat

- **The anti-cheat's verdict is not on the logcat path.** It is in the GAME's own log, in the
  app's external cache directory, and the file is **XORed with 0x73**. `docs/codm/README.md`
  is the entry point for the whole ACE side; `tools/games/codm-log.py` reads the log and
  the verdict, and `tools/games/ace-crashes.py` reads the tombstones and says **who killed
  each game** (the game, the translator, or the port's own tree — three different owners). The verdict
  is **intermittent**: one run is not a measurement, so compare **rates**.
- **The games' crashes are not one wall.** Brawl Stars, Fortnite, Angry Birds and CODM each
  die at their OWN address, and one game can have three of them. A crash that sits in
  `libhoudini.so` is the **translator's** crash (the guest's code lives in its JIT region, so
  the frame alone decides nothing); a fault address like `0xdead1007` is a **marker** the game
  wrote on purpose; a frame in the port's own code (the control daemon, or the patched
  `libc.so` / `libandroid_runtime.so`) is the **port's** bug. Measure it with
  `tools/games/ace-crashes.py`, not with a guess.
- **The GPU is not what the anti-cheat reads.** Its decoded string table has no "Adreno", no
  "GL_RENDERER" and no "vulkan": what it reads is the **memory map**, `/proc/cpuinfo` and
  the brand strings. The drirc's ids cannot move the verdict (page
  `docs/codm/README.md`) — **do not re-run the
  GPU lever.**
- **Frida's agent kills a Houdini guest process on this port (2026-11-05).** The crash is
  inside `/memfd:frida-agent-64.so` (`SEGV_MAPERR` at `0x58`), at any attach time, while
  the same script works against `systemui`. Instrumentation of a game on this port has to
  be **in place from the app's first instruction** — and the port's own source is exactly
  that: the reader in the runtime APEX's `libc.so` and the zygote's `libandroid_runtime.so`
  arm the child before its first instruction. **Re-measured 2026-12-02 with a zero-hook
  control: the same crash byte for byte** (same fault address, same `rip`, same 13 frames), so it is the agent's *presence*
  and not any hook. **One command measures it — `tools/frida/frida-guest-check.sh`** — and one page
  explains it, `docs/18-frida.md`; the frida payloads themselves are **deleted**
  now that the one page and the one script carry them.
- **The spoof is in the tree now, and the whole of it is mirrored at the top of
  this tree.** The mirror lives in **`aopc-spoof/`**, inside this repository (it was a
  repository of its own until 2026-12-13). What it answers is done by the **patches** — bionic
  `0001`-`0005`, frameworks/base `0030` and `0049`-`0051`, linux `0005`-`0008`,
  `0010`-`0013` and `0017`-`0021` — plus the port's own control daemon
  (`android_17/device/aopc/aopc/aopc_control.c`) and its four data files
  (`android_17/device/aopc/aopc/identity/`: `identity.apps`, `identity.env`,
  `meminfo.arm64.txt` and `policy.paths`). All of it is mirrored, with its own README,
  in **`aopc-spoof/`** — a plain directory in this repository, deliberately **not** a
  nested one (a `.git` inside it would make `git add` record a gitlink).
  The port's tree is the **build's input**; the mirror is what makes the whole of
  the spoof reviewable in one place, and `aopc-spoof/tools/check-drift.sh` is the
  check that the two still agree. It is **Apache-2.0**, the port's licence, and it
  carries the port's own source.
### The tree, the series and the provenance

- **Patch author names are not provenance.** "Is this upstream?" is answered by `git merge-base --is-ancestor <pinned SHA> HEAD`, never by reading a `From:` line.
- **An applied patch must be tracked in git.** Check `git status` for untracked files under `patches/`.
- **A point release can turn a warning into a build failure, and the warning can be years old (2026-12-02).** mt76 declares two tracepoint event classes named `dev_reg_evt` (`mt76/trace.h` and `mt76/usb_trace.h`), so the kernel carries two BTF functions and two BTF id entries under one name; `resolve_btfids` matches id entries to BTF types **by name**, one to one, so the second entry can never be matched and it reports `unresolved symbol __bpf_trace_dev_reg_evt`. That warning was printed and ignored for years: `scripts/Makefile.btf` passes `--fatal_warnings` when `CONFIG_WERROR` is set, but the stable fix for `resolve_btfids`' exit status (`201a454df948`, in v7.3.7 as `2fea91a12497`) is what makes the tool actually exit non-zero once it has reported a warning — before the fix, a successful sub-operation overwrote the error status. **So a kernel bump can fail the build on a defect the port has been shipping silently, and the fix belongs in the port's own series** (patch `0009` renames the usb class; the tracepoints are NOT renamed, because an event is named after its own name and its trace system, not after the class it is declared with). *Do not "clean up" patch 0009 as unnecessary — it is the only thing between the kernel and a build.*
### The kernel

- **The kernel is 7.3.11 and it boots; the rule is about init's mount namespaces, not about the kernel version.** The
  2026-10-24 finding ("7.3 does not boot this Android") was a **property of the port's APEX configuration**, not of
  7.3: with compressed APEXes, apexd cannot mount before `/data`, so init's `NeedsTwoMountNamespaces()` is true and
  `SetupMountNamespaces()` calls `unshare(CLONE_NEWNS)`. On 7.3 that unshare hands pid 1's filesystem state to
  `validate_fs_switch()`, which reverted the shared state to nullfs — pid 1's own lookups then failed with ENOENT, every
  init property write was refused and the boot stalled on `servicemanager.ready`. **The port's APEXes are uncompressed
  (`PRODUCT_COMPRESSED_APEX := false`), so apexd mounts them before `/data`, init stays in ONE mount namespace, the
  unshare never happens, and the failure is not reached** (measured 2026-11-13 on v7.3.4: no "VFS: Pid 1 stopped
  sharing filesystem state" line, 0 `SELinux permission check failed`, launcher resumed, KernelSU live). **Keep the
  APEXes uncompressed and keep init on one mount namespace** — re-compressing them, or any change that makes
  `CanMountApexBeforeData()` false, brings the 7.3 failure back on a 7.3 kernel. If the boot stalls on
  `servicemanager.ready` after a kernel bump, look for that kernel line in logcat first: it is the fingerprint.
- **v7.3.9 carries the fix upstream, so the rule is now belt and braces** (2026-12-15, the pin moved 7.3.7 ->
  7.3.9; and 7.3.11 on 2026-12-24, which carries it too). `validate_fs_switch()` no longer reverts `userspace_init_fs` to nullfs: it only logs ("VFS: Pid 1 stopped
  sharing filesystem state", now `pr_info` and not `pr_warn`), and the paths are repaired instead of being reverted
  (`ea9ae7e05cea`, "fs: don't reset userspace_init_fs when PID 1 stops sharing it"); the upstream comment names this
  port's case outright ("Android's init unshares to create a second mount namespace and setns()s right back"). **The
  rule is kept** — it is the port's own configuration and it costs nothing — but it is no longer the only thing between
  the port and that failure, and the line in logcat is now an information and not a symptom.
### The graphics

- **Mesa's on-disk shader cache is off by default on Android upstream** and is enabled by property (`debug.mesa.shader.cache.disable`, dots not underscores) — the knobs are set in `aopc_seed.sh`.
- **`eglQueryString(EGL_VENDOR)` is the platform loader's answer, and on Android it is always "Android".**
  An app links `/system/lib64/libEGL.so` — the platform's loader — and that loader owns
  `eglQueryString`; it answers `EGL_VENDOR` with the hardcoded `sVendorString = "Android"`
  (`frameworks/native/opengl/libs/EGL/egl_display.cpp`). Mesa's driver is a *different* library
  (`/vendor/lib64/egl/libEGL_mesa.so`) and its vendor string is only reachable through
  `EGL_ANDROID_query_string` (`eglQueryStringImplementationANDROID`), which the loader serves from
  the string it cached from the driver at `eglInitialize`. So "Android" is what a **real phone**
  answers too, and it is the right answer here — a measurement that says the EGL vendor is
  "Mesa" or "Qualcomm" through the core entry point measured the wrong library. Mesa patch 0019
  still matters: it is what keeps the driver's EGL vendor and `GL_VENDOR` from disagreeing.
- **The drirc matches a bare process name, and a shell-started program has a path in `argv[0]`.**
  `xmlconfig.c` compares the whole of the name Mesa reads out of `/proc/self/cmdline` (patch 0009)
  against `executable=`, so `/data/local/tmp/com.rovio.baba` does **not** match an entry that says
  `com.rovio.baba` and the process keeps the driver's own strings — no error anywhere. The zygote
  gives every app it starts a bare `argv[0]`, so real games match; a probe started from a shell
  does not. Print the name before believing "the drirc does not apply", or set `MESA_PROCESS_NAME`
  (`os_get_option` reads the environment before the Android property). `tools/eglprobe.c` does the
  re-exec itself.
- **On Android, `eglGetProcAddress` never reaches the driver for a registry function.**
  The platform's loader answers it from `/system/lib64/libGLESv2.so`, which exports the whole
  Khronos registry with its own stubs — measured on the port: all nineteen entry points of the five
  advertised `GL_QCOM_*` extensions are there, `glStartTilingQCOM` comes back non-NULL and calling
  it raises **no** GL error, and a name no registry knows comes back NULL. So a stub added inside
  Mesa's `eglGetProcAddress` for those names is **dead code**: the platform's `findBuiltinWrapper()`
  answers first and the driver is never asked. That is what happened to the stub half of Mesa
  patch 0019, and it was removed rather than kept as decoration.
- Verify behaviour on the live device before claiming a fix works; `ro.*` properties are `exported_default_prop` and a vendor shell may never set them.
### The device, the disk and the boot

- **Never mount the port's userdata partition on the build host while the port is running, and never
  leave the disk attached to the host while the port boots.** Two read-write writers on the same
  partition tear the keystore's key *blobs* — the keymint HAL writes those, not the daemon, so the
  daemon cannot repair them — and the synthetic password's protector blob is the one that fails:
  `Invalid key blob (internal Keystore code: -33)` → `Failed to decrypt blob` → `FATAL EXCEPTION IN
  SYSTEM_PROCESS: android.display` → the user stuck in `RUNNING_LOCKED` behind the "Tablet is
  starting..." screen, once per system_server restart. It has happened twice, and the tell is a port
  that was healthy minutes ago and comes up wedged after the disk was attached here. The repair is
  `tools/reset-lock-key.sh` (run with the partition unmounted; it refuses to run while it is mounted).
- **Move the disk with `tools/port-disk-hotswap.sh`, not by hand.** `attach` mounts the port's disk
  here (and refuses while the port is up, because pulling it out of a running port panics the
  kernel); `release` unmounts **every** partition — including the one the desktop's udisks2 mounted
  by itself — checks the two things that wedge a boot (the keystore's blobs, and
  `ro.hw_timeout_multiplier=16` in `/data/local.prop`), and refuses to finish while anything still
  holds the userdata partition; `check` is the go/no-go verdict and changes nothing. **A boot
  animation that never goes away is this rule being broken**, and the disk is still attached here
  more often than not: check `findmnt -S /dev/sdX5` before the port boots.
- **The port's adb address is not a constant.** It is on wifi and takes its address from the AP's DHCP
  server, so it moves when the network changes (it was `192.168.0.3:33445`, now `192.168.1.51:33445`).
  `tools/port-device.sh` holds the candidate list and resolves the address that answers;
  `ADB_SERIAL` overrides it.
- **A game must be launched fullscreen and immersive.** The desktop shell presents apps in a FREEFORM
  window, and a game that measures its own screen sees a different device in a 1612x907 freeform
  window than in a 1920x1080 fullscreen one, so two runs are not comparable. Use
  `tools/port-device.sh`'s `launch_fullscreen()` — `--windowingMode 1` plus
  `settings put global policy_control 'immersive.full=*'`.
- **Never flip `ro.product.cpu.abilist` to arm64-first.** The framework then picks the arm64 side of
  the system and the port **boot-loops in the boot animation** — it never reaches the launcher and
  never brings up wifi, so adb is unreachable. The value comes from the **image** — the
  build appends `arm64-v8a` to the x86_64 list (`TARGET_NATIVE_BRIDGE_ABI`) — and
  **nothing writes it at run time**, so there is no switch to flip: undo it in the tree and
  rebuild. `ro.*` properties are **write-once** (`property_service.cpp:399`), so
  `/data/local.prop` cannot carry the override either.
- **`android.os.Build` is initialised in the zygote**, so a build property changed on a running
  device is invisible to every app that starts later, and `setprop ctl.restart zygote` ends in
  `reboot,rescueparty` (the zygote is a critical init service). To change what an app sees,
  change **the port's own reader** — it lives in the runtime APEX's `libc.so` and the arming
  in the zygote's `libandroid_runtime.so`, and `tools/identity-hotswap.sh` pushes both and
  reboots. Recipe and the working example: `docs/codm/README.md`.
- **Never leave the port's device asleep or locked.** It is the user's own PC. The screen-off
  timeout will put it to sleep with the keyguard up, and a session that ends on a black rectangle is
  a session that ends with the user coming back to one. Leave it awake, unlocked and on the desktop.
  Do **not** use `input keyevent KEYCODE_SLEEP`: the port consumes it as
  `KEY_GESTURE_TYPE_TOGGLE_POWER` rather than sleeping. To lock for a test, set
  `settings put system screen_off_timeout` short, wait for it, then `KEYCODE_WAKEUP` and unlock with
  `input keyevent 66` (Enter).
- **A hidden API's permission is a separate fact from the call compiling.**
  `UiModeManager.setNightModeActivated` is `@hide` and the service enforces
  `MODIFY_DAY_NIGHT_MODE`; `PowerManager.setPowerSaveModeEnabled` enforces `POWER_SAVER` or
  `DEVICE_POWER`. SystemUI holds both, but the service returns *false* rather than throwing when it
  refuses, so a refused write is silent. Check the permission holder before assuming a write landed.
- **A spec in `quick_settings_tiles_stock` is not a tile on the device.** A tile is only constructed
  when its spec is in the user's tile list, and on this device that list is the stock default:
  `battery` is in it and **`dark` is not**, so there is no `UiModeNightTile` here and nothing calls
  back when the night mode changes. "AOSP builds the tile" is not "the tile exists on this machine".
- **The typecheck script does not cover the framework patches.** `tools/typecheck-aopc-ui.sh`
  compiles the shell module only. A Kotlin or Java error in a `frameworks/base` patch surfaces at
  build time, after a multi-minute compile — so read the patched file against the tree's real APIs
  before the build, not after it fails.
- **Amend a patch while nothing downstream has been applied.** The series is applied by `git am` in
  sorted order, and `build.sh sync patches` skips a patch whose subject is already in the tree's git
  log. A fix that belongs to the change that introduced the behaviour belongs *in* that patch, not
  in a follow-up one: rewrite the commit, then re-export with
  `git format-patch -1 --no-signature`.
- **Never let the discrete GPU into D3 on this port (2026-11-13).** The port's own
  `aopc_gpu_pm.sh` put the idle dGPU into runtime PM on the HP laptop: `aopc-gpu-pm: card0:
  power/control=auto status=suspended`, and the driver resumed it twice (the amdgpu GART is
  reprogrammed on every resume). A D3 cycle of a GPU with no FLR is one-way, so it is a real
  hazard — but **it is not the panic that killed that boot**: the panic text, recovered from the
  EFI pstore, is an ext4 journal abort on the USB stick (see the next rule). Two rules came out
  of it anyway. The script is **opt-in** (`androidboot.aopc_gpu_pm=1`) and skips a card whose PCI
  device reports no `reset_method` — a mobile GPU usually has no FLR, so the D3 cycle has nothing
  to bring the card back with. And `amdgpu.runpm=0` is on every GRUB entry's command line, which
  makes `pm_runtime_forbid()` stop the driver from ever entering D3. Measured on the live device
  afterwards: `power/control=auto` with `runtime_status=active` — the card never sleeps.
- **Pulling the port's disk out from under it panics the kernel (2026-11-13).** The named panic,
  recovered from the EFI pstore on the HP laptop, is `Kernel panic - not syncing: EXT4-fs (device
  sda5): panic forced after error`, and the lines before it are `sd 3:0:0:0: [sda] tag#13 CDB:
  Write(10)`, `I/O error, dev sda, sector 35841280 op 0x1:(WRITE)`, `device offline error, dev
  sda` and `Aborting journal on device sda5-8`: **the USB stick was removed while /data was
  mounted read-write**, ext4 aborted its journal, and ext4 panics when the journal is unusable.
  So the disk is not a passive container — moving it is a kernel-level operation, and the
  symptom of a removal is a panic with no Android-level trace at all. The port's own log
  collectors (about 109 lines a second to that same stick) keep it busy, and the 2026-11-13
  panic's dead writer was `cat` — the kernel log collector.
- **The EFI pstore holds the port's whole panic history, and adb can read it.** The kernel's
  `CONFIG_EFI_VARS_PSTORE` backend stores each panic in the firmware's variable store, and the
  backend can read its own records back, so `/sys/fs/pstore` on a healthy boot still has the
  panics of every boot before it (136 records on the HP laptop, oldest from 2026-10-13).
  `adb shell 'cat /sys/fs/pstore/*'` is the panic text, and it outlives the crash. **Read it
  before the next boot rotates it away.** A panic leaves nothing else behind: the log collectors
  die with the kernel, so their files end mid-line, and the kernel has no 8250 UART, so the panic
  text goes to the screen and nowhere else.
- **A panic also breaks the keystore, and that is what the *next* boot shows.** The keymint HAL
  writes the blobs, not the daemon, so a hard kill during a write leaves one torn and the daemon
  cannot repair it. The symptom is **not** the panic: the next boot reaches system_server, which
  dies in `SyntheticPasswordCrypto.decryptBlob()` → `Invalid key blob (internal Keystore code:
  -33)` → `upgrade_keyblob_if_required_with` → `INVALID_KEY_BLOB`, in `finishUserBoot()` →
  `maybeUnlockUser()`. system_server then crash-loops (dropbox
  `system_server_crash@…`), the user stays `RUNNING_LOCKED` behind FallbackHome, and **the boot
  animation never ends** — a fresh-looking boot with a dead framework. The repair is
  `tools/reset-lock-key.sh` (root, with the partition unmounted), and it is the *only* repair:
  `locksettings clear` needs the old synthetic password to unwrap, and there is none left.
- **A panic leaves nothing behind on this port — unless pstore is read at boot.** The log
  collectors (`cat /dev/kmsg`, logcat) die with the kernel, so their files end mid-line, and the
  kernel has no 8250 UART, so the panic text goes to the screen and nowhere else. The EFI pstore
  backend can read its own record back after a reboot, so `aopc_pstore_dump.sh` copies
  `/sys/fs/pstore/*` to `/data/vendor/pc/pstore.txt` on every boot. **If a panic is reported, read
  that file before the next boot overwrites it.** `CONFIG_NETCONSOLE=y` is already built in, so
  `netconsole=udp://<host>:6666@<iface>` on the command line mirrors the panic to the host over
  UDP and survives the guest's death — that is the capture to add before reproducing a crash.
- **The lock screen has to come before the desktop, and the boot order is measured, not guessed
  (2026-11-14).** On a phone the launcher runs behind the keyguard from the first moment, so the
  user meets the lock screen first. Here the two arrive in the wrong order: the keyguard cannot be
  shown before SystemUI's keyguard services run, and SystemUI's cold start is **12.6 s** on the
  test machine (process at `20:14:08.019`, first startable at `20:14:20.646`, `KeyguardViewMediator`
  at `20:14:22.572`), while launcher3 draws its window at `20:14:17.542` — **five seconds of
  desktop before the lock screen**. The boot message that covers the wait ("Tablet is starting…")
  was drawn over the *desktop*, not over the lock screen, for the same reason.
  **"The keyguard is showing" cannot tell the two apart**: it is false both before the keyguard has
  ever been shown and after the user has dismissed it. The difference is published in
  `sys.aopc.keyguard_shown` (set by `KeyguardServiceDelegate`, also when there is *no* keyguard to
  come up — the binding failed, the service went away, or the keyguard is disabled — so nothing
  waits for a lock screen that is not coming). A `sys.` property does not survive a reboot, so it is
  absent at every boot and the gate is closed by default. launcher3 holds its root view back until
  that property is set and reveals it on `ACTION_USER_PRESENT`; the AOPC taskbar waits for the same
  signal. **Read the boot order out of logcat before changing anything about it** — the timestamps
  above are from a cold boot of the live device.
### This port's quirks

- **Do not edit a script while it is running (2026-11-14).** bash re-reads the file it is
  executing, so an edit that moves the file under it leaves the shell reading from the wrong
  offset: `./build.sh android` finished green and then died with
  `line 814: unexpected EOF while looking for matching '"'`. The build was fine; the script's tail
  was not. Make the edit, then start the run.
- **`adb connect` to an address that is gone does not fail fast.** It sits in the TCP connect, and
  the port's address list is a list of addresses it has *been seen on* — one stale entry was enough
  to wedge a whole module install for two minutes before the live address was tried. Every connect
  goes through `port_adb_connect` in `tools/port-device.sh`, which bounds it; `tools/adbx.sh` uses
  it too.
- **toybox `ls` on this port prints `Invalid argument` for a path that does not exist (2026-11-14).**
  ENOENT comes out as EINVAL — on every path, `/system/bin/definitely-not-here` included — so
  "Invalid argument" from `ls` means **missing**, not "bad argument", and a script that reads that
  string chases the wrong thing. `stat` reports the truth (`No such file or directory`). Measure
  with `stat`, or `[ -e path ]`, not with `ls`'s error text.
- **No app on this port makes an SELinux domain transition (2026-11-14).** Every app process runs
  in `u:r:zygote:s0` — SystemUI, Settings, launcher3, Termux and the port's own privileged
  keymapper alike — while `init`, `system_server` and `surfaceflinger` keep their own domains, and
  the avc log holds 849 `scontext=u:r:zygote` denials and no `platform_app`/`untrusted_app`/
  `termux_app` at all. Two causes: `/system_ext/etc/selinux/system_ext_seapp_contexts` carries
  **only the port's two entries** (203 bytes) beside the platform's `plat_seapp_contexts`
  (4938 bytes) and the runtime prefers the system_ext one, and there is **no
  `mac_permissions.xml`** on the device, so no app gets an `seinfo` and the platform's
  `seinfo=platform` entries cannot match either. The port lives with it because SELinux is
  permissive on the kernel command line, so **the port's own `termux_app` and `aopc_keymapper`
  domains are inert today** — do not read a working app as proof that its domain is applied.
- **An app's data dir holds `cache/` and `code_cache/` only (2026-11-14).** installd creates no
  `files/`, `lib/` or `no_backup/`; those appear when the app itself first runs. Anything that
  seeds a path inside an app's data dir has to **create it itself** — waiting for the app to
  create it is a wait that never ends (this is why the Termux prefix seeder used to burn 120 s
  on every boot and seeded nothing).
- **The guest never reads the kernel's `/proc/cpuinfo` (2026-11-15).** `libhoudini.so`'s
  `sub_2B6340` intercepts the guest's `open("/proc/cpuinfo")` and serves
  **`/system/etc/houdini/cpuinfo.arm64.txt`** (fallback `/system/lib64/arm64/cpuinfo`), so a
  `guest_paths` rule on `/proc/cpuinfo` alone is **dead code for the guest** — it only reaches
  the app's own libc reads. The port's copy of that file was, until this round, **the Android
  emulator's cpuinfo verbatim** (`Processor : AArch64 Processor rev 1 (aarch64)`, implementer
  `0x41`, part `0xd46`) with a Snapdragon `Hardware` line under it, and no phone reports any of
  it. ACE's own parser reads it (`sub_2375CC`, case-sensitive `strstr`: a `Processor` or
  `vendor_id` line wins, `Hardware` breaks the loop, `model name` is the fallback, nothing found
  caches `Unknown`), so the emulator's name was the **first** thing the anti-cheat saw. The file
  is now a real SM8550 identity (`0x51`, variant `0xd`, revision `1`, parts `0x001`/`0x002`/
  `0x004`, eight cores, **no capital-P `Processor` line** — no phone has one).
  **The identity has to be self-consistent**: the cpuinfo says Snapdragon, the properties say
  `kalama`/`SM-X910`, and the drirc answers `Qualcomm`/`Adreno (TM) 740`.
  The `Features:` line stays the **translator-safe** set (`fp asimd evtstrm aes pmull sha1 sha2
  crc32 atomics`) — libhoudini parses it into the guest's `AT_HWCAP` (`sub_2B6480`), so the real
  SM8550's extra tokens (`fphp`, `asimdhp`, `asimddp`, …) would have to be *emulated* by the
  translator. **Measured: the CPU identity is not the deciding input** — with the real SM8550
  file served on **both** sides of the bridge, the verdict is still `EmulatorType is LeiDianX86`.
### The desktop shell

- **The launcher's device profile is in `dumpsys activity top` (2026-11-18).** The launcher prints
  its whole `DeviceProfile` into the activity dump — `minCellSize`, `cellHeightPx`,
  `getCellSize()`, `iconSizePx`, `iconTextSizePx`, `iconDrawablePaddingPx`,
  `cellLayoutBorderSpacePx`, `hotseatBarSizePx` — so a change to `device_profiles.xml` can be
  **measured on the device** instead of argued about. The grid it picked is in the log line above
  it: `all grids = [GridConfig{name='6_by_5', …}]`.
- **The port's launcher runs the "Tablet" display-option, not the "Desktop" one (2026-11-18).**
  `device_profiles.xml` holds two grids with the same 10x12 density — `6_by_5`
  (`deviceCategory` `tablet`) and `desktop_6_by_5` (`deviceCategory` `desktop`) — and the device
  type picks one: the port's launcher reports **`isTablet: true`**, so `6_by_5` and its **"Tablet"**
  display-option are the ones in use and the "Desktop" option is **never read**. Patch 0011 changed
  `minCellHeightLandscape` in the **"Desktop"** option, so **its value never reached the profile**:
  measured on the port, the profile read `minCellSize: PointF(60.0, 52.0)dp` **with patch 0011 in
  the APK and in it**, and the 42 and the 52 builds rendered **byte-identical** icons and labels.
  **A value in a display-option that is not selected is dead code**, and the profile dump is what
  says so.
- **A screenshot is not a measurement until the launcher is started the same way every time
  (2026-11-18).** The same launcher3, the same APK and the same profile draw the home-screen row in
  two places: at y=32 with the labels **whole** (a launcher started as the top window) and at y=76
  with **every label cut in half** (a launcher started while another window — the keyguard, a system
  dialog — was in front). The two renders are not comparable, and the cropped one is what a boot
  produces. Restart the launcher and capture the same way for every build: `am force-stop` →
  `KEYCODE_HOME` → wait → swipe to the page → `screencap`.
- **The cropped labels are a page-height problem, not a cell-size problem (2026-11-18).** The
  workspace's `CellLayout` is **812 px** tall when the launcher starts as the top window
  (`109,1-1811,813`, cell 75 px, the icon and its label 70 px together, the label whole) and
  **604 px** tall when it starts behind another window (`109,107-1811,711`, the leftover centred,
  cell 54 px, **every label cut in half**). **208 px of the page is missing — the hotseat's own bar
  size** — and a cell 6 px short of its content cannot be rescued by a cell-size knob: measured
  with `minCellHeightLandscape` 42 in the option the launcher *does* read, the label shows **4 px of
  11** instead of **7 px of 13**, and the icons are 9 px smaller. Fix the page's height first.
- **The cropped labels are the navigation bar counted twice (2026-11-18).** The launcher is started while
  the lock screen is up, and the system bars are hidden then: the device profile is built for a window
  with **no** navigation bar (`availableHeightPx` 1080, `mInsets.bottom` 0) and the workspace padding is
  derived from those insets. The bar comes back with the lock screen (`mInsets.bottom` **88**),
  `PagedView.onMeasure` measures the page with `heightSize - mInsets.top - mInsets.bottom`, and the
  padding still carries the profile's old insets — so the bar is counted **twice**: the page comes up
  **723 px** where the profile says **811** (`getCellLayoutHeight()`), the cell is **66 px** against the
  profile's **75**, and the icon (**57**) and the label (**13**) are 70 px together, so **every label is
  cut in half**. The page's height *is* the profile's `getCellLayoutHeight()` as long as nothing has
  moved, and **patch 0011** keeps it there: the workspace padding takes the difference. A launcher
  started as the top window after the unlock reads **812 px** because its profile was built *with* the bar
  (992 tall, `mInsets.bottom` 88), so the labels are whole there and cut here — **the same grid, the same
  icons, a different moment.** Read the profile's `getCellLayoutHeight()` and the page's measured height
  together: they are equal when the layout is right.
- **The desktop has three pages, and the game icons are on the middle one (2026-11-22).** The
  launcher holds **three** workspace pages, and the two game icons sit on the **second** of them,
  so anything that makes the launcher reload — a restart, a `force-stop` of an app — scrolls the
  desktop back to the **first** page, and the desktop then shows **no icons at all**. It looks
  exactly like the icons having been deleted, and they are not: the rows are in
  `launcher_6_by_5.db`'s `favorites` table (`container=-100`, `screen=1`) and the icon blobs are in
  `app_icons.db`'s `icons` table (`flags=0`, 7322 and 8275 bytes of icon). `dumpsys activity top`
  says where the page is: the workspace holds `CellLayout{109,1-1811,813}` (the page on screen) and
  `CellLayout{1921,1-3623,813}` (**off-screen to the right**, the page with the icons), and one
  swipe brings both back. **Do not "restore" the icons by writing to the launcher's databases** —
  they were never lost, and a guess that they were is what makes a session rewrite a database that
  was already right.

### The keymapper's bridge and its engine (2026-11-04)

- **AIDL in `frameworks/base` is Java-only.** `frameworks/base/core/java/Android.bp:19` globs
  `**/*.aidl` into `framework-core-sources`, and there is **no `aidl_interface` with a
  `cpp_backend` anywhere in the tree**. A C++ caller in `libinputflinger` therefore has **no
  generated stub** for an AIDL interface and cannot call it directly — not without a new Soong
  module, and not without hand-maintaining a transaction code against the Java stub.
- **The native-to-Java upcall already exists in this subsystem.** `NativeInputManager`, in the
  port's own `frameworks/base/services/core/jni/com_android_server_input_InputManagerService.cpp`,
  implements a native callback interface and JNI-upcalls Java:
  `jniEnv()` → `env->CallVoidMethod(mServiceObj, gServiceClassInfo.<method>, …)` →
  `checkAndClearExceptionFromCallback` (`:508`, `:1045-1051`). `InputFilterPolicyInterface`
  (`frameworks/native/services/inputflinger/include/InputFilterPolicyInterface.h`) is the C++
  pure-virtual side of the same pattern. **Copy that shape**; do not invent a binder stub.
- **`system_server` does not host SurfaceFlinger.** It is its own init service
  (`frameworks/native/services/surfaceflinger/surfaceflinger.rc:1`), and the frame timeline is
  server-side (`Scheduler/FrameTimeline.h`, not `surfaceflinger/FrameTimeline.h`). The per-task
  frame-rate API is `SurfaceComposerClient::addFpsListener(taskId, sp<gui::IFpsListener>)`
  (`libs/gui/include/gui/SurfaceComposerClient.h:993`); the task id is **the framework's**, stamped
  as `METADATA_TASK_ID` by `Task.makeAnimationLeash()` (`wm/Task.java:3216`), so a third-party
  game has to cooperate with nothing.
- **The engine's timer thread is event-driven, not periodic.** It waits on a condition variable
  until a one-shot timer expires or the focus changes (`GameKeyMapper.cpp:1639-1672`).
  `TICK_MS = 16` is a *minimum tap duration and a swipe step* (`:62`), not a loop period.
  "Coalesce on the tick" is not implementable here — coalesce on the **wake-up**, and snapshot
  the state under `mMutex` and push it **after** the lock is released.
- **`setGameKeyMapperBindingPressed` has no caller** and the play-mode control windows are
  `FLAG_NOT_TOUCHABLE` (`MapperService.java:979-985`) because they sit exactly where the engine
  injects its touches. The on-screen controls are an **indicator, not a touch target** — in this
  port and in Panda's. Do not design a feature on the assumption that a tap reaches them.
- **A key code is not a control's identity.** A stick is four codes, one code may own several
  bindings, and the app's `toSpec()` drops the bindings the engine cannot use and **adds** the
  lock (`MapDocument.java:486-505`) while the engine drops more of its own
  (`GameKeyMapper.cpp:447-470`) — so the two sides' binding lists do not agree in length or in
  order. Anything that has to be matched across the bridge needs an **explicit id in the record**.

### Frida on this port (2026-11-04)

- **A method with several overloads rejects `.implementation`** ("has more than one overload, use
  `.overload(<signature>)`"). Iterate `cls[name].overloads` and set the implementation on each
  overload — `overloads` is an **array**, while `overload` is a function; `Object.keys` on the
  latter returns nothing.
- **`this[name].apply(this, arguments)` inside an implementation calls the ORIGINAL exactly
  once** — no double count, no recursion, and it works for the multi-overload dispatcher too.
  Verified on the device against `java.lang.StringBuilder.toString` and `Integer.parseInt`.
- **`Java.enumerateLoadedClasses()` only sees the classes ART has already loaded**, and ART loads
  lazily: with an overlay up it saw 30 of the app's 170 own classes. To inventory a class set,
  take the names from a file and `Java.use()` them — that forces the load.
- **Hooking ~1700 methods killed the app.** The overlay's own classes (`czkeymap.*`) survive it.
  Install hooks in small batches with a turn of the event loop between them, so the log records
  how far the run got.
- **The daemon cannot be instrumented with Frida's Java bridge** ("No data directory found for
  package android") — it runs under `app_process` with no ActivityThread. Read it statically.
- `tools/frida/frida-run.py` wires up the Java bridge, which frida 17 no longer injects into a
  standalone script. Use it, not `frida -e`.

### The pink screen (2026-10-28)

- **A uniform magenta screen is a game-level symptom, not a video symptom.** Unity draws its
  `Default-Pink` (a 4x4 magenta texture) over the whole window when a shader or a resource is
  missing. Shadow Fight 2's intro video showed exactly that. Two different causes, in order:
  1. **The image shipped a `libhoudini.so` the bridge could not use.** The game never got past its own
     start-up and Unity fell back to pink. The image predated the patch reaching the tree, nothing in the
     build knew, and the freeze came back with no visible cause. `build.sh android` now runs
     `tools/check-houdini-blob.sh` (the blob has to be the unmodified Intel donor) and
     `libnb/tools/check-patches.py` (libnb's patch table has to match that blob), and fails the build
     on either.
  2. **`force_glsl_version` pinned for Shadow Fight 2.** Any pinned GLSL version breaks that
     game's intro video: the Unity video shader does not compile under the forced version and
     Unity draws pink over the whole video. Measured 2026-10-28 on an Intel TGL, `pm clear`
     before every run: forced to 300 → magenta, forced to 310 → magenta, **not forced** → the
     video plays. The identity spoof (vendor + renderer) is harmless; only the version pin
     breaks it, so SF2 pins the identity and leaves the version alone. Candy Crush and Bad
     Piggies are measured rendering correctly with a pin, so they keep theirs.
- **A warm shader cache can hide a GLSL-version failure — and did.** The first A/B on SF2 said
  310 was the culprit and 300 was fine; that run measured the cache, not the driver. A second
  run without clearing the app's data came back clean. **Clear the app's data before believing
  any GLSL result**, and treat a "fixed" result that was not re-measured cold as unproven.
- **Check the libhoudini blob before blaming the graphics stack.** `sha256sum
  /system/lib64/libhoudini.so` must be the *donor* digest `a252c506…`
  (`tools/check-houdini-blob.sh`). The fixes are applied to the blob **in memory** by `libnb`, the
  native bridge ART loads (`ro.dalvik.vm.native.bridge=libnb.so`), so the blob on disk is the
  unmodified Intel one. `5c4f83b0…` is the statically patched blob — that is what the device ran
  until libnb took over, and it is not what ships any more. What proves the fix is live is the
  shim's own log: `adb logcat -d -s libnb` must show three sites applied and `pool_b_count = 0x0`
  before initialize.
- **Never read an address the patch engine has not proved is mapped.** (2026-11-22) libnb's engine
  had two bugs of the same shape — reading something that was not there — and both killed the
  zygote inside `Runtime::Init`, which from the outside is a **boot loop**, not a crash in a shim.
  The first kept the `dl_phdr_info*` that bionic's `dl_iterate_phdr()` builds on its own stack
  frame and read it after the call returned. The second read a patch site **back** after refusing
  it (a vaddr in no segment, or a byte of a different build): `base + vaddr` points nowhere, and
  reading it is a wild read. Rules that follow: copy anything a callback lends you, never keep the
  pointer; and only touch an address whose segment you have already found. Both are guarded on the
  host — `cd device/aopc/aopc/libnb && cmake -S test -B /tmp/libnb-test && cmake --build
  /tmp/libnb-test && ctest --test-dir /tmp/libnb-test --output-on-failure` — and the second guard
  is checked by putting the old read-back loop back into a copy of `patch_engine.cpp`: the test
  then dies with SIGSEGV.
- **`adb shell` inside a `while read` loop eats the loop's stdin.** (2026-11-22) `libnb-verify.sh` read
  its list of patch sites from a here-doc and then called `adb shell` inside the loop: adb forwards
  stdin to the device, so the first call swallowed the rest of the list. Only the **first** patch
  site was ever checked and the script still printed `OK` — a green result that measured one third of
  what it claimed. Redirect `</dev/null` on every `adb` call inside such a loop, and **count what you
  checked**: a script that verifies N things must fail when it verified fewer than N.
- **`sed` needs the `s` command, and toybox is stricter than GNU sed.** (2026-11-22)
  `libnb-install.sh` wrote `sed -i '|a|b|' file` — no `s` — and toybox rejected it with `bad pattern`.
  With `set -e` that aborted the install **half way through**, leaving `/system` mounted rw and the
  bridge property half-changed. Two rules: write the `s`; and **check the result, not the exit
  status** — a `sed` whose pattern matches nothing exits 0 and changes nothing, so a successful edit
  has to be confirmed with a `grep` that must match.
- **A second install must not overwrite the backup it will be restored from.** (2026-11-22) The
  install script copied the current `/system` files over the backup on every run. Run it twice and the
  backup became the *modified* state — so `restore` would have put back a `build.prop` pointing at a
  `libnb.so` that the restore had just deleted. The backup is now written only if it is not already
  there.
- **A device-side path tested on the host is always false.** (2026-11-22) `libnb-install.sh` tested
  `[ -f "$BACKUP/build.prop" ]` with a **device** path in a **host** shell, so the on-device restore
  silently skipped `build.prop` and `init.houdini.rc`. The test has to run where the file is:
  `adb shell "test -f $BACKUP/build.prop"`.
- **A name that may or may not already carry its prefix must not be given one twice.** (2026-11-22)
  `Android.bp` passed `USE_NATIVEBRIDGE="libhoudini"` while `CMakeLists.txt` passes `"houdini"`, and
  libnb's `dlopen` fallback glued `"lib"` on unconditionally — producing `liblibhoudini.so`, which
  never resolves. The primary path (`REAL_BRIDGE_PATH`) was correct, so this was latent; it would
  have bitten the moment the bridge moved out of `/system/lib64`. The prefix is now added only when
  it is missing. When a macro is spelled differently by two build systems, check the **strings in the
  built artifact**, not the source: `llvm-strings out/.../libnb.so | grep houdini`.
- **`mount -o remount` needs root, and "not user mountable in fstab" means "you are not root".**
  (2026-11-22) `libnb-install.sh` left `/system` mounted **rw** after a restore, and the disk booted
  fine anyway — which is why it went unnoticed. The cause: after a reboot the port's adbd comes
  back as the *shell* user, `adb root` restarts adbd, and any command sent before that finishes runs
  as shell. `mount -o remount,rw /` then answers `not user mountable in fstab`, which reads like
  the filesystem refusing but really means "not root". Two rules: **take the root shell and WAIT for
  it** (`adb shell 'id -u'` must answer `0`) before remounting; and **check the result of the
  remount** (`mount | grep ' on / '` must show `ro`) instead of `|| true`. A leftover rw mount does
  not break the boot — the port mounts `/` ro from `fstab.aopc` on every boot — but it leaves the
  system partition writable for the rest of the session, which is exactly the state that let a
  half-finished install go unnoticed.
- **A hot-swap may not overwrite a file the running system has mapped.** (2026-12-24) The font
  fix lives in `/system/framework/framework.jar`, and the boot classpath's compiled images
  (`/system/framework/x86/boot.art`, `boot-framework.art`, `boot-framework.oat`,
  `/system/framework/boot-framework.vdex`) belong to it -- all of them have to move together, or
  ART refuses the boot image. They were copied over with `cp`, which truncates and rewrites the
  file **in place**, and the running ART had `boot.art` **mmapped**: the profile data in memory
  turned into the new file's bytes mid-flight, `system_server` died with *"Policy identifier
  TASK_CONTINUITY_HANDOFF could not be found"*, the framework restarted, and the tablet went back
  to the boot animation **62 times** in one boot. Two rules: a file the running system maps (the
  ART images, the `.vdex`, the kernel's own) is written with a **rename** (copy to a temporary
  name, then `mv` over it) or not at all; and a boot classpath is swapped with the port **down**,
  by writing the build's own partitions from `./build.sh image`.
- **A bind mount alone does not change what apps run.** Apps are forked from zygote and inherit
  its `libhoudini` mapping, so the framework has to be restarted (`stop; start`) after the mount.
  `tools/houdini-swap.sh` does both and then reads the patched bytes back out of the zygote's
  mapping.
- **A warm shader cache can hide a GLSL-version failure.** Clear `/data/aopc/mesa` and the app's
  own data whenever the GLSL version is part of an A/B, or the run measures the cache, not the
  driver.

### Mesa

- **The DRM-format-modifier path carries the plane offset in the image.** For an image created
  with `VK_IMAGE_TILING_DRM_FORMAT_MODIFIER_EXT`, `setup_image_pnext()` puts the plane offset
  into the `VkSubresourceLayout` and Vulkan requires `memoryOffset == 0`. Adding the dma-buf
  plane offset at bind time as well applies it twice and the driver reads the plane from past the
  end of the buffer — the chroma comes back as noise. This is what patch
  `0007-zink-apply-the-dma-buf-plane-offset…` got wrong on Intel (ANV) while fixing NVK.
- **One drirc, in the image.** `driParseConfigFiles()` is an if/else: `DRIRC_CONFIGDIR` *replaces*
  `/system/etc/drirc`, it does not merge with it. The runtime copy under `/data/aopc/dric` and the
  `debug.mesa.drirc.configdir` property are gone; a leftover property silently unspoofs every game.
- **A Mesa hot-swap needs a reboot.** The zygote preloads Mesa, so a pushed `libgallium_dri.so`
  only takes effect after a reboot. Prove it with the sha256 and a runtime marker.
- **Never reconfigure the Mesa build dir by hand.** A `meson --reconfigure` without the pinned
  `PKG_CONFIG_LIBDIR` finds the *host's* zstd, libudev and spirv-tools and the Android build then
  fails on a missing `zstd.h`. Use `tools/build-mesa.sh`, which always configures from scratch.
- **Mesa's `VIDEO_CODEC_*` switches are not Android's codecs.** They are Mesa's own software
  codecs for the Vulkan video extensions; the H.264 decode path here is AOSP's Codec2 software
  decoder, and a Mesa bump needs no ffmpeg or libavcodec work.

## Security

- **Never commit APKs, jars, zips or other binaries.** `git ls-files | grep -cE '\.(apk|jar|zip)$'` must be **0**. Artifacts are fetched by `tools/fetch-apps.sh`, pinned by version + sha256, and it **hard-fails** on a mismatch, an unreachable host, or an APK with no `lib/x86_64/`. The pin in that script is the provenance record.
- `android_17/vendor/` is git-ignored by design; only recipes are tracked. Adding a file there needs `git add -f` or a `!<path>` rule below the wildcard — then confirm it is actually staged.
- Preserve upstream app signatures (`presigned: true`, no `certificate:`) — re-signing breaks GMS↔Play signature checks.
- Never commit secrets, keys or a device's personal data; `*.img`, `*.zst`, `OVMF_*.fd` and `demo-capture/` are ignored for a reason.
- SELinux is **permissive on the kernel cmdline** — that is a deliberate port decision, not a bug to "fix" silently.
- KernelSU is built in (`CONFIG_KSU=y`), never an LKM.

## Where to read more

`docs/index.md` is the entry point, and every page below is a **live** document — the
scripts win over it, and a run that contradicts a page means the page gets fixed.

| the question | the page |
|---|---|
| what the port is, and where it started | `docs/00-introduction.md` |
| the design, layer by layer | `docs/01-design.md` |
| building it, and what each step costs | `docs/02-building.md` |
| the kernel: the pin, the series, the config | `docs/03-kernel.md` |
| Mesa: the drivers, the drirc, the cross-build | `docs/05-mesa-graphics.md` |
| the patch workflow, per project | `docs/10-patches.md` |
| when something is wrong on a running port | `docs/13-troubleshooting.md` |
| the GL identity — vendor, renderer, version | `docs/19-gl-spoofing.md` |
| the desktop widgets | `docs/23-widgets.md` |
| the platform's own name | `docs/26-the-platform-is-called-aopc.md` |
| the help app | `docs/31-aopc-help.md` |
| the kernel's own name | `docs/37-the-kernel-s-own-name.md` |
The dated reviews under `docs/reviews/` and the game/anti-cheat notes under
`docs/codm/` and `docs/games-debugging/` are local-only and gitignored;
`docs/log.md` is the tracked append-only history of the port, and
`tools/check-data/` holds the check fixtures the preflight reads.
