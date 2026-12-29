## What changed

<!-- What the change does and why. Link the relevant docs/ page if there is one. -->

## Verification

- [ ] `./tools/precheck.sh` is clean
- [ ] `./tools/check-patch-series.sh` passes (if patches/ changed)
- [ ] Measured on live AOPC hardware over adb TCP 33445, or state plainly what was not run

## Repo hygiene

- [ ] Upstream AOSP / kernel changes are exported as patches in `patches/`, not left as edits in `android_17/` or `linux/`
- [ ] No binaries (APK, jar, zip, image), keys or personal data committed
- [ ] `CHANGELOG.md` has a new entry at the bottom and `docs/log.md` is appended to (never edited)
- [ ] `aopc-spoof/tools/check-drift.sh` is clean (if the identity changed)
- [ ] Docs match `./build.sh` and the scripts (live kernel v7.3.11, Mesa 26.3.3, adb port 33445)
