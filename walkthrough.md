# Universal Automation Browser (UAB) — Milestone 14 & 15 Audit and Release Readiness Walkthrough

# Security Summary

Milestones 14 and 15 completed cross-module integration, security boundary hardening, instrumentation validation authoring, and R8/release readiness verification across all 14 Gradle modules (`:core`, `:storage`, `:profiles`, `:inspector`, `:recorder`, `:extraction`, `:conditions`, `:diagnostics`, `:scripting`, `:workflow`, `:visual`, `:automation`, `:browser`, `:app`).

Key security and isolation invariants verified and hardened:

1. **Multi-Profile Isolation & Download Redirect Cookie Boundary**
   - Hardened `HttpUrlConnectionDownloadTransport.openStream` (`:browser`) to check `isSameOrigin` (`scheme`, lowercase `host`, and effective port) before forwarding `Cookie` headers across HTTP `300..399` redirects, preventing cross-origin redirect cookie leakage while preserving authenticated same-origin downloads.
   - Updated `ProfileStoreAdapter` and `AndroidXWebKitProfileStoreAdapter` with profile-scoped `getCookieHeader(profileKey, url)` and `clearGeolocationForOrigin(profileKey, origin)` using Chromium's per-profile `Profile.getCookieManager()` and `Profile.getGeolocationPermissions()` on `MULTI_PROFILE`-capable devices.
   - Enforced live settings synchronization in `UabAppContainer` so `BrowserDownloadCoordinator` reads the active `httpsOnly` flag dynamically.
   - Filtered pending upload choosers, download prompts, permission prompts, and JavaScript dialogs in `BrowserNativeDialogsOverlay` against the active profile identifier (`activeProfile?.id`), and cancelled outgoing prompts synchronously across `switchToProfile`, `closeTab`, `goHome`, and profile deletion.

2. **WebView Lifecycle, Subframe Navigation & Local Backup Protection**
   - Hardened `UabWebViewManager` (`:browser`) so `httpsOnly` upgrades in `shouldOverrideUrlLoading` execute only when `request.isForMainFrame` is true, blocking insecure subframe requests without letting subframes hijack the top-level frame.
   - Guarded `WebViewClient` and `WebChromeClient` callbacks (`shouldOverrideUrlLoading`, `onPageStarted`, `doUpdateVisitedHistory`, `onPageFinished`, `onReceivedError`, `onRenderProcessGone`, `onProgressChanged`, `onReceivedTitle`) with `entry.destroyed.get()`, and reset `webView.webViewClient = WebViewClient()` inside `destroyTab` prior to `webView.destroy()`.
   - Verified `AndroidManifest.xml` (`android:allowBackup="false"`), `backup_rules.xml`, `data_extraction_rules.xml`, zero `@JavascriptInterface` usages, zero `android.util.Log` calls, and complete release R8/ProGuard rules in `app/proguard-rules.pro` (`SourceFile`/`LineNumberTable`, `kotlinx.serialization`, `Room`, `androidx.webkit`, `ML Kit`, and stripping `Log.v/d/i`).

3. **Automation, Scripting, OCR & File Safety Boundaries**
   - Verified `AutomationSafetyGuard` enforces confirmation for consequential actions and halts execution on login, password, OTP, payment, checkout, and verification/anti-bot states.
   - Verified `UabScriptSecurityGuard` and `UabScriptInterpreter` enforce instruction, loop, output-count, and execution-time quotas with no reflection, regex DoS, arbitrary code evaluation, filesystem, network, or WebView API access.
   - Verified `VisualTargetResolver` and `VisualStalenessGuard` reject stale OCR snapshots across page navigations, scroll offsets, viewport dimensions, and device density mismatches, blocking CAPTCHA verification labels.
   - Verified `BrowserFileSecurityPolicy` restricts uploads to validated SAF `content://` URIs, sanitizes filenames/URLs, and hard-blocks `.apk`/dynamic-code binaries.

## PoC Verification

