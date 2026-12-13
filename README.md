# Halo Downloader

**Website:** https://akhileshr1122-ui.github.io/Downloader/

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

## Browser tab

A real browser built for downloading:
- **Download buttons on the page.** A blue ⬇ appears on videos, audio, large images and every file link. Tap it to download straight away.
- **"N on this page · Get all"** opens the full file list so you can select all or pick some.
- **Long-press** any image or link to download it, copy it, or open it.
- **Stays on one page.** Pop-ups, new tabs, pop-unders and "click anywhere" ad redirects are blocked, along with links that try to open other apps. Known ad and pop-under networks are filtered out. If a redirect you actually wanted gets blocked, tap **Go anyway**.
- **No surprise downloads.** If a site tries to download without you tapping, it asks first.
- Sites can't ask for your location, camera or microphone. Full-screen video and file uploads work.
- **Opens links from other apps.** Pick Halo when Android asks, or set it as your default browser.

**Auto-download (learns from you).** Download something the way you normally do, for example tapping *Download*, waiting for the countdown, then tapping *Download 2*. Halo remembers those taps for that site and asks *"Auto next time?"* After that, opening a similar page on that site makes Halo do it for you:
- It waits for each button to appear or become active, so countdowns are handled.
- It picks the same option you chose before.
- It skips taps that aren't needed this time, like cookie banners.
- It lets the site's required pop-up open hidden in the background.
- It downloads the file, and a chip shows each step with **Stop**.

Each site, and each kind of page on a site, gets its own routine. You can see them on the browser's start page, turn them on or off, or forget them.
If a site changes its layout, Halo stops and tells you. Do it once yourself and it relearns.

Streaming players like YouTube and Netflix send video in small pieces, so they have no single file to save.

## Automate tab (flows, like Power Automate for websites)

Show Halo a task once, and it repeats it for every row in your list.

1. **Record.** Tap ● in the browser, or *Record a new flow* on the Automate tab, and do the task normally: open a page, tap buttons, type into fields, pick from lists. Tap **Done**.
2. **Tell it what to repeat.** In the editor, tap any step:
   - **Tap every one like this.** Taps all 40, 100 or 200 matching buttons or checkboxes on the page.
   - **Open every link like this, one by one.** Opens each similar link, including new ones it has never seen, and runs the steps that follow inside each one (up to *End of loop*).
   - **This is the next-page button.** Repeats the steps on every page until there's no Next.
   - **Edit / use a column.** Makes a typed value or link come from your list, for example `{{email}}`.
   - **Optional.** Skips the step when it isn't on the page (cookie banners, one-off pop-ups).
   - **Wait until it appears first**, and **Move up / down / Delete**.
   - **Add a step:** *Download everything on the page* (all files, or just videos, documents and so on), *Wait*, *Go back*, *Open a link from my list*, *End of loop*.
   - **Add a step → Open a website / Fill a box / Tap a button.** Point at the box or button on the page instead of re-recording. Each step shows a small picture of what it fills or taps.
   - **Add a step → Repeat the steps above for more links.** Fill *link 1* once, then list the other links. Halo swaps link 1 for each one and repeats from the step you choose (usually the *Open* step).
   - **Add a step → Start loop … Repeat loop.** The steps in between repeat. A *Tap a button* step inside a loop taps the **next** matching button each round, so *Start loop → Tap Download → Wait 1 second → Repeat loop* downloads every one. The loop runs until there are none left, or a set number of times. By default it comes back to the starting page each round.
   - **Pop-ups.** If a step's button doesn't show up, Halo looks for a pop-up in the way and closes it (×, Close, No thanks, Skip…). For a specific pop-up, use *When a pop-up appears, tap its button*. Halo presses it whenever that pop-up shows up, at any moment. Taps you recorded inside a pop-up are optional by default, and you can turn them into this rule.
3. **Add your list.** Paste links, paste a table copied from Excel or Sheets, or import a **.xlsx / .csv** file. Column names become `{{name}}`. A column of links automatically becomes the page each row opens.
4. **Run.** Halo works through each row. It waits for pages to load and for buttons to appear or become active (countdowns), types into React and Vue forms correctly, and accepts the downloads and download pop-ups the flow triggers. A banner shows the row and step, with **Stop**. The Automate tab keeps a log of what happened in each row. You can keep going past failed rows or stop at the first one.

