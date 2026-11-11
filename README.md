# Halo Downloader

An Android app that finds every downloadable file on a web page and downloads them all (or just the ones you pick). Each file is scanned for threats when it finishes downloading.

## Install

Every push to `main` builds the app with GitHub Actions and publishes it to the **[latest release](../../releases/tag/latest)**.
Download `HaloDownloader.apk` on your phone and install it. You'll need to allow installs from your browser or the GitHub app the first time.
Every build uses the same signing key, so new builds install over the old one.

## What it does

**Find files**
- Paste a link (or share one from Chrome → *Halo Downloader*) and tap **Find files**.
- Finds links to files, images (including lazy-loaded and full-size `srcset` versions), video and audio sources, `og:video` meta tags, and file URLs hidden in page scripts.
- Groups everything into Videos, Audio, Images, Documents, Archives, Apps, Other, and Web pages, with filter chips and search.
- **Select all**, or tick just the ones you want, then **Download**.
- **Scan linked pages** also looks inside up to 25 pages on the same site. This helps on sites where each file has its own download page.
- **Check every link** asks the server about each link. That finds downloads behind links like `download.php?id=12` and shows file sizes.
- **Open in browser** loads the page in a built-in browser. Use it for sites that need a login or load files with JavaScript. Log in, tap **Find files on this page**, and it also picks up media the page loads by itself. Tapping a normal download link in the browser downloads it too. Browser cookies carry over to scans and downloads.

**Downloads**
- Android's own download manager handles the downloads, so they keep going in the background, resume after network drops, and show notifications.
- Files are saved to `Downloads/Downloader/<site name>/`.

**Protection (antivirus)**

Every finished download is scanned automatically. You can turn this off under *Find → Protection*. The scan checks for:

| Check | Example |
|---|---|
| Programs disguised as documents or media | `invoice.pdf` that is really a Windows `.exe`, Linux/Mac binary, script, or Android app |
| Fake file names | double extensions like `photo.jpg.exe`, hidden right-to-left characters |
| Booby-trapped PDFs | JavaScript, auto-run actions, launch commands, hidden embedded files |
| Macro documents | `.docm`/`.xlsm` and old `.doc`/`.xls` with VBA macros |
| Risky archives | zips containing `.exe`, `.bat`, `.vbs`, `.ps1`, `.apk`, `.lnk`, etc.; password-protected zips; zip bombs |
| Risky Android apps | APKs asking for SMS, accessibility, overlay, device admin, or notification access (the banking-trojan pattern) |
| Malicious scripts | encoded PowerShell, download-and-run, disabling Defender, deleting backups |
| EICAR test file | the standard harmless antivirus test file |
| VirusTotal (optional) | adds a free API key to check the file's SHA-256 against 70+ antivirus engines. Only the hash is sent, never the file. |

When something is found you get a notification. Tap the file to:
- **Clean it.** For PDFs, the scripts, auto-actions and launch commands are disarmed. For zip archives, the programs and scripts are removed. A cleaned copy is saved to `Downloads/Downloader/Cleaned` and re-scanned, and the infected original is deleted.
- **Quarantine it.** The file moves into the app's private storage, where nothing can open it. You can delete it forever or restore it later.
- **Delete it.**

> Honest limits: this is not a signature-based antivirus engine like Norton or Bitdefender. It catches the tricks most malicious downloads rely on, and VirusTotal adds real engine verdicts. Most other infected files (programs, apps) can't be safely "repaired" by any antivirus, so for those the fix is quarantine or delete. Android's Play Protect still checks any APK when you install it.

**Test it:** download the EICAR test file from <https://www.eicar.org/download-anti-malware-testfile/>. It should be flagged right away.

## What it can't download

- Streaming video built from many small pieces (YouTube, Netflix, HLS/DASH players). It only gets the playlist file.
- Files the page creates in memory (`blob:` links).
- Content behind DRM.

## Build locally

Needs JDK 17 and the Android SDK. Open the folder in Android Studio, or run `gradle assembleDebug` with Gradle 8.14.

## Play Store signing

CI signs with the debug key in `keystore/` so builds update cleanly while testing. For a Play Store release, add these repository secrets and CI will sign the release APK with your own key:
`SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`.

Tech: Kotlin, Jetpack Compose, OkHttp, jsoup, WorkManager, Android DownloadManager. Package `com.haloapps.downloader`, min Android 8.0.