- **Cross-Origin Download Redirect Cookie Isolation**: Verified with dual loopback HTTP `ServerSocket` origins (`127.0.0.1:portA` -> `302` -> `127.0.0.1:portB`) that `HttpUrlConnectionDownloadTransport` attaches `Cookie` on hop 1 (`portA`) and omits `Cookie` on hop 2 (`portB`) (`Milestone15PerformanceAndSecurityTest`, `Milestone15ValidationInstrumentedTest`).
- **Subframe HTTPS-Only Main Frame Protection & Destroyed Callback Guard**: Verified under Robolectric that an `http://` subframe `WebResourceRequest` (`isForMainFrame = false`) returns `true` (blocked) without altering `WebView.lastLoadedUrl`, and post-destroy `onPageFinished` callbacks do not propagate (`Milestone15PerformanceAndSecurityTest`).
- **Chained Schema & Foreign-Key Integrity (`v1 -> v10`)**: Seeded a legacy SQLite schema at version 1 with multi-profile tabs, bookmarks, and history, executed all sequential Room migrations (`MIGRATION_1_2` through `MIGRATION_9_10`), asserted `PRAGMA foreign_key_check` returned zero violations, and confirmed transactional profile deletion purged owned rows without disturbing other profiles (`UabDatabaseMigrationTest`, `Milestone15ValidationInstrumentedTest`).
- **Profile-Scoped Download & Lifecycle Cancellation**: Verified `BrowserDownloadCoordinator` supplies the exact owning `profileId` for cookies and `BrowserFileUploadCoordinator`/`BrowserPermissionCoordinator`/`BrowserDialogCoordinator` complete pending callbacks once (`null` / `deny` / `cancel`) across profile switch, tab close, and `goHome` (`Milestone14SystemAuditTest`, `Milestone15ValidationInstrumentedTest`).

## Milestone 15.1 Release & Instrumentation Hardening

- **Controlled R8 & Resource Shrinking**: Enabled `isMinifyEnabled = true` and `isShrinkResources = true` in `app/build.gradle.kts` `buildTypes.release` (leaving `signingConfigs` intact via `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD`) and extended `app/proguard-rules.pro` to preserve `com.example.**$$serializer` / `Companion` routes (`UabRoute.*`) alongside `com.uab.**` serializers, Room entities/DAOs/databases, `androidx.webkit.**`, and bundled ML Kit text recognition classes.
- **Release Pipeline & Signing Verification**: `:app:lintVitalRelease`, `:app:minifyReleaseWithR8`, `:app:optimizeReleaseResources`, and `:app:packageReleaseBundle` (producing R8 `classes.dex`, `mapping.txt`, and `intermediary-bundle.aab`) all succeeded with zero lint or R8 errors; final `:app:packageRelease` and `:app:signReleaseBundle` stop cleanly when the external release keystore is absent.
- **Instrumentation Readiness**: `:app:assembleDebugAndroidTest` builds `app-debug-androidTest.apk` with `androidx.test.runner.AndroidJUnitRunner`, `targetPackage = com.aistudio.uab.tujqag`, and all 5 compiled instrumentation test classes (`16` `@Test` methods); `:app:connectedDebugAndroidTest --dry-run` confirms full task wiring pending physical device/emulator attachment.

## Milestone 15.2 External CI, Size Audit & Release Validation

- **CI Pipeline & External Signing (`.github/workflows/android-release-ci.yml`)**: Automates 14-module `testDebugUnitTest`, debug & androidTest APK builds, R8/lint/pre-bundle verification, conditional release APK/AAB signing using `KEYSTORE_BASE64`, `STORE_PASSWORD`, and `KEY_PASSWORD` secrets cleanly wiped after build, API 35 emulator instrumentation execution (`connectedDebugAndroidTest`), and signed release smoke testing (`scripts/ci_release_smoke_test.sh`).
- **APK/AAB Size Audit**: Verified `intermediary-bundle.aab` (`122.23 MB`) consists primarily of `BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map` (`74.31 MB`, stripped by Google Play) and 4-ABI native `libmlkit_google_ocr_pipeline.so` (`39.19 MB` total; `10.57 MB` for `arm64-v8a`), while R8 shrinks DEX from 17 debug DEX files (`64 MB` debug APK) to a single `5.86 MB` `classes.dex` (`~19.22 MB` estimated single-ABI `arm64-v8a` device download with `bundle.abi.enableSplit = true`, `DebugProbesKt.bin` and `META-INF/*.version` excluded, and bundled ML Kit OCR intact).


