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
| Category rows, and a grid when a category is opened | Yes | Rows move a page at a time with arrows |
| Category filter | Yes | |
| Search with a 200 ms delay | Yes | Search text handling may differ |
| Only visible rows and cards are drawn | Yes | |
| Initials when artwork is missing | Yes | |
| StreamNator header and Android-sized browse cards | Yes | Dialogs and other pages still differ |
| Full category titles that wrap | Partly | One line; very long names can be cut off |
| Sort: default, A-Z, Z-A, highest rated | Yes | PC also has lowest rated |
| Sort: newest first, oldest first | Missing | |
| Continue Watching rows on the home screen | Missing | |
| Resume a series episode with its full episode list in the player | Missing | |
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

## Watch history

| Android feature | PC | Difference on PC |
|---|---|---|
| History with date and time | Yes | Separate Live, Movies and Series lists |
| "Stopped at 23:10 of 45:00 (51%)" on each entry | Missing | Position is saved but not listed |
| "Watched" or "Stopped at" in the episode list | Yes | Shown in the series details dialog |
| Remove one entry or clear everything | Yes | |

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

To recognise the same files on both versions, PC must use the Android format:

`<title> [<kind>-<id>-<server hash>].<extension>`, for example
`S1 E1 - Bayt.Baba.S01E01 [series-791069-4352db3b].mkv`

- `kind` is `movie` or `series`; `id` is the movie or episode stream ID.
- The hash is Java's `String.hashCode()` of the lower-case `host:port`, as unsigned hexadecimal.
- Unfinished files have `.part` added to the end.

