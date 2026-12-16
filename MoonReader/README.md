# MoonReader – an AO3 reader for Android

Kotlin + Jetpack Compose, Room, WorkManager, OkHttp and Jsoup. minSdk 26 (Android 8), targetSdk 35.

## Opening it
1. Unzip, then in Android Studio choose **File → Open** and select the `MoonReader` folder.
2. Let Gradle sync (it downloads Gradle 8.9 and the dependencies the first time).
3. Run the `app` configuration on a device or emulator.

## Where things live (`app/src/main/java/com/moonreader/app/`)
| Folder / file | What it does |
|---|---|
| `data/net/Ao3Parser.kt` | **Every AO3 HTML selector.** If AO3 changes its page layout, fix it here. |
| `data/net/Ao3Service.kt` | Login, kudos, comments, subscribe, bookmark, listings |
| `data/net/SearchUrls.kt` | Builds AO3 search / tag / bookmark filter URLs |
| `data/net/ContentFilter.kt` | On-device filters (*/Reader, max fandoms, blocked tags, ratings, to-read filtering) |
| `data/net/Session.kt` | Encrypted cookie storage (Android Keystore AES-GCM) |
| `data/db/` | Room database (works, chapters, to-read, queue, history, saved searches, blocked tags) |
| `data/repo/LibraryRepository.kt` | Downloads, offline chapters, queue/to-read logic |
| `work/Background.kt` | 2-hourly update checks, downloads, silent notifications |
| `ui/MoonApp.kt` | Navigation, side menu, clipboard links |
| `ui/screens/ReaderScreen.kt` | The reader |
| `ui/components/RichText.kt` | HTML + work-skin CSS renderer (alignment, sizes, colours, images, links) |
| `ui/components/TagField.kt` | Tag inputs with AO3 autocomplete |
| `data/sync/GistSync.kt` | Sync with the Firefox extension through a secret GitHub Gist |
| `data/importer/` | Archive Reader backup (.ao3) import: Hive decoder + mapping |
| `data/repo/ChapterStore.kt` | Download storage (app storage or a folder you pick) |
| `ui/components/Components.kt` | Work card, moon/circle indicator, paging |

## Security notes
* The password is only held in memory for the single HTTPS login request, then wiped. It is never written to disk.
* Only AO3's session cookie is kept, encrypted with a non-exportable Android Keystore key.
* Screenshots are blocked on the login screen, cloud/device-transfer backups are disabled, and cleartext HTTP is disallowed.
* App backups (Settings → Create backup) never include login data.

## Good to know
* AO3 has no public API, so the app reads its web pages. Requests are spaced ~1 s apart and honour AO3's rate limits.
* Updates: the checker reads each subscribed work's chapter index (/navigate), which AO3 doesn't record in your reading history. Full work info is only re-fetched when something changed or it's 3+ days old, and then while logged out, so that doesn't create history entries either. Background requests always yield to whatever you're looking at.
* Downloads (to-read list) are fetched logged-out. Works restricted to logged-in users are downloaded when added from their own info page (already in your history by then), or from anywhere if you allow it in Settings → AO3 history.
* Removing a work from the to-read list deletes its downloaded chapters and images. Settings → Storage shows space used and clears chapters cached while reading other works online.
* Hard guarantee: any background job (update checks, downloads, Firefox sync) that tries to load a work or chapter page while logged in is blocked in `Ao3Client` (`HistoryGuardException`). Per AO3's source, only those pages (WorksController#show, ChaptersController#show) record history.
* Settings → AO3 history lists every work MoonReader loaded while logged in, to trace history entries.
* Work formatting: AO3 strips inline styles, so colours and sizes come from the creator's work skin. Text sizes are clamped to 0.7×–1.8× your reader size.
* Some filters (*/Reader exclusion, max fandom tags, blocked tags in keyword search, hiding Mature/Explicit) are applied on the device after AO3 returns a page, so a page can show fewer than 20 works. The list says how many were hidden.
* AO3 records its own reading history when you open a work while logged in (if history is enabled in your AO3 preferences).

## Importing from Archive Reader
Settings → Import → *Import from Archive Reader*, then pick the `.ao3` backup. It merges (never overwrites MoonReader data):
works and their metadata, chapters marked read, reading positions (chapter + paragraph), the to-read list in its original order,
the 100 most recently read works into in-app history, saved searches, followed creators (as "Works by …" searches), blocked tags,
and a few settings (accent colour, keep screen on, status bar in full screen, last opened work).
Chapters Archive Reader only knew by number get temporary ids; their read flags move to the real chapters the first time the work is opened online.
Not imported: blocked creators, reading-time statistics, text-to-speech settings, cached search results, drafts.

## Firefox extension
The companion extension (separate download, `moonreader-firefox`) adds to-read / queue buttons, "next in queue" and
MoonReader's progress icons to AO3 in desktop Firefox. Both sides sync through two secret GitHub Gists – one written only
by the app (lists, weekly snapshot, small change notes), one only by browsers (their changes) – so they never overwrite
each other. Changes are detected with a ~1 KB revision check, so an idle day costs about 65 KB.
Set it up under Settings → Sync with Firefox. See the extension's README for the full walkthrough.

## Data use
* Update checks are tiered: works updated in the last 90 days every 2 hours, in the last year daily, quiet for over a year twice a week, complete weekly.
  The refresh button on Updates checks every work (switchable), and "Check every work when on Wi-Fi" drops the tiers on unmetered networks.
  The subscription list is re-read twice a day, work info only when a work changed, and automatic checks are skipped if one ran in the last 30 minutes.
* Settings → Data usage shows this month's traffic per category (counted compressed, on the wire) and has a
  "Background work only on Wi-Fi" switch (update checks, Firefox sync and automatic downloads wait for Wi-Fi).

## Opening AO3 links in MoonReader
The app declares archiveofourown.org as a supported web address. Android only enables this automatically for apps
the website itself vouches for, so switch it on once: Settings → Links → *Open AO3 links in MoonReader* → tick
archiveofourown.org. Works, chapters, series, creators and tags open in the app; other AO3 pages (log in, comments…)
are passed on to your browser.

## Downloads
All downloads go through one queue (`work/DownloadQueue.kt`) worked through by a single foreground worker with a
progress notification, one work at a time, so large to-read lists finish instead of being cut off by Android's
10-minute limit for background jobs. Anything you open or tap always gets the next request slot ahead of downloads.

## Series & creator subscriptions
Update checks also read your subscribed series and creators (`?type=series`, `?type=users`, same 12-hour list refresh as works)
and check each with the same activity tiers. Series: page 1 gives the work count; when it grows, the last page is loaded and
unseen works are new. Creators: page 1 of their works; any work id above the newest seen before is new. New works show at the
top of Updates ("New in …" / "New from …") for 30 days and in the notification. Tracking lives in its own file
(`data/repo/FollowStore.kt`), not the database. The first check of a series or creator only records it.

## "New" markers and the check summary
Works with new chapters, and new works in followed series / from followed creators, are marked NEW (`data/repo/NewMarks.kt`)
until opened in the app, or on AO3 with the Firefox extension (the app publishes the marked ids in `lists.json`; the extension
sends `work.seen`). The Updates screen shows what the last check did and when Android last ran the scheduled background check.
