# 28 -- The Chromium WebView, and the support library

**The ask.** The owner's: see how the **chromium support lib** gets into this
port.

**The short answer: it is already in, and it works.** The support library is the
WebView provider's own `org/chromium/support_lib_boundary/*` classes, and the
port's provider carries them in its dex. There is nothing to fetch, nothing to
add, and the whole thing was measured live.

## 1. What is in the tree

`external/chromium-webview` is Google's own project -- its `METADATA` says
*WebView AOSP Prebuilt* -- and it carries a WebView APK per architecture:

```
android_17/external/chromium-webview/
  133.0.6943.137/  134.0.6998.135/  140.0.7339.4/  144.0.7559.21/
  145.0.7632.218/  145.0.7632.159/  145.0.7632.120/  145.0.7632.45/  ...
  145.0.7632.218/x86_64/webview.apk        333 933 082 B
  145.0.7632.218/arm64/webview.apk        226 433 697 B
```

The port's own **guest** half is not in that tree: it is the WebView glue a
**translated** app loads,
`/system/lib64/arm64/libwebviewchromium_plat_support.so` (52 160 B), which
carries the port's one-instruction patch -- the `svc #0x100f` JNI marker at
vaddr `0x4b3c` is nopped, which is what stopped Candy Crush's
`WebView.evaluateJavascript on a null object reference` and the
`Bad JNI version returned from JNI_OnLoad` behind it
([docs/log.md](log.md), 2026-10-25). **Do not re-import that blob unpatched**
([15 -- the roadmap](15-roadmap.md) says so in the same words).

## 2. What is on the device

```
dumpsys webviewupdate
  Current WebView package (name, version): (com.android.webview, 145.0.7632.218)
  Preferred WebView package (name, version): (com.android.webview, 145.0.7632.218)
  Valid package com.android.webview (versionName 145.0.7632.218, versionCode 763221807,
    targetSdkVersion 36) is installed/enabled for all users
pm path com.android.webview
  package:/system/product/app/webview/webview.apk
```

The APK's `classes.dex` **carries the support library** -- the boundary
interfaces, twenty-five of them:

```
org/chromium/support_lib_boundary/WebViewProviderBoundaryInterface
org/chromium/support_lib_boundary/WebViewClientBoundaryInterface
org/chromium/support_lib_boundary/ProcessGlobalConfigConstants
... (25 classes)
```

and the native halves for the port's own architecture are in it:
`lib/x86_64/libwebviewchromium.so` (185 797 040 B) and
`lib/x86/libwebviewchromium.so` (132 892 308 B).

## 3. Live, and it works

```
am start -n org.chromium.webview_shell/.WebViewBrowserActivity
```

brought up the whole stack, with no crash in the log:

```
webview_zygote  1715
com.android.webview:webview_service
com.android.webview:sandboxed_process0:...SandboxedProcessService0:0
org.chromium.webview_shell
com.android.webview:sandboxed_process0:...SandboxedProcessService0:0
I/m.webview_shell: Initializing ProtoLog
```

The shell is AOSP's own `packages/apps/Browser2` (package
`org.chromium.webview_shell`, installed at
`/system/product/app/Browser2/Browser2.apk`).

## 4. Why the interfaces are in two places

An app that uses `androidx.webkit` needs the boundary interfaces **in its own
APK** -- and Fortnite's does (measured in the jadx output of the pulled
`base.apk`: `org/chromium/support_lib_boundary/` is in the game's own dex) --
and it needs a **provider that implements them**, which is the port's
`com.android.webview`.

The two copies are not the same class: they live in different class loaders, and
that is the whole point of a *boundary* interface -- the call is bridged by
reflection over the interface's name and signature. So the app's copy and the
provider's copy are both required, and the port has both.

## 5. What is not in the tree, so nobody goes looking

* AOSP 17's `packages/modules/WebView` -- the modules that hold AOSP's
  `support_lib` and the WebView shell -- is **not** in this tree
  (`ls android_17/packages/modules` lists `WebViewBootstrap` and no
  `WebView`).
* `external/androidx/webkit` is not in the tree either: the port's framework
  does not ship the library, and does not need to -- an app bundles its own copy
  of `androidx.webkit`, and the boundary interfaces with it.

So there is no "get the support lib in" task here. It is in the provider's dex,
it is running, and an app that uses it has everything it needs.

**Not claimed:** that every app's `androidx.webkit` version matches this
provider. The provider is **145**; an app that bundles an older support library
expects the boundary of its own vintage. The interfaces are additive, so a newer
provider is the safe direction, but a mismatch shows up as
`WebViewCompat` features silently missing rather than as a crash -- and that
was not measured.

**Not changed:** nothing in the tree, nothing on the device. This page is the
measurement.
