---
description: Audit secrets, bump version, build & verify signed release APK, push to GitHub main, and publish a new GitHub Release with all latest changes.
---

# Update GitHub & Publish Signed Release (Gallery)

Whenever `/update-github` is run, safely audit the workspace, include all uncommitted edits **and** any commits pushed to `main` after the latest release tag, bump `versionCode` / `versionName`, build and verify the signed APK with the existing keystore, push to `https://github.com/saha-cmd/Gallery.git` (`main`), and publish a new **Latest** GitHub Release with `Gallery-v<version>-signed.apk` attached so the in-app updater detects it automatically.

## STRICT SECURITY GUARDRAILS
Do not stage, commit, push, or print secrets from any of the following:
- **Signing & secrets:** `keystore.properties`, `*.jks`, `*.keystore`, `README_CREDENTIALS.txt`, `release-key-credentials.txt`, `local.properties`, `.env`, `*.env`, `client_secrets.json`, `*client_secret*.json`, `credentials.json`, `google-services.json`, `auth_state.json`, `tokens/`, `*.token`
- **Local caches & bundles:** `cache/`, `*cache*.json`, `gallery_app_source_bundle.md`, `project_source_bundle.md`
- **Build outputs & binaries:** `build/`, `.gradle/`, `.kotlin/`, `.cxx/`, `.externalNativeBuild/`, `captures/`, `node_modules/`, `out/`, `dist/`, `release/`, `.idea/`, `.vscode/`, `*.apk`, `*.aab`, `*.aar`, `*.msi`, `*.exe`
- **Keep tracked:** `gradle.properties` (for `android.enableR8.fullMode=true`) and placeholder-only `keystore.properties.template`.
- **Keystore safety:** Reuse `../gallery-keystore/gallery_release.jks` (`keyAlias=key0`) via `keystore.properties`. Do NOT delete, overwrite, or regenerate the keystore.

## EXECUTION STEPS (RUN IN POWERSHELL FROM PROJECT ROOT)

### 1. Ensure `git` Is Available & Verify Author Identity
```powershell
if (-not (Get-Command git -ErrorAction SilentlyContinue)) {
  $gitDir = @(
    "$env:ProgramFiles\Git\cmd",
    "${env:ProgramFiles(x86)}\Git\cmd",
    "$env:LocalAppData\Programs\Git\cmd"
  ) | Where-Object { Test-Path "$_\git.exe" } | Select-Object -First 1
  if (-not $gitDir) {
    Write-Error "Git is not installed. Run: winget install --id Git.Git -e --source winget"
    exit 1
  }
  $env:Path += ";$gitDir"
}
git config user.name "saha-cmd"
git config user.email "saha-cmd@users.noreply.github.com"
```

### 2. Check for Uncommitted Changes OR Unreleased Commits
Fetch tags/remote state (`git fetch --tags origin main`), find the latest release tag (`$latestTag = git tag --sort=-v:refname | Select-Object -First 1`), and inspect:
- Pending workspace changes (`git status --porcelain`)
- Commits since `$latestTag` (`git log "$latestTag..HEAD" --oneline` when `$latestTag` exists)

**Decision gate:**
- If there are **no** uncommitted changes AND **zero** commits ahead of `$latestTag`, report `"Already released at $latestTag — no new changes to ship."` and stop without creating a duplicate empty release.
- Otherwise, continue with every step below (so even if changes were already pushed to `main` after `$latestTag`, a new version is still built and released).

### 3. Verify Existing Keystore & Read Current Version
1. Confirm `keystore.properties` and `../gallery-keystore/gallery_release.jks` (`keyAlias=key0`) exist on disk without printing any password values. Stop immediately if either is missing.
2. Read current `versionCode` and `versionName` from `app/build.gradle.kts` (`defaultConfig`).
3. Collect all change descriptions from `git log "$latestTag..HEAD" --oneline` plus `git diff` / `git diff --cached --stat` (if uncommitted changes exist).
4. Compute the next version:
   - `newVersionCode = currentVersionCode + 1`
   - `newVersionName`: use semantic versioning based on the changes since `$latestTag` (bump **minor** and reset patch to `0`—e.g. `1.9.0` → `1.10.0`—if any `feat` or new feature exists; otherwise bump **patch**—e.g. `1.9.0` → `1.9.1`). If the latest tag is already `>=` computed version, bump relative to the highest tag number.
5. Update **only** `versionCode` and `versionName` in `app/build.gradle.kts`. Keep `applicationId = "com.gallery.app"`, `minSdk = 26`, `targetSdk = 35`, `isMinifyEnabled = true`, `isShrinkResources = true`, and `signingConfigs` unchanged so phones can update in-place without losing Secure Vault or Room data.

### 4. Build & Verify Signed Release APK (Before Pushing)
1. Run `.\gradlew.bat assembleRelease` and confirm exit code `0` with zero compilation or R8 errors. (If the build fails, revert the `app/build.gradle.kts` bump or fix the issue first—do NOT push or tag a broken build.)
2. Confirm `app/build/outputs/apk/release/app-release.apk` (signed, not `-unsigned.apk`) exists.
3. Verify its cryptographic signature:
   - Prefer Android SDK `apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk` (checking `$env:ANDROID_HOME\build-tools`, `$env:LOCALAPPDATA\Android\Sdk\build-tools`, or `PATH`).
   - Fallback to `jarsigner -verify -verbose -certs app/build/outputs/apk/release/app-release.apk` confirming `jar verified` with alias `key0`.
