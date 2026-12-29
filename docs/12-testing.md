# Testing with the QEMU harness

`./build.sh test` (`tools/test-vm.sh`, `TIMEOUT=600`) boots the image in QEMU
and asserts that the launcher resumes and that `pc_ksu *: driver present`
appears in logcat. The tag is padded in threadtime format, so an exact
`pc_ksu:` match fails.

## Taskbar UI test

`tools/test-aopc-ui.sh [serial]` drives a running AOPC system over adb and
checks the taskbar: the buttons are on screen, back and home move focus
correctly, the app drawer opens and closes, recents opens and home leaves it,
the bell opens the Action Center, and the sound button opens the volume panel.

The script finds buttons by their Compose test tag, which the panel publishes as
a resource id, so it needs `uiautomator dump --windows`. A plain `dump` only
sees the focused window, and the taskbar is an overlay that never holds focus.
The Action Center and volume panel are checked by the presence of their node or
window rather than by focus, because those panels deliberately do not take
focus.

## Channels

The test VM uses virtio-console, not a 16550 UART:

- logcat goes to `hvc0` and kmsg to `hvc1`. Runtime files are in `out/disk/`
  (`logcat.txt`, `kmsg.txt`, `screencap.raw`, `qmp.sock`), and per-run files are
  in `out/test/<timestamp>/`. A UART at loglevel 7 starves the guest and trips
  the watchdog.
- QMP `screendump` is always black on a GL scanout. Use the init `screencap.raw`
  or VNC to see the UI. On a Wayland desktop, GTK needs `GDK_BACKEND=x11`.
- `GPU=virgl` was verified with a rendered launcher; `simple` and `plain` have
  not been tested since the fix. `DISPLAY_MODE=auto|gtk|vnc|none` is supported.
  `ADB_PORT=5555` is the PC port forward; the guest port is
  `persist.adb.tcp.port` (33445 in captures).

## Known issues

- A running VM holds `ADB_PORT`. A second VM fails and names the PID; find it
  with `ps` and stop it with `kill <pid>`, never `pkill -f`.
- Expected QEMU-only warnings: drm framebuffer counts (virtio-gpu exposes only
  ARGB/XRGB while SwiftShader renders ABGR) and no screenshot with `--window`.
- GMS SetupWizard can cover a fresh image's first boot and cause the launcher
  check to fail. Rerun the test or dismiss it over adb.
