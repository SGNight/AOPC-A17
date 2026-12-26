# 12 — Testing (QEMU harness)

`./build.sh test` (`tools/test-vm.sh`, `TIMEOUT=600`) boots the image in QEMU
and asserts, incl. launcher resumed and `pc_ksu *: driver present` in logcat
(the tag is padded in threadtime format — an exact `pc_ksu:` match misses).

## The taskbar UI test (real device, no build)

`tools/test-aopc-ui.sh [serial]` drives the running device over adb and asserts
on the taskbar: the buttons are on screen, back and home move the focus where
they should, the app drawer opens and closes, recents opens and home leaves it,
the bell opens the Action Center, and the sound button opens the volume panel.

It finds the buttons by their Compose test tag, which the panel publishes as a
resource id — so `uiautomator dump --windows` is needed (a plain `dump` only
sees the focused window, and the taskbar is an overlay that never holds the
focus). The Action Center and the volume panel are checked by the presence of
their node or window, not by the focus: the panels deliberately do not take it.

## Channels (all virtio-console, NOT 16550 UART)

- logcat on `hvc0`, kmsg on `hvc1`; runtime in `out/disk/` (`logcat.txt`,
  `kmsg.txt`, `screencap.raw`, `qmp.sock`); per-run artefacts in
  `out/test/<timestamp>/`. A UART at loglevel 7 starves the guest and trips
  the watchdog.
- **QMP `screendump` is always black** on a GL scanout; `screencap.raw` (init)
  and VNC are the real UI. Wayland host: GTK needs `GDK_BACKEND=x11`.
- `GPU=virgl` verified with rendered launcher; `simple`/`plain` untested
  post-fix. `DISPLAY_MODE=auto|gtk|vnc|none`, `ADB_PORT=5555` host-forward
  (guest port is `persist.adb.tcp.port`, 33445 in captures).

## Gotchas

- A running VM holds `ADB_PORT`; a second VM fails naming the PID — `ps` +
  `kill <pid>`, never `pkill -f`.
- Expected QEMU-only WARNs: drm framebuffer counts (virtio-gpu exposes only
  ARGB/XRGB while SwiftShader renders ABGR), no screenshot with `--window`.
- GMS SetupWizard can overlay first boot and trip the launcher check on a
  fresh image — rerun or dismiss via adb.
