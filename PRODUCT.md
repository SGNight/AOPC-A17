# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

PC users running Android on bare-metal x86_64 (Intel iGPU + AMD). Desktop workflow: mouse + hardware keyboard, freeform windows, taskbar-driven multitasking.

## Product Purpose

AOPC UI is the desktop shell layer: bottom taskbar, bottom-left start menu, right-edge action center + calendar, overview. It ships as `AOPCUIShared`, a static library linked into SystemUI, and is enabled by default (`persist.aopc_ui.enabled=1`). Success = boots to launcher, taskbar visible, panels usable in light + dark, SystemUI never dies.

## Positioning

Stock SystemUI keeps running — the AOPC UI code is compiled into it and draws its own overlay windows in that process. It is deliberately **not** a plugin: a plugin's separate classloader strips Compose's `$stable` fields (`NoSuchFieldError` on the first composition) and a plugin crash restarts SystemUI. Rebase costs nothing (~35 Kotlin files owned).

## Operating Context

Bare-metal PC, Shell desktop mode + freeform native on A17. HOME is Launcher3 (`com.android.launcher3/.uioverrides.QuickstepLauncher`) with the AOPC UI dock over it — SmartDock left the image on 2026-10-11. Enabled by default (`persist.aopc_ui.enabled=1`). QEMU `virgl` harness + ThinkPad/HP hardware gates.

## Capabilities and Constraints

- Carries: taskbar (start/search/running rail/tray/clock), start menu, action center (QS mirror + notification feed), calendar/clock, overview toggle. M3 Expressive tokens, dynamic color on API 31+.
- Deliberately NOT ported: recents expo snapshots (HP hang via `config_disableTaskSnapshots`), Launcher3 fork, framework WM patches, Settings app. Peek caption off (`persist.boringdroid.n=false`).
- Constraints: sharedUid `android.uid.systemui`, platform cert, priv-app allowlist. Touch targets 48×48dp. No fixed-width text containers (German +30%, font-scale 1.3, RTL).

## Brand Commitments

Boringdroid M3 Expressive world (seed #6750A4). Evolve slightly — polish tokens/spacing/motion, never replace the identity. Internal boringdroid identifiers kept in v1 for reviewable diff.

## Evidence on Hand

Sources: `aopc-ui/` at repo root, staged by `tools/stage-aopcui.sh`. Spec: `docs/17-aopc-ui.md`. Upstream: boringdroid-14.0.0 (A14, no A15+ branches).

## Product Principles

1. Stock SystemUI keeps running no matter what the plugin does.
2. Fidelity to boringdroid behavior over novel visuals.
3. Every surface works empty, overflowing, offline, and translated.
4. No framework forks — prove the gap before patching.
5. Disabled until hardware proof; handover is a separate decision.

## Accessibility & Inclusion

Keyboard-only operation (HW keyboard assumed), system Back/predictive-back honored, TalkBack labels on every control, font-scale 1.3 without clipping, RTL mirroring, dark theme first-class.