4. Copy the verified APK to `app/build/outputs/apk/release/Gallery-v<newVersionName>-signed.apk` and record its exact file size in MB (rounded to 2 decimals).

### 5. Security `.gitignore` Audit, Untrack & Stage
1. Confirm root `.gitignore` covers all signing, secret, local path, cache, bundle, and build output patterns above (without adding `gradle.properties` or `keystore.properties.template`).
2. Untrack any accidentally cached sensitive files (keeps local files intact):
   ```powershell
   git rm --cached -rf --ignore-unmatch cache/ tokens/ build/ .gradle/ .kotlin/ .cxx/ .externalNativeBuild/ captures/ release/ out/ dist/ node_modules/ .idea/ .vscode/ 2>$null
   git rm --cached -f --ignore-unmatch .env client_secrets.json credentials.json google-services.json auth_state.json keystore.properties local.properties README_CREDENTIALS.txt release-key-credentials.txt gallery_app_source_bundle.md project_source_bundle.md 2>$null
   ```
3. Stage clean project files:
   ```powershell
   git add .gitignore
   git add -A
   ```
4. Automated Leak Audit (Abort on Match):
   ```powershell
   $fileLeaks = git diff --cached --name-only |
     Where-Object { $_ -notmatch '(^|/)keystore\.properties\.template$' } |
     Select-String -Pattern '(^|/)(\.env(\..+)?|keystore\.properties|local\.properties|README_CREDENTIALS\.txt|release-key-credentials\.txt|.*client_secret.*\.json|credentials\.json|google-services\.json|auth_state\.json|gallery_app_source_bundle\.md|project_source_bundle\.md)$|(^|/)(tokens|cache)/|\.token$|\.msi$|\.apk$|\.aab$|\.aar$|\.exe$|\.keystore$|\.jks$'

   if ($fileLeaks) {
     Write-Error "CRITICAL SECURITY ABORT: Sensitive or binary files detected in Git staging:`n$fileLeaks"
     exit 1
   }

   $contentLeaks = git diff --cached -U0 -- . ':(exclude).agents/workflows/' ':(exclude)keystore.properties.template' |
     Select-String -Pattern '^\+(?!\+\+).*(GOCSPX-|-----BEGIN [A-Z ]*PRIVATE KEY|org\.gradle\.java\.home\s*=\s*[A-Za-z]:[/\\]Users|(storePassword|keyPassword)\s*=\s*"[^"]+")'

   if ($contentLeaks) {
     Write-Error "CRITICAL SECURITY ABORT: Potential secret, signing password, or personal Windows path detected in staged diff. Remove it before committing."
     exit 1
   }
   ```

### 6. Commit & Push to `main`
```powershell
git commit -m "Release v<newVersionName>: <concise summary of changes>"
git push origin main
```
- If `git push` pauses waiting for Git Credential Manager / browser sign-in for `saha-cmd`, notify the user to check their browser or press `Alt + Tab`.

### 7. Publish GitHub Release (`v<newVersionName>`)
Write concise, clean Markdown release notes to a temporary file (`$env:TEMP\gallery_release_notes.md`) formatted for both GitHub Releases and the in-app update dialog:
- **What's New & Improved:** Bullet summary of every change collected since `$latestTag` (and any newly committed edits).
- **Requirements & Installation:** Android 8.0+ (API 26–35), exact `Gallery-v<newVersionName>-signed.apk` size in MB, and in-place upgrade note.

Check GitHub CLI (`gh`):
- First ensure `gh` is found on `PATH` (or `$env:ProgramFiles\GitHub CLI\gh.exe`).
- Check `gh auth status`:
  - **If authenticated:** Publish directly as **Latest**:
    ```powershell
    gh release create "v<newVersionName>" "app/build/outputs/apk/release/Gallery-v<newVersionName>-signed.apk" --repo "saha-cmd/Gallery" --target main --latest --title "Gallery v<newVersionName>" --notes-file "$env:TEMP\gallery_release_notes.md"
    Remove-Item "$env:TEMP\gallery_release_notes.md" -Force -ErrorAction SilentlyContinue
    ```
  - **If `gh` is not installed or not authenticated:** Delete the temp notes file only after printing its contents, then output:
    - The pre-filled browser link: `https://github.com/saha-cmd/Gallery/releases/new?tag=v<newVersionName>`
    - The exact APK path: `app/build/outputs/apk/release/Gallery-v<newVersionName>-signed.apk`
    - The full Markdown release notes ready to paste
    - A one-time setup reminder (`winget install --id GitHub.CLI -e --source winget` then `gh auth login`) so future `/update-github` runs upload automatically.

### 8. Final Report
Report:
- Commit hash and pushed file count
- Security audit confirmation (zero secrets/APKs staged or pushed)
- New `versionName` and `versionCode` + verified APK filename/size (MB) + `key0` signature status
- Live GitHub Release URL (or browser upload link if `gh` requires login)
