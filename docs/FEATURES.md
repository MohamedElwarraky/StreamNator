# StreamNator Android features and PC comparison

Reference for keeping the Android and PC versions the same. The PC column is based on the PC
README, code review, and synthetic UI checks; provider-backed workflows have not been verified.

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
| StreamNator header and Android-sized browse cards | Yes | Dialogs and other pages still differ |
| Full category titles that wrap | Partly | One line; very long names can be cut off |
| Sort: default, A-Z, Z-A, highest rated | Yes | PC also has lowest rated |
| Sort: newest first, oldest first | Missing | |
| Continue Watching rows on the home screen | Yes | Shown in the All view as separate Movies and Series rows |
| One Continue Watching card per series, for the episode opened last; it opens the episode list on that episode | Yes | |
| "▶ Continue S1 E3" button above the episode list; after a finished episode it plays the next, and it is hidden after the finale | Yes | |
| Resume a series episode with its full episode list in the player | Partly | The Continue button queues the whole series; picking an episode queues its season |
| Recently Watched rows (channels) | Missing | History is a separate page |
| Current programme under live channel cards | Missing | EPG is in the information panel |
| Red progress bar on partly watched cards | Missing | |
| Check mark on downloaded cards | Missing | |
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

## Watch history

| Android feature | PC | Difference on PC |
|---|---|---|
| History with date and time | Yes | Separate Live, Movies and Series lists |
| "Stopped at 23:10 of 45:00 (51%)" on each entry | Missing | Position is saved but not listed |
| "Watched" or "Stopped at" in the episode list | Yes | Shown in the series details dialog |
| Remove one entry or clear everything | Yes | |

## Sync history and favorites

Both apps sync through a WebDAV folder (`StreamNator`), set up under Settings. Koofr's free account works:
create it, generate an app password in the Koofr web app, then enter the same email and app password on
every device.

| Android feature | PC | Difference on PC |
|---|---|---|
| Watch history, positions and Continue Watching | Yes | |
| Removing or clearing history applies to every device | Yes | |
| Live, movie and series favorites | Yes | |
| Each device keeps a full copy and can restore a lost server folder | Yes | |
| Syncs on opening and leaving the app or the player | Yes | PC syncs within 30 seconds of a change, every 5 minutes and on closing |

Downloaded files, stream addresses and provider logins are never uploaded or deleted. Each device needs
the same provider account. Custom categories, settings and Android M3U playlists are not synced. The
newest change wins, so device clocks should be correct.

## Downloads

| Android feature | PC | Difference on PC |
|---|---|---|
| Movie, episode, season, series and category downloads | Yes | |
| Downloaded size, total size, speed, time left, elapsed time | Yes | |
| Percentage and state for each queued item | Partly | One progress bar for the active item |
| Cancel | Yes | |
| Retry a failed download | Missing | |
| Continue an interrupted file from where it stopped | Missing | Partial files are deleted |
| Queue restored after restarting the app | Missing | |
| Choose the download folder | Yes | |
| Choose an app-specific folder with a remote-friendly optional subfolder | Missing | Android TV can select a folder from the focused list without navigating the system folder picker |
| `Movies` and `Series/<name>` subfolders | Missing | Files go directly into the folder |
| Folder scanned to detect downloaded files | Missing | Completed downloads are recorded in an index |
| Downloaded file played first, otherwise the stream | Yes | |
| Falls back to the stream if the local file is damaged | Check | Not verified |
| List of downloaded files with play and delete | Missing | |
| Sort downloads by folder, name, date or size | Missing | |

## Playlists

| Android feature | PC | Difference on PC |
|---|---|---|
| Xtream accounts | Yes | |
| Generic M3U playlist URLs | Missing | Not supported, by design |
| Several playlists or accounts | Yes | |

Android only accesses the one download folder the user picks. A PC app does not need this permission.

Android builds produce one universal APK instead of separate ABI-specific APKs.

## On PC but not on Android

Custom categories and category hiding, drag-and-drop favorite order, TMDB details, link and M3U export,
external players, audio and subtitle selection, playback speed, light theme, account status page,
lowest-rated sort, and update notifications.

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

