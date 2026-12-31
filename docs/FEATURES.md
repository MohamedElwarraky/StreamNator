# NovaIPTV Android features and PC comparison

Reference for keeping the Android and PC versions the same. The PC column is based on the PC
README, code review, and synthetic UI checks; provider-backed workflows have not been verified.

The separate `NovaIPTV_Tizen` project is an early Samsung TV implementation and is not
at feature parity. It now has WebDAV history/favorites sync and an offline library for
the TV downloads folder; these have only been exercised with mocked browser APIs and
have not been tested on a Samsung TV. In-app updates and shared download folder/index
behavior are not implemented.
New Android and Tizen Xtream account forms start with blank server, username, and password
fields and a `StreamNator/1.0` User-Agent. On Tizen the chosen User-Agent applies to playback
and downloads; catalog requests use the TV browser's User-Agent. Tizen has local watch history,
movie and episode resume, series season selection, grouped Continue Watching, and episode
queues with resume-or-restart prompts for manually selected watched items and automatic
next-episode playback, multiple Xtream accounts, history removal,
a paged Xtream now/next guide and session-only reminders, individual download job
progress and controls, movie details, resume-or-restart choices for directly selected
titles, AVPlay audio/subtitle track selection and integer trick-play speeds, M3U URL
playlist browsing/playback, device-local parental controls, WebDAV sync of history and
favorites, and offline playback from the TV downloads folder. These features have only
been tested with mocked TV APIs, not on a TV. Season and whole-series downloads queue
episodes after confirmation, skipping files already downloaded or in progress. Android's
fractional playback speeds are still missing.

Tizen supports HTTP(S) XMLTV sources in its guide and matches them by channel EPG ID
or name for both Xtream and M3U. A source must support browser CORS; compressed feeds
and real-TV connectivity have not been validated. PC and Android offer optional
device-local parental controls in Settings. Tizen has a Parental controls screen in the
TV header. Set a PIN, select the categories to protect,
and choose **Lock now**. On PC, uncheck a category to protect it; on Android and Tizen,
check it. Unlock from the same screen. The PIN and category selections stay on each
device and are not synced. The session locks on app restart or account switch; newly added
categories are not automatically protected.

Locked apps hide protected or unverifiable catalog content and require the PIN for content whose
category cannot be verified. History category IDs are hints, not proof. On Android, the legacy
History, Downloads, Search, Channel Browser and TV Guide screens, and download actions, require
unlocking as a whole; PC also requires unlocking to open Downloads or export. Android may index
provider movies and series on a metered connection while locked to verify categories. The PIN
does not protect downloaded files from other apps, and there is no in-app forgotten-PIN reset.
Tizen gates History, Favorites, Downloads and the provider TV Guide while locked. Tizen controls
have only been exercised with mocked browser APIs, not on a Samsung TV. Android device and
TV-remote behavior has not been tested on hardware.

- **Yes**: already on PC
- **Partly**: exists but behaves differently
- **Missing**: not found on PC

## Browsing

| Android feature | PC | Difference on PC |
|---|---|---|
| Dark theme: `#141414` background, `#181818` cards, `#E50914` accent | Partly | Browse uses these colors; dialogs and other pages use the app theme |
| Tabs: All, Live TV, Movies, Series, Favorites | Yes | |
| Open the Browse screen at startup | Yes | PC falls back to a visible page if all content types are hidden |
| Category rows, and a grid when a category is opened | Yes | Rows move a page at a time with arrows |
| Category filter | Yes | |
| Search with a 200 ms delay | Yes | Search text handling may differ |
| Only visible rows and cards are drawn | Yes | |
| Initials when artwork is missing | Yes | |
| NovaIPTV header and Android-sized browse cards | Yes | Dialogs and other pages still differ |
| Full category titles that wrap | Partly | One line; very long names can be cut off |
| Sort: default, A-Z, Z-A, highest rated | Yes | PC also has lowest rated |
| Sort: newest first, oldest first | Yes | Uses provider timestamps where available |
| Continue Watching rows on the home screen | Yes | Shown in the All view as separate Movies and Series rows |
| One Continue Watching card per series, for the episode opened last; it opens the episode list on that episode | Yes | |
| "▶ Continue S1 E3" button above the episode list; after a finished episode it plays the next, and it is hidden after the finale | Yes | |
| Resume a series episode with its full episode list in the player | Partly | The Continue button queues the whole series; picking an episode queues its season |
| Recently Watched rows (channels) | Yes | Up to 20 visible, unlocked channels in the All view |
| Current programme under live channel cards | Yes | Loaded for visible cards from the provider EPG when available |
| Red progress bar on watched cards | Yes | |
| Check mark on downloaded cards | Partly | PC uses the selected folder scan; older indexed files outside that folder are not marked |
| 1.05 scale on hover or focus | Missing | |
| Add to Favorites from a card | Partly | Available in movie and series details and the catalog lists |

