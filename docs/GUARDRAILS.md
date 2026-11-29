# Swiftfox Deep Reference Guardrails

Read this file only when modifying native JNI, Sync/R8/backup config, `ProfileStore` profiles, Gradle packaging, or `.impeccable/` / repo hygiene rules.

## Native `adblock-rust` JNI & 16 KB Page Alignment
- Crate lives in `native/adblock-jni/` (pinned by `Cargo.lock`) and builds via `scripts/build-adblock-jni.ps1` (Docker `cargo-ndk` with `-C link-arg=-Wl,-z,max-page-size=16384` for Android 15+ 16 KB page-size support).
- Whenever `native/adblock-jni/` changes, rebuild and commit updated `.so` libraries in `app/src/main/jniLibs/{arm64-v8a,x86_64}/`.
- Preserve the Kotlin fallback (`AdblockMatcher`) so JVM unit tests run cleanly without JNI.

## ProfileStore Isolation (`WebViewCompat`)
- **Always call `ProfileStore.getInstance()` on the Main thread.**
- Private tabs use `swiftfox_private_session`, never record Room history, and clear cookies/storage when the last private tab closes.
- Optional per-Space container isolation uses `space_<id>` profiles.
- Mozilla Account OAuth in `FxAAuthWebViewOverlay` uses a dedicated auth profile (`FXA_AUTH_PROFILE_NAME`).

## Room Schema Export & Explicit Migrations
- `SwiftfoxDatabase` uses `exportSchema = true` outputting to `app/schemas/`.
- For every future schema change, bump the database version, add an explicit `Migration` (never destructive upgrade fallbacks), commit the new exported schema JSON under `app/schemas/`, and extend `app/src/androidTest/.../SwiftfoxMigrationAndSmokeTest.kt`.

## Sync Isolation, Backup Exclusions & R8 Rules
- Keep local Room storage decoupled from Mozilla Sync so browsing never depends on network/FxA state.
- Keep `app/src/main/res/xml/data_extraction_rules.xml` excluding Room databases, `places.sqlite`, `tabs.sqlite`, and `app_webview` from Android cloud backup and device transfer.
- Keep `app/proguard-rules.pro` intact for `@JavascriptInterface`, `NativeAdblockBridge`, JNA, `mozilla.appservices.**`, and `mozilla.components.**`.
- Keep `libs.mozilla.concept.toolbar` in `app/build.gradle.kts` (`PlacesBookmarksStorage` and `PlacesHistoryStorage` implement its `AutocompleteProvider` supertype).

## Standalone Beta Package Identity
- `app/build.gradle.kts` auto-detects `beta` via `.git/HEAD` (including git worktrees) or `-PbetaBuild=true` so **Swiftfox Beta** installs side-by-side with **Swiftfox**:
  - **Standard (`main` / `feature/*`):** `applicationId = "app.overbay.swiftfox"`, app title `"Swiftfox"`, copied to `Swiftfox-debug.apk` (cleans stale beta APKs).
  - **Beta (`beta` / `Beta`):** `applicationId = "app.overbay.swiftfox.beta"`, version suffix `"-beta"`, overlays `app/src/beta/res/` (`app_name = "Swiftfox Beta"`), copied to `SwiftfoxBeta-debug.apk` (cleans stale standard APKs).

## Gitignore & Repo Hygiene
- Do not blanket-ignore `.impeccable/`. Commit `PRODUCT.md`, `DESIGN.md`, `.impeccable/surfaces/`, and `.impeccable/design.json`. Runtime folders (`mocks/`, `questions/`, `review/`) keep their own `.gitignore`; local overrides (`.impeccable/config.local.json`, `.impeccable/reference/`) and root `*.apk` files stay ignored.
- Commit `native/adblock-jni/Cargo.lock` and exported schemas under `app/schemas/`.
- Keep `.gitattributes` enforcing LF across source/Gradle/Rust files and CRLF for Windows `.bat`/`.cmd`/`.ps1` scripts.
