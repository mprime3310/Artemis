# Legacy Xposed support (MochiCloner and similar loaders)

Loaders that only understand the classic `de.robv.android.xposed` API (MochiCloner, VirtualXposed, EdXposed, ...)
cannot list or run a libxposed-API module. This build adds a second, self-contained entry point.

* `assets/xposed_init` and the `xposedmodule` / `xposeddescription` / `xposedminversion` manifest entries make the
  module show up in the loader's module list. Entry class: `shim.legacy.LegacyEntry`.
* `shim/legacy` holds the classic-API Camera1/Camera2 hooks. `shim/xposed` and friends are the hook-side renderer
  (copied under the `shim` package so the legacy path does not depend on libxposed).
* There is no RemotePreferences/RemoteFile in legacy loaders, so the hooked app pulls the live framing state and the
  active image/MP4 from `shim.legacy.LegacyBridgeProvider` (authority `com.artemis.vcam.legacy`), polled a few times
  per second while a camera is in use.
* `xposed-stubs` is a compile-only copy of the classic API signatures; the real classes come from the loader.
* The libxposed entry point (`xposed/VirtualCameraModule`) is unchanged, so LSPosed/Vector keep working.

## Picture stretch

The floating overlay's framing section has **H −/+** and **W −/+** buttons (and Reset). They scale only the picture
inside the frame (height / width), not the canvas or the in-app preview. Values persist and are applied live to
the hooked app. The section title shows whether the hooked app is currently syncing ("Firefox: live").

Not supported in legacy mode: live USB streaming.
