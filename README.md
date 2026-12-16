# 🌙 MoonReader

**An Android app for reading fanfiction on [Archive of Our Own](https://archiveofourown.org) — built for long reading sessions, offline reading and keeping up with the works you follow.**

> MoonReader is an unofficial, fan-made project. It is not affiliated with, endorsed by or supported by Archive of Our Own or the Organization for Transformative Works (OTW). Please don't contact AO3 Support about this app.


<p>
  <img src="docs/screenshots/home.jpg" width="220" alt="Home screen">
  <img src="docs/screenshots/reader.jpg" width="220" alt="Reader">
  <img src="docs/screenshots/work.jpg" width="220" alt="Work info">
</p>


## Features

### Reading
- A clean reader with your choice of font, text size, line and paragraph spacing, margins, and background and text colours
- Keeps the work's own formatting: alignment, colours and text sizes from the creator's work skin, images, and working links and footnotes
- Swipe between chapters, with the next chapter loaded in advance
- Remembers exactly where you left off — the chapter *and* the spot in the text
- Full screen with one or two taps, an optional status bar, a reading progress bar on any edge, keep-screen-on and text selection
- Kudos, comments (drafts are kept if you close the box) and marking chapters as read, without leaving the reader

### Your library
- **To-read list** — works are downloaded for offline reading, including images, and get new chapters automatically
- **Queue** — a short, drag-to-reorder list; finish a work and *Next in queue* takes you straight to the next one
- **Status at a glance** — a crescent moon for works on AO3, a full circle once downloaded; grey, in-progress and finished colours, in three colour schemes
- **History** — your AO3 reading history and the app's own list of recently opened works

### Search
- Tag search and keyword search with all of AO3's filters, and suggestions for tags as you type
- Extra filters AO3 doesn't have: hide reader-insert works, cap the number of fandoms, and search several languages at once
- Saved searches, blocked tags, and an option to hide Mature or Explicit works

### Keeping up
- Checks subscribed **works, series and creators** for new chapters and new works, with silent notifications
- New works and chapters are marked *New* until you open them
- A summary on the Updates screen shows when the last check ran and what it found
- Checks quieter works less often to save mobile data, with options to check everything on Wi-Fi or on demand

### And also
- Kudos, comments, bookmarks (with notes, tags, private and rec) and subscriptions for works and series
- Opens AO3 links from other apps, or straight from the clipboard
- Imports your library from the Archive Reader app
- Backups, a choice of download folder, a data usage counter and a "background work only on Wi-Fi" switch
- Light and dark themes with a choice of main colour

## Firefox companion

The optional **MoonReader Companion** extension brings your library to AO3 in Firefox. It shows MoonReader's status icons and chapters-read counts on every work, and adds to-read and queue buttons and *Next in queue*. It also marks chapters as read while you read on AO3, and puts *Keep reading* one click away.

The app and the extension sync through two private gists on **your own GitHub account**, so your phone and computer don't need to be on the same network, and no other server is involved.

## Getting the app

### Download
Ready-made APKs will be on the [Releases](../../releases) page. Download the latest `.apk` on your phone and open it. Android will ask you to allow installs from your browser or file manager.

Requires **Android 8.0 or newer**.

### Build it yourself
1. Install [Android Studio](https://developer.android.com/studio).
2. Clone this repository and open the folder with **File → Open**.
3. Let Gradle sync. The first sync downloads Gradle and the dependencies, which can take a few minutes.
4. Press **Run** to install it on a connected phone or an emulator, or build an APK with **Build → Build App Bundle(s) / APK(s) → Build APK(s)**.

Or from a terminal:

```sh
./gradlew assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

## Privacy and security

- **Your AO3 password is never stored.** It's only used for the login request to archiveofourown.org, over HTTPS, and then cleared from memory. MoonReader keeps only AO3's login cookie, encrypted with a key in your phone's secure Keystore.
- **No analytics, ads or tracking**, and no servers of ours. The app only talks to AO3, and to GitHub if you set up the Firefox companion.
- **Your AO3 reading history stays meaningful.** Background work (update checks, downloads, sync) uses pages AO3 doesn't record, or loads works logged out, so only works you actually open end up in your AO3 history. Settings → AO3 history lists every time the app opened a work while logged in.
- Screenshots are blocked on the login screen, and app backups never include login data.

## Being gentle with AO3

AO3 is run by volunteers and funded by donations, and it has no public API, so MoonReader reads its web pages just like a browser would. To keep the load low, it:

- sends at most about one request per second and respects AO3's rate limits
- checks quiet works less often, and only re-loads a work's details when something actually changed
- downloads works one at a time

If you enjoy reading on AO3, please consider [donating to the OTW](https://archiveofourown.org/donate).

## Known limitations

- Because MoonReader reads AO3's web pages, a change to AO3's page layout can break parts of the app until it's updated. All of the page-reading code is in one file, [`Ao3Parser.kt`](app/src/main/java/com/moonreader/app/data/net/Ao3Parser.kt), to make fixes quick.
- Works visible only to logged-in users have to be downloaded while logged in, so downloading them adds them to your AO3 history. That's off by default, except for works you add from their own page.
- How often background update checks actually run is up to Android. If they seem slow, set MoonReader's battery use to **Unrestricted** in Android's settings.

## Contributing

Bug reports and pull requests are welcome. If something stops working after a change on AO3's side, [`Ao3Parser.kt`](app/src/main/java/com/moonreader/app/data/net/Ao3Parser.kt) is the place to look first.

## Built with

[Kotlin](https://kotlinlang.org) and [Jetpack Compose](https://developer.android.com/compose), with [Room](https://developer.android.com/training/data-storage/room), [WorkManager](https://developer.android.com/topic/libraries/architecture/workmanager), [OkHttp](https://square.github.io/okhttp/), [Jsoup](https://jsoup.org), [Coil](https://coil-kt.github.io/coil/), [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) and [Reorderable](https://github.com/Calvin-LL/Reorderable).

## License

See [LICENSE](LICENSE).
 
