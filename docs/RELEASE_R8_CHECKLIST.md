# Release R8 hardening checklist

**Current state:** release minification is intentionally disabled in `app/build.gradle.kts` (`isMinifyEnabled = false`). This is a deliberate safety gate, not a claim that an R8-minified APK has been validated. The debug CI APK is not affected.

Before enabling R8, complete and record all of the following:

- [ ] Add and review `app/proguard-rules.pro`; wire it through `proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")`.
- [ ] Keep Android-instantiated entry points and components: `MainActivity` and `ExportService`; verify manifest component names after shrinking.
- [ ] Keep enum names/values used by persisted preferences, serialization, reflection, or JNI: `ThemeMode`, `VideoFormatMode`, and `ExportResolution`. Confirm persistence remains backward-compatible.
- [ ] Keep `ExportService` and its notification/action callbacks, receivers, and any framework-instantiated classes.
- [ ] Audit every JNI/native callback and GL/codec callback reachable through reflection or method-name lookup; add narrowly scoped keep rules rather than package-wide keeps.
- [ ] Preserve source/line metadata needed for crash diagnosis where appropriate (`SourceFile`, `LineNumberTable`).
- [ ] Build `assembleRelease` with minification enabled and run `lintRelease`.
- [ ] Install and exercise the minified APK on a physical device: cold start, media import, preview, export, cancellation, notification actions, process recreation, and saved-state restoration.
- [ ] Verify all enum-backed settings survive upgrade/downgrade and that no callback is stripped.
- [ ] Compare release output behavior with the debug build; retain mapping files securely for each release.

Do not enable R8 solely because `assembleDebug` or `testDebugUnitTest` passes. Those tasks do not exercise release shrinking. No blanket `-keep class com.nova.html2mp4.** { *; }` rule is recommended because it would conceal missing narrow rules and eliminate much of R8's value.

The app must remain offline: this checklist does not authorize network permissions, WebView, MediaProjection, or capture APIs.