## Details and playback

| Android feature | PC | Difference on PC |
|---|---|---|
| Movie window: poster, category, genre, rating, date, duration, description, actors, director | Yes | PC also retains the three-column panel |
| Movie window buttons: Play, My List, Download | Yes | |
| Series window: large image, season dropdown, episode list | Partly | PC uses a desktop dialog and an episode context menu for downloads |
| Whole poster shown without cropping | Yes | |
| Continue or Start from beginning question | Yes | When "Previously started media" is set to Ask |
| Resume position shared by stream and downloaded file | Check | Not verified |
| Next and previous, skip 10 seconds, seek bar | Yes | |
| Slide-out channel or episode list in the player | Partly | Has a playlist panel; layout differs |
| Automatic next episode | Yes | Optional setting |
| "✓ Offline" badge in the player while the downloaded file is playing | Yes | |
| Swipe or drag on the video: sideways seeks (2 minutes across), up or down on the right changes volume, on the left brightness | Yes | Mouse drag; volume is the player's own, and brightness changes the video picture (0 to 200%), not the screen |
| Remote or media keys: play/pause, stop, rewind, fast forward, previous, next; Left and Right skip 10 seconds | Yes | On Android, Left and Right skip while the controls are hidden or the seek bar is selected; on TV, Back first hides the controls |
| Playback options: select audio and subtitle tracks, or playback speed | Yes | Android offers 0.5×–2× preset speeds |

## TV guide and reminders

The Android TV Guide lists current and upcoming programmes from manually added XMLTV URLs. Use
**Sources** to add or remove a source and select an upcoming programme to set or cancel a reminder.
Choose **Now & next** for a paged overview of ten Xtream channels; select a channel to open its
full schedule and reminders. Each page requests up to ten schedules from the provider. Alternatively,
choose **Provider channels** to search for one channel. **Show XMLTV programmes** returns to the
combined XMLTV guide. Refresh reloads the current view.
The PC schedule uses the selected LIVE channel's provider EPG; right-click an upcoming programme to
set or cancel its reminder. Android loads provider schedules on demand rather than for every channel.

Reminders are in-app and held in memory, not synced or saved across process exits. PC displays a
message while running, even if the schedule is hidden. Android displays it in the foreground, or
when returning to the app if it remains running. Neither app sends a background notification.

## Watch history

| Android feature | PC | Difference on PC |
|---|---|---|
| History with date and time | Yes | Separate Live, Movies and Series lists |
| "Stopped at 23:10 of 45:00 (51%)" on each entry | Yes | Shown beside the title |
| "Watched" or "Stopped at" in the episode list | Yes | Shown in the series details dialog |
| Remove one entry or clear everything | Yes | |

## Sync history and favorites

Both apps sync through a WebDAV folder (`StreamNator`), set up under Settings. Koofr's free account works:
create it, generate an app password in the Koofr web app, then enter the same email and app password on
every device.

The original folder and download-index names remain unchanged so existing synced data and downloads stay compatible.

| Android feature | PC | Difference on PC |
|---|---|---|
| Watch history, positions and Continue Watching | Yes | |
| Removing or clearing history applies to every device | Yes | |
| Live, movie and series favorites | Yes | |
| Each device keeps a full copy and can restore a lost server folder | Yes | |
| Syncs on opening and leaving the app or the player | Yes | PC syncs within 30 seconds of a change, every 5 minutes and on closing |
| Invalid server sync files stop sync instead of being overwritten | Yes | |

