# AGENTS.md — Swiftfox Android Browser

Applies to `C:\Docker\Swiftfox` (`https://github.com/Waspo98/swiftfox`) and overrides `C:\Docker\AGENTS.md` for Swiftfox Android work.

## Identity & Context
- **App / Package:** `Swiftfox` (`app.overbay.swiftfox`) | Beta: `Swiftfox Beta` (`app.overbay.swiftfox.beta`)
- **Source Root / SDK:** `app/src/main/java/app/overbay/swiftfox/` | `minSdk 31`, `targetSdk 35`, `compileSdk 36`
- **Stack:** Kotlin, Jetpack Compose (M3), Android `WebView` (`androidx.webkit`), WindowManager, Room (KSP), DataStore, WorkManager, OkHttp, `adblock-rust` (JNI), Mozilla Android Components (FxA/Sync), CameraX + ZXing.
- **Docs (read on demand):** `README.md`, `PRODUCT.md`, `DESIGN.md`, `docs/PLAN.md`, `docs/GUARDRAILS.md` (JNI, R8, Sync/Backup, ProfileStore, Beta packaging, `.impeccable/` hygiene).

## Core Guardrails
1. **WebView Fold/Unfold Survival:** Keep `MainActivity` `android:configChanges` so folding/unfolding never destroys live `WebView`s; keep Compose state saveable via ViewModels/`rememberSaveable`.
2. **Engine & JS Boundary:** Keep raw `WebView` internals and JS injection inside `engine/` and `app/src/main/assets/js/`. Keep `WebViewCompat.addWebMessageListener` main-frame gated; Compose UI interacts via reactive state and commands.
3. **Background Media:** Preserve `SwiftfoxWebView.onWindowVisibilityChanged` (`backgroundMediaEnabled`) and `BackgroundMediaService` foreground `MediaSession`.
4. **Profile Isolation:** Always call `ProfileStore.getInstance()` on the **Main thread**. Keep private, per-Space, and FxA OAuth profiles isolated; private tabs never record history.
5. **Posture Smart Reload:** Only reload on fold/unfold when a tab's *resolved* `MOBILE`/`DESKTOP` mode actually changes.
6. **Large Files & Modularity (Token Hygiene):** `BrowserViewModel.kt` (~7k lines), `BrowserScreen.kt` (~2.9k lines), and `SettingsSubPages.kt` (~1.6k lines) are large. **Never read them top-to-bottom**—grep for symbols/line numbers first and read targeted 50–150 line ranges. Extract new feature logic into focused state holders/controllers under `features/` or `ui/`.
7. **Edge-to-Edge & 120Hz UI:** Keep `enableEdgeToEdge()`, `adjustResize`, `48x48dp` targets (`>=8dp` spacing), `sp` typography, M3 Day/Dark/AMOLED + 4 accents, reduced-motion guards, and zero allocations in hot Compose draw/scroll paths.
8. **Deep Guardrails:** Read `docs/GUARDRAILS.md` before modifying `native/adblock-jni/`, `proguard-rules.pro`, `data_extraction_rules.xml`, Mozilla Sync/storage, Beta packaging, or `.impeccable/`.

## Build, Verification & Safety
- **Quiet Gradle Iteration:** Use `--console=plain -q` to keep tool output compact:
  - Compile: `.\gradlew.bat :app:compileDebugKotlin --console=plain -q`
  - Targeted test: `.\gradlew.bat :app:testDebugUnitTest --tests "*.TargetTest" --console=plain -q`
  - Lint / R8 (no keystore needed): `:app:lintDebug`, `:app:minifyReleaseWithR8`
- **ABI:** Debug builds default to `arm64-v8a` only. Pass `-PincludeX86=true` (or `-IncludeX86` to `scripts/build-apk.ps1`) for `x86_64` emulators.
- **Safety:** Do not launch emulators unless requested. Never run destructive git commands (`reset --hard`, `clean -fd`, `restore .`, `checkout -- .`, `push --force`) without explicit instruction.

## Git Workflow & Automatic APK Delivery
- **Branch Check (Edits Only):** Before modifying files (skip on pure Q&A), run `git branch --show-current` and confirm only if not on `beta`. Develop on `beta`; promote via `/promote`; release via `/release`.
- **Standalone Beta:** `beta` auto-builds `app.overbay.swiftfox.beta` (`SwiftfoxBeta-debug.apk`); `main`/`feature/*` builds `app.overbay.swiftfox` (`Swiftfox-debug.apk`).
- **AUTOMATIC APK BUILD & DELIVERY (Final Turn of Every User-Facing `:app` Change):**
  - Unless told otherwise, after any task making **user-testable `:app` code, resource, or packaging changes**, run `cmd /c scripts\build-apk.cmd` to test, build (`arm64-v8a`), and upload to GitHub Releases. (Skip upload for docs/CI/test-only tasks unless asked.)
  - Include the direct download link in your **final** completion response only (never in intermediate waiting turns):
    - **Beta:** `📥 **[Download SwiftfoxBeta-debug.apk](https://github.com/Waspo98/swiftfox/releases/download/beta-latest/SwiftfoxBeta-debug.apk)**`
    - **Main/Other:** `📥 **[Download Swiftfox-debug.apk](https://github.com/Waspo98/swiftfox/releases/download/debug-latest/Swiftfox-debug.apk)**`