Password fields are never recorded; you type those into the flow editor, and they stay on the phone. The screen stays on while a flow runs.

## Phone antivirus (Protect tab)

**Scan phone** checks three things:
- **Apps you installed.** It looks for banking-trojan patterns (a sideloaded app with accessibility control plus SMS, overlay or app-install access), spyware (hidden apps with screen, notification or device-admin access), fake apps (named "WhatsApp", "System Update" and so on but not the real package), and hidden or very old sideloaded apps. With a VirusTotal key, sideloaded APKs are also checked against 70+ engines.
- **Files in storage.** Every file outside other apps' private folders gets the same checks as downloads. Large media files only have their file type checked. This needs the *All files access* permission.
- **Phone settings.** Screen lock, security patch age, USB debugging, root, encryption, and Play Protect.

In the background it checks new apps within an hour of install and runs a full scan once a day.
Android doesn't let any app uninstall another app by itself, so Halo opens the uninstall screen for you.

### Safe cleaning (never corrupts a good file)

| Threat | What gets removed | How it's verified before anything changes |
|---|---|---|
| PDF scripts, auto-actions, launch commands, embedded files | Disarmed in place, same file size | The cleaned PDF must open, have the same page count and page sizes, render page 1, and have no threats left |
| Programs or scripts inside a zip | Those entries only | Every remaining file has the same CRC-32 and size as in the original, and the zip reads back with valid checksums |
| Office macros (.docm/.xlsm/.pptm) | The VBA project, saved as .docx/.xlsx/.pptx | Same zip checks, edited XML must parse, and every part listed in the document still exists |

- Clean files are never modified, and neither are files whose threat can't be removed (those can be quarantined or deleted).
- The original is backed up **before** the cleaned file replaces it, and kept for 30 days. Tap **Undo** to restore it.
- If any check fails, the file is left exactly as it was and you're told why.
- Auto-clean (on by default) only handles clearly harmful content. Office macros are removed only when you ask, because some spreadsheets need them.

Google Play: `QUERY_ALL_PACKAGES` and `MANAGE_EXTERNAL_STORAGE` are allowed for antivirus apps, but you must fill in their declaration forms in Play Console.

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

### Runs in the background
Flows keep running when you switch to another app or turn the screen off. A "Halo is running…" notification shows progress and has a Stop button, and you get a notification when the run ends. While a flow runs, the page is told it's still on screen, so sites don't pause their queues.

### Downloads that fail
Direct file links that a site opens (like one-time "tunnel" links) now go straight to the downloader instead of being opened in a hidden page first, which used them up and caused "server said 410". Failed downloads from a flow are tried once more automatically, listed in the run report, and the Files tab has **Retry all**.

### Select many threats
On Protect, long-press a threat and drag up or down to select a range (the list scrolls near the edges). Then Delete, Quarantine, Clean, or Uninstall the selected apps.

### Cleaner
Protect → Cleaner finds leftover installers (marks ones already installed), thumbnail caches, temp/log files, empty folders, Halo's cache, exact duplicates (one copy always kept) and files over 100 MB. Safe kinds are ticked for you; duplicates and large files are for you to pick. Long-press and drag works here too.

## Chrome extension and web app

- **Halo for Chrome** (`extension/`): ⬇ buttons on every file, the full file list for the page (with *Scan linked pages* and *Check every link*), pop-up and ad blocking, a name-and-type check on every download, and Halo Automate (record taps, *tap every one like this*, loops, a list of links or a pasted table). Download `HaloDownloader-Chrome.zip` from the latest release, unzip it, open `chrome://extensions`, turn on Developer mode and choose *Load unpacked*.
- **Halo for the web** (`docs/app/`, at https://akhileshr1122-ui.github.io/Downloader/app/): drop any file to check it for threats on your own computer; with the extension installed, paste a link to find and download every file on that page.

`extension/lib/flow.js` is a copy of the Android app's `flow.js`, and `docs/app/lib/` copies `extension/lib/scanner.js`, `checkui.js` and `checkui.css`. CI fails if they drift apart.