Downloaded files, stream addresses and provider logins are never uploaded or deleted. Each device needs
the same provider account. Custom categories, settings and Android M3U playlists are not synced. The
newest change wins, so device clocks should be correct.
Tizen also uses this format for Xtream accounts. Its WebDAV server must allow browser
CORS requests for `PROPFIND`, `MKCOL`, `GET`, and `PUT`, plus the authorization and
depth headers; Koofr compatibility from a Samsung TV browser has not been verified.

## Downloads

| Android feature | PC | Difference on PC |
|---|---|---|
| Movie, episode, season, series and category downloads | Yes | |
| Downloaded size, total size, speed, time left, elapsed time | Yes | |
| Percentage and state for each queued item | Partly | One progress bar for the active item |
| Cancel | Yes | |
| Retry a failed download | Yes | |
| Continue an interrupted file from where it stopped | Yes | If the provider supports ranges |
| Queue restored after restarting the app | Partly | PC resumes when the account opens; custom URLs that cannot be rebuilt are not restored |
| Choose the download folder | Yes | |
| Choose an app-specific folder with a remote-friendly optional subfolder | Missing | Android TV can select a folder from the focused list without navigating the system folder picker |
| `Movies` and `Series/<name>` subfolders | Yes | |
| Folder scanned to detect downloaded files | Yes | |
| Downloaded file played first, otherwise the stream | Yes | |
| Falls back to the stream if the local file is damaged | Check | Not verified |
| List of downloaded files with play and delete | Yes | Tizen can play and delete files in the TV downloads folder, but does not scan subfolders |
| Sort downloads by folder, name, date or size | Yes | Android limits its folder scan to 20,000 files |

## Playlists

| Android feature | PC | Difference on PC |
|---|---|---|
| Xtream accounts | Yes | |
| Generic M3U playlist URLs | Missing | Not supported, by design |
| Several playlists or accounts | Yes | |

Android only accesses the one download folder the user picks. A PC app does not need this permission.

Android builds produce one universal APK instead of separate ABI-specific APKs.
To build an APK without any default Xtream account from `local.properties`, pass
`-PomitDefaultXtream=true` to Gradle. Default account credentials included in any other build
can be extracted from the APK; do not share such builds.

Both apps can check the saved Koofr account for app updates. Packaged Windows
restarts after replacement; Android verifies the APK signing key and uses the
system installer, which requires confirmation. macOS and Linux retain GitHub
release notifications but do not install Koofr updates in-app.

## On PC but not on Android

Custom categories and category hiding, drag-and-drop favorite order, TMDB details, link and M3U export,
external players, light theme, account status page,
lowest-rated sort, and GitHub release notifications.

## Shared download file name

Both versions use the same names, without any ID:

- `Movies/<title>.<extension>`
- `Series/<series>/S1 E1 - <episode title>.<extension>`
- If another item already has that name, ` (2)`, ` (3)`, ... is added.
- Unfinished files have `.part` added to the end.

Each app records which file holds which item, keyed by `<kind>-<id>-<server hash>`:

- `kind` is `movie` or `series`; `id` is the movie or episode stream ID.
- The hash is Java's `String.hashCode()` of the lower-case `host:port`, as unsigned hexadecimal.

The record is a list file at the top of the download folder, `streamnator-<8 hex digits>.json`:

```json
{"items": {"movie-123-4ce6a24d": "Movies/Example Movie (2025).mkv"}}
```

Each device writes only its own list and reads every list in the folder, so copying files between Windows and
Android never overwrites a list. Copy the list file together with the `Movies` and `Series` folders, then
reopen the app. Both devices must use the same provider server. Watch positions are not shared. The list holds
no credentials or URLs.

Files without a record (copied without the list file) are matched by name: movies by title, episodes by series
folder, season and title. Files saved by older versions, with `[<kind>-<id>-<server hash>]` in the name, are
renamed when the download folder is scanned.

