# fcmfix Release Signing & In-App Updater Design

Date: 2026-12-26
Status: Approved (user selected Approach 1 and confirmed signing/permission trade-offs)

## Intent & Scope
1. **Dedicated release signing keystore + CI automation** for `HiwaYoshihiro/fcmfix`, replacing debug-key signing so future releases upgrade cleanly over one another and CI can sign/release `v*` tags automatically.
2. **In-app direct update flow** (`Check for updates` menu item) matching upstream `fcmfix`'s minimal overflow-menu UI, supporting EN/ZH/VI localization.

## Non-Goals / Anti-Goals
- Never commit private keys, passwords, or `keystore.properties` to git.
- Never publish to upstream `Xposed-Modules-Repo/com.kooritea.fcmfix`.
- Never silently install APKs or bypass Android's package installer or SHA-256 verification.
- Never modify the `Xposed` hook behavior or `v0.8.0` release.

## Approaches Considered
1. **Selected — Full in-app check + download + SHA-256 verify + FileProvider install**: adds `INTERNET`, `REQUEST_INSTALL_PACKAGES`, and `FileProvider`; downloads directly to `cacheDir/updates/`, verifies redirect hosts (`https://` + GitHub allowlist) and SHA-256 digest when provided by GitHub API, and opens Android's installer (with fallback button to open GitHub Releases).
2. **Check in app + browser download**: fewer permissions (`INTERNET` only) but forces leaving the app to download/open the APK.
3. **Link-only menu item**: zero new permissions, no in-app checking or downloading.

## Decisions
- **Keystore location**: `%USERPROFILE%\.android\fcmfix-release.jks` (PKCS12, RSA 4096, alias `fcmfix-release`, validity 10,000 days) + local backup properties at `%USERPROFILE%\.android\fcmfix-keystore.properties`.
- **GitHub Actions secrets**: `SIGNINGKEYBASE64`, `ALIAS`, `KEYSTOREPASSWORD`, `KEYPASSWORD`.
- **Gradle signing**: optional `signingConfigs.release` reading env vars (`FCMFIX_KEYSTORE_PATH`, `FCMFIX_KEYSTORE_PASSWORD`, `FCMFIX_KEY_ALIAS`, `FCMFIX_KEY_PASSWORD`) or root `keystore.properties`; falls back cleanly to unsigned release builds when absent (fork PRs/contributors).
- **CI workflow**: runs `testDebugUnitTest assembleDebug assembleRelease` on `master` push/PR and `v*` tags; signs when secrets exist; publishes a GitHub Release automatically on `v*` tag push using `${{ github.token }}` (`contents: write` scoped to the release job).
- **Updater architecture**:
  - `com.kooritea.fcmfix.util.UpdateLogic`: pure JVM logic (semver/tag comparison, SHA-256 digest normalization/verification, strict HTTPS GitHub URL allowlist, safe APK filename check, best APK asset selection, byte formatting), covered by unit tests.
  - `com.kooritea.fcmfix.UpdateChecker`: background `HttpURLConnection` client with manual redirect validation, cancelable progress dialog, SHA-256 verification, unknown-sources permission check with `onResume` continuation, `FileProvider` install intent, and safe lifecycle cleanup.
  - `MainActivity`: 6th overflow menu item `Check for updates` (EN/ZH/VI).
- **Version**: bump `versionCode` `54 -> 55`, `versionName` `"0.8.0" -> "0.8.1"`.
- **Migration note**: switching from debug keystore to the new release keystore requires a one-time uninstall/reinstall on existing devices (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`).
