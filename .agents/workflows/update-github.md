---
description: Safely audit .gitignore and staged diffs for signing/secret leaks, commit, and push Gallery code updates to GitHub main (code sync only, no tags or releases).
---

# Update GitHub Repository (Gallery — Code Sync Only)

Safely sanitize, audit, commit, and push current source code changes to `https://github.com/saha-cmd/Gallery.git` (`main` branch) without bumping `versionCode`, creating Git tags, or publishing GitHub Releases.

*(Note: Keep signed APK publishing separate because the in-app updater queries `releases/latest` for `Gallery-v<version>-signed.apk`.)*

## STRICT SECURITY GUARDRAILS (CRITICAL)
Under NO circumstances must any of the following be tracked, staged, or pushed to GitHub:
- **Signing & secrets:** `keystore.properties`, `*.jks`, `*.keystore`, `README_CREDENTIALS.txt`, `release-key-credentials.txt`, `local.properties`, `.env`, `*.env`, `client_secrets.json`, `*client_secret*.json`, `credentials.json`, `google-services.json`, `auth_state.json`, `tokens/`, `*.token`
- **Local caches & bundles:** `cache/`, `*cache*.json`, `gallery_app_source_bundle.md`, `project_source_bundle.md`
- **Build outputs & binaries:** `build/`, `.gradle/`, `.kotlin/`, `.cxx/`, `.externalNativeBuild/`, `captures/`, `node_modules/`, `out/`, `dist/`, `release/`, `.idea/`, `.vscode/`, `*.apk`, `*.aab`, `*.aar`, `*.msi`, `*.exe`
- **Never ignore:** Keep `gradle.properties` (for `android.enableR8.fullMode=true`) and placeholder-only `keystore.properties.template` tracked.

## EXECUTION STEPS (RUN IN POWERSHELL FROM PROJECT ROOT)

1. **Ensure `git` Is Available & Verify Author Identity:**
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

2. **Verify `.gitignore` Coverage:**
   Confirm root `.gitignore` excludes all credential, signing, local path, cache, bundle, and build output patterns listed above. Do NOT add `gradle.properties` or `keystore.properties.template` to `.gitignore`.

3. **Untrack Any Accidentally Cached Sensitive Files (Preserves Local Files):**
   ```powershell
   git rm --cached -rf --ignore-unmatch cache/ tokens/ build/ .gradle/ .kotlin/ .cxx/ .externalNativeBuild/ captures/ release/ out/ dist/ node_modules/ .idea/ .vscode/ 2>$null
   git rm --cached -f --ignore-unmatch .env client_secrets.json credentials.json google-services.json auth_state.json keystore.properties local.properties README_CREDENTIALS.txt release-key-credentials.txt gallery_app_source_bundle.md project_source_bundle.md 2>$null
   ```

4. **Stage Clean Project Files:**
   ```powershell
   git add .gitignore
   git add -A
   ```

5. **Automated Security Leak Audit (Abort on Match):**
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

6. **Inspect Diff, Commit & Push to `main`:**
   ```powershell
   git status --short
   git diff --cached --stat
   ```
   - If there are no staged changes, output `"Working tree clean — nothing to push"` and stop.
   - Otherwise, write a clear, concise Conventional Commit message based on the actual staged changes (e.g., `feat: ...`, `fix: ...`, `chore: ...`), then commit and push:
   ```powershell
   git commit -m "<type>: <concise summary of staged changes>"
   git push origin main
   ```
   - If `git push` pauses waiting for Git Credential Manager / browser sign-in for `saha-cmd`, notify the user to check their browser or `Alt + Tab` to approve the login popup.
   - Report the final commit hash, changed file count, and confirmation that zero signing credentials or APKs were pushed.
