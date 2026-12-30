---
description: Generate a clean, complete Markdown bundle (gallery_app_source_bundle.md) of the Gallery Android codebase to sync with Gemini Notebook.
---

# Sync Gallery Source Bundle for Gemini Notebook

Collect all relevant Kotlin source files, Gradle build scripts, manifests, ProGuard rules, and config files across all 9 modules (`:app`, `:core:core-domain`, `:core:core-data`, `:core:core-ui`, `:core:core-security`, `:feature:feature-gallery`, `:feature:feature-viewer`, `:feature:feature-vault`, `:feature:feature-editor`) into a single, untruncated UTF-8 Markdown file (`gallery_app_source_bundle.md`) in the project root, overwriting any previous bundle.

## STRICT EXCLUSIONS (NEVER INCLUDE)
Do NOT read or include any of the following in the bundle:
- **Signing & secrets:** `keystore.properties`, `*.jks`, `*.keystore`, `README_CREDENTIALS.txt`, `release-key-credentials.txt`, `local.properties`, `.env`, `*.env`, `client_secrets*`, `credentials.json`, `google-services.json`, `auth_state.json`, `tokens/`, `*.token`
- **VCS, IDE & dependencies:** `.git/`, `.gradle/`, `.kotlin/`, `.idea/`, `.vscode/`, `node_modules/`, `gradle/wrapper/`, `.cxx/`, `.externalNativeBuild/`, `captures/`
- **Build artifacts & binaries:** `build/`, `bin/`, `gen/`, `out/`, `dist/`, `release/`, `*.apk`, `*.aab`, `*.aar`, `*.ap_`, `*.dex`, `*.class`, `*.msi`, `*.exe`, `*.jar`, `*.png`, `*.jpg`, `*.ico`
- **Local caches & bundles:** `cache/`, `*cache*.json`, `gallery_app_source_bundle.md`, `project_source_bundle.md`

## EXECUTION STEPS (RUN IN POWERSHELL FROM PROJECT ROOT)
1. **Locate Files Across All Modules:**
   Recursively scan the project root (sorted deterministically by relative POSIX path) for:
   - All Kotlin source files (`*.kt`)
   - All Gradle Kotlin scripts (`*.kts`)
   - Version catalog (`gradle/libs.versions.toml`)
   - Gradle properties (`gradle.properties`)
   - ProGuard / R8 rules (`*.pro`)
   - Android manifests (`AndroidManifest.xml`)
   - Resource XML configs under `app/src/main/res/xml/*.xml` (e.g., `file_paths.xml`)
   - Optional root docs if present (`README.md`, `AGENTS.md`)

2. **Generate `gallery_app_source_bundle.md` (UTF-8):**
   - If `export_bundle.ps1` exists in the project root, inspect it first; reuse it only if it honors all inclusions and strict exclusions above (and does not omit `:core:*`, `:feature:*`, `.pro`, or `res/xml/*.xml`). Otherwise, run a PowerShell script directly in the terminal (without leaving temporary helper scripts behind) to generate `gallery_app_source_bundle.md`.
   - Include:
     - Header `# Gallery App Android Source Code Bundle` with the generation timestamp, latest Git commit hash (`git rev-parse --short HEAD`, checking standard Windows Git paths if `git` is not on `PATH`), and total bundled file count.
     - A clean directory tree of included files and a `## File Index` listing every included relative file path.
     - For each file, `---`, `## File: <relative_path>`, and the **complete, untruncated** contents wrapped in a matching Markdown code fence (`kotlin`, `xml`, `toml`, `properties`, `proguard`, or `markdown`).

3. **Verify Output & Report:**
   - Confirm `gallery_app_source_bundle.md` exists, is non-empty, and includes core implementations (e.g., `MainActivity.kt`, `GalleryNavGraph.kt`, `GalleryDatabase.kt`, `GalleryScreen.kt`, `MediaViewerScreen.kt`, `VaultScreen.kt`, `EditorScreen.kt`, `SettingsScreen.kt` where present).
   - Confirm the file index contains zero excluded signing/secret files (`keystore.properties`, `*.jks`, `README_CREDENTIALS.txt`, `release-key-credentials.txt`, `local.properties`) and scan the bundle for leaked secrets (`GOCSPX-`, `-----BEGIN .*PRIVATE KEY`, quoted hardcoded `storePassword=`/`keyPassword=`, or `org.gradle.java.home=C:/Users`). If any leak is detected, stop immediately and alert the user without printing the secret value.
   - Print the total bundled file count and final file size (in KB/MB), and remind the user to upload/refresh `gallery_app_source_bundle.md` in their **Gallery** Gemini Notebook.
