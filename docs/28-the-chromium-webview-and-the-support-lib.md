# Chromium WebView and the support library

The Chromium support library is already present and working in AOPC. It is the WebView provider's own `org/chromium/support_lib_boundary/*` classes, carried in the provider's dex. Nothing needs to be fetched or added, and the stack was measured live.

## What is in the tree

`external/chromium-webview` is Google's project (its `METADATA` says *WebView AOSP Prebuilt*) and carries a WebView APK per architecture:

```
android_17/external/chromium-webview/
  133.0.6943.137/  134.0.6998.135/  140.0.7339.4/  144.0.7559.21/
  145.0.7632.218/  145.0.7632.159/  145.0.7632.120/  145.0.7632.45/  ...
  145.0.7632.218/x86_64/webview.apk        333 933 082 B
  145.0.7632.218/arm64/webview.apk        226 433 697 B
```

The ARM-translation half is not in that tree. It is the WebView glue a translated app loads:

    /system/lib64/arm64/libwebviewchromium_plat_support.so   (52 160 B)

It carries AOPC's one-instruction patch: the `svc #0x100f` JNI marker at vaddr `0x4b3c` is nopped. This fixed Candy Crush's `WebView.evaluateJavascript on a null object reference` and the `Bad JNI version returned from JNI_OnLoad` behind it ([docs/log.md](log.md), 2026-10-25). Do not re-import that blob unpatched (also noted in [15 -- the roadmap](15-roadmap.md)).

## What is on the system

```
dumpsys webviewupdate
  Current WebView package (name, version): (com.android.webview, 145.0.7632.218)
  Preferred WebView package (name, version): (com.android.webview, 145.0.7632.218)
  Valid package com.android.webview (versionName 145.0.7632.218, versionCode 763221807,
    targetSdkVersion 36) is installed/enabled for all users
pm path com.android.webview
  package:/system/product/app/webview/webview.apk
```

The APK's `classes.dex` carries the support library: twenty-five boundary interfaces, including:

```
org/chromium/support_lib_boundary/WebViewProviderBoundaryInterface
org/chromium/support_lib_boundary/WebViewClientBoundaryInterface
org/chromium/support_lib_boundary/ProcessGlobalConfigConstants
... (25 classes)
```

The native halves for AOPC's architecture are in the APK: `lib/x86_64/libwebviewchromium.so` (185 797 040 B) and `lib/x86/libwebviewchromium.so` (132 892 308 B).

## Live verification

```
am start -n org.chromium.webview_shell/.WebViewBrowserActivity
```

brought up the full stack with no crash in the log:

```
webview_zygote  1715
com.android.webview:webview_service
com.android.webview:sandboxed_process0:...SandboxedProcessService0:0
org.chromium.webview_shell
com.android.webview:sandboxed_process0:...SandboxedProcessService0:0
I/m.webview_shell: Initializing ProtoLog
```

The shell is AOSP's `packages/apps/Browser2` (package `org.chromium.webview_shell`, installed at `/system/product/app/Browser2/Browser2.apk`).

## Why the interfaces exist in two places

An app that uses `androidx.webkit` needs the boundary interfaces in its own APK. Fortnite's does (measured in the jadx output of the pulled `base.apk`: `org/chromium/support_lib_boundary/` is in the game's own dex). It also needs a provider that implements them, which is AOPC's `com.android.webview`.

The two copies are not the same class: they live in different class loaders. That is the purpose of a boundary interface, where calls are bridged by reflection over the interface's name and signature. The app's copy and the provider's copy are both required, and AOPC has both.

## What is not in the tree

- AOSP 17's `packages/modules/WebView`, which would hold AOSP's `support_lib` and the WebView shell, is not in this tree (`ls android_17/packages/modules` lists `WebViewBootstrap` and no `WebView`).
- `external/androidx/webkit` is not in the tree. The framework does not ship the library and does not need to; an app bundles its own copy of `androidx.webkit` and the boundary interfaces with it.

There is no integration task: the support library is in the provider's dex, it runs, and an app that uses it has what it needs.

## Not claimed

It is not claimed that every app's `androidx.webkit` version matches this provider. The provider is version 145; an app bundling an older support library expects the boundary of its own vintage. The interfaces are additive, so a newer provider is the safe direction. A mismatch shows up as `WebViewCompat` features silently missing rather than as a crash, and this was not measured.

Nothing in the tree or on the system was changed for this investigation.
