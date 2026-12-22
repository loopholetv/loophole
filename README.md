<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/brand/loophole-logo-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="docs/brand/loophole-logo-light.png">
    <img alt="Loophole" src="docs/brand/loophole-logo-light.png" width="380">
  </picture>
</p>

<p align="center">
  <strong>An open-source IPTV player for Android TV, Google TV and Fire TV, made for the remote.</strong>
</p>

<p align="center">
  <a href="LICENSE"><img alt="Licence: GPL-3.0" src="https://img.shields.io/badge/licence-GPL--3.0-0ABAB5"></a>
  <a href="https://github.com/loopholetv/loophole/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/loopholetv/loophole?color=0ABAB5"></a>
  <img alt="Platform: Android TV | Fire TV" src="https://img.shields.io/badge/platform-Android%20TV%20%7C%20Fire%20TV-3DDC84">
  <img alt="Minimum Android 7.1" src="https://img.shields.io/badge/min%20Android-7.1-3DDC84">
</p>

> [!IMPORTANT]
> **Loophole is a player only. It contains no channels.** Add the playlist from your own IPTV subscription.

Loophole plays live channels, films, series and a programme guide from the playlists you give it: an M3U link, a local M3U file, an Xtream Codes account or a MAC (Stalker) portal, with XMLTV guides. It records too. It is written in Kotlin with Compose for TV and Media3.

## Why Loophole

Loophole is built for a home with several TVs, several people watching and a provider that allows only one or two connections.

- **Everything included, free.** Loophole has no premium tier, no ads, no tracking, no account, and no limit on how many TVs you install it on. It is open source under GPL-3.0.
- **One connection, every TV.** *Cast to all TVs* shares what one TV is playing with every other Loophole TV in the house over your home network. All of them together use a single connection to your provider.
- **Your TVs work as one.** Link them, and favourites, My list and profiles stay the same on all of them. To set up a new TV, copy the whole setup (playlists, logins, channel edits, settings) from another TV with a 4-digit code instead of typing it again.
- **Set it up from your phone.** The TV serves its own web page to your phone or laptop. There you can add playlists, rename and hide channels, manage recordings, and back up and restore, for every linked TV from one page. It stays on your home network.
- **A real recorder.** Record one programme or a whole series to a USB drive, or straight to a network folder on your NAS or computer (SMB or NFS). A recording that failed can be recorded again from catch-up, and recordings made on your other TVs play over the network.
- **Pause any channel.** On channels with catch-up you can rewind through the provider's archive. Channels without catch-up can be paused and rewound from a buffer on the TV, still on one connection.
- **Multiview with recordings.** Watch up to four pictures at once, mixing live channels and recordings. A recording plays from the TV and uses no connection, so even a one-connection account can show a live channel next to recordings.
- **Profiles with a proper Kids mode.** Everyone gets their own favourites, history, progress and My list. In a Kids profile, locked channels and films stay hidden even from someone who knows the PIN, and leaving the profile needs the PIN.
- **Made for the remote and for TV boxes.** You get a TV guide with a live preview and buttons you can remap. Settings cover what TV boxes often get wrong: auto frame rate, passthrough, DTS to PCM, audio delay, decoders per channel, and built-in decoders for MP2, AC3 and DTS sound.
- **Ten languages**, including Arabic, which reads right to left.

## Screenshots

<table>
  <tr>
    <td width="50%"><img src="docs/screenshots/guide.png" alt="TV guide with a live preview, programme details and a row of favourite channels"></td>
    <td width="50%"><img src="docs/screenshots/playback-info-bar.png" alt="Full-screen playback with the info bar"></td>
  </tr>
  <tr>
    <td align="center"><sub>TV guide with live preview and programme details</sub></td>
    <td align="center"><sub>Full screen with the info bar</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/quick-menu.png" alt="Quick menu tiles along the bottom of the picture"></td>
    <td><img src="docs/screenshots/settings-playback.png" alt="Settings, Playback page"></td>
  </tr>
  <tr>
    <td align="center"><sub>Quick menu while watching</sub></td>
    <td align="center"><sub>Settings → Playback</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/channel-options.png" alt="Channel options dialog"></td>
    <td><img src="docs/screenshots/guide-groups.png" alt="Guide with the group list open"></td>
  </tr>
  <tr>
    <td align="center"><sub>Channel options</sub></td>
    <td align="center"><sub>Groups</sub></td>
  </tr>
  <tr>
    <td><img src="docs/screenshots/guide-side-menu.png" alt="Guide with the side menu open"></td>
    <td><img src="docs/screenshots/splash.png" alt="Splash screen with the Loophole logo"></td>
  </tr>
  <tr>
    <td align="center"><sub>Side menu</sub></td>
    <td align="center"><sub>Splash</sub></td>
  </tr>
</table>

<sub>Screenshots use a made-up demo playlist, guide and test signal. Every channel, programme and logo in them is fictional.</sub>

## Features

### Setting up a TV

- **First start:** add a playlist, choose *Set up from your phone* or *Copy from another TV*, or choose *Skip for now*. Skipping opens an empty guide that tells you where to add a playlist later, and Loophole remembers the choice.
- **Set up from your phone:** typing a playlist link with the remote is slow, so you can do it in your phone's or laptop's browser instead. Choose *Set up from your phone* (first start) or Settings → Companion → *Show QR code*, scan the code with your phone's camera (or type the address the TV shows, such as `192.168.1.24:8765`), and enter the 4-digit code from the TV. The phone page adds, edits, turns on or off, updates and deletes playlists, and renames, reorders and hides channels and groups (and stars favourite channels). The phone must be on the same Wi‑Fi as the TV, and the page works whenever Loophole is open on the TV. A phone stays paired until you choose Settings → Companion → *Forget paired phones*.
- **Copy setup between TVs:** set up one TV, then copy its setup to your other Loophole TVs instead of typing it all again. It works both ways: on the TV being set up, choose *Copy from another TV* (first start) or *TVs* in the side menu → (a TV) → *Copy this TV's setup*; from a TV that is already set up, choose *TVs* → (a TV) → *Send my setup to this TV*. The TV being set up always shows a 4-digit code, which you enter on the other TV with the remote. Three wrong codes cancel the copy, and a code lasts two minutes.
- **What is copied:** playlists with their logins, local playlist files (up to 20 MB each, 40 MB in all), guide links, channel and group edits, profiles (names, colours and Kids switch) with their favourites, update schedules, guide options and most settings, including your remote buttons. **What isn't:** the TV's name, its language, its casting settings, watch history, its text size and guide row height, and its hardware playback choices (decoders, auto frame rate, surround, passthrough, DTS to PCM, tunneling, audio delay), each channel's own decoders and external player, the phones paired with it, whether the TV keeps its favourites and My list in step, and its Pause live TV settings. Linking is not part of a setup either: a copied setup never links TVs. The copy replaces the receiving TV's playlists, guide, favourites and settings; channels and the guide then update by themselves.

- **Linked TVs:** link your Loophole TVs once and they act as a group. On one TV choose *TVs* in the side menu → (a TV) → *Link this TV*; the other TV asks whether to link, and once you choose *Show code* there it shows a 4-digit code, which you enter with the remote. Three wrong codes cancel the link, and a code lasts two minutes. If the TV you link from has a PIN, it asks for it first (also when you link from the phone page). Settings → *Linked TVs* lists the group, shows which TVs are in step or offline, has the *Keep favourites and My list in step* switch and lets you unlink this TV (nothing is deleted). A TV running an older version of Loophole shows *Update Loophole on that TV to link it* instead, and linked TVs never send it anything.
- **One phone page for every TV:** pair your phone with any linked TV and the phone page reaches all of them. A TV picker at the top switches between them, each TV keeps its own PIN, and a TV where Loophole is closed shows *Open Loophole on it*. The page works on the other TVs' playlists, channels and recordings just as it does on the TV you paired with; backups, the TMDB key and forgetting the phone stay with the TV you paired with.
- **Favourites and My list in step:** a channel you favourite or a film or show you add to My list on one linked TV appears on the others within seconds while Loophole is open on them, and a removal travels the same way; a TV that was closed catches up the next time Loophole opens. If two TVs change the same item while apart, the later change wins. Items are matched by playlist and channel, or, when the playlists differ, by guide id or exact name (films and shows by title and year). Locked channels, films and shows are never sent, and local-file playlists are not synced. Favourites that arrive for a channel a TV doesn't have yet wait and are applied once it appears. The switch in Settings → *Linked TVs* turns syncing off on one TV.
- **Recordings and playlist files from the phone page:** a *Recordings* tab lists the recordings and reminders of the TV you're looking at, and can stop a recording, cancel a booking, a series or a reminder, and delete a finished recording. A playlist can be uploaded from the phone as a file (up to 20 MB each, 40 MB in all on one TV), replaced later, and copied to another TV with Copy setup, where it can be updated, renamed or deleted from the phone but not replaced.

- **Four kinds of playlist:** M3U link, local M3U file, Xtream Codes account or MAC (Stalker) portal, each with an XMLTV programme guide.
- **TV guide with a live preview:** the channel you pick plays in a small window above the grid, next to the programme's title, time, progress and description. *Guide* in the side menu takes you back to the grid.
- **Several playlists:** Settings → Playlists → *Add playlist*. Each playlist can be turned off, renamed, given another address or login, and have its own user agent and update schedule. Update one on its own or all of them with *Update all playlists*. Channel numbers continue from one playlist to the next.
- **Guides per playlist:** Settings → EPG lists each playlist's own guide (which you can turn off) and any extra guide links you add. You choose how many past days to keep (*Automatic* keeps as many as your channels' catch-up goes back, up to a week), and can clear the guide.
- **Scheduled updates:** playlists and guides update on a schedule and at app start, and the guide can also update after each playlist update.
- **Search:** find channels and programmes from the side menu, with the on-screen keyboard or voice where the TV offers it.
- **Parental controls:** set a 4-digit PIN in Settings → *Parental controls*, then lock groups, channels, films and shows from their options menus. Locked ones are hidden everywhere until the PIN is entered, and stay open for a time you choose. *Forgot PIN?* removes the PIN and every lock. Inside a Kids profile the TV doesn't offer it; use *Forgot PIN* on the phone page of a phone paired with that TV instead.
- **Profiles:** give each person in the house a name and a colour (Settings → Profiles). Once there are two, Loophole asks *Who's watching?* at start, and *Switch profile* in the side menu changes it later: playback stops and you land on the guide. Each profile has its own favourites, channel history, film and episode progress, *Continue watching* and *My list*; playlists, locks and PIN, settings, reminders and recordings are shared. With one profile nothing changes. A *Kids* profile is watch-only: locked channels, films and shows stay hidden even after a parent has typed the PIN, there is no Settings, TVs panel, Recordings, Record or Remind, and leaving it asks for the PIN (it needs a PIN to be turned on). Profiles are the same on your linked TVs; a TV running an older version of Loophole shares only the original profile.
- **Appearance:** Settings → Appearance sets the theme (Dark teal, Slate blue, Light or Black), text size, guide row height, whether channel logos and numbers show, how see-through the player panel is, and how long it stays up before hiding.
- **Languages:** Loophole speaks English, Spanish, French, German, Italian, Portuguese (Brazilian), Dutch, Polish, Turkish and Arabic. It follows the TV's language unless you pick one in Settings → Appearance → *Language*, and switches at once. In Arabic the screens read right to left, while the guide's timeline stays left to right. The translations were made with machine translation, so fixes are welcome: open an issue on GitHub.

<details>
<summary><strong>Local playlist files</strong></summary>

Choose *Local file* in the playlist form. Loophole uses the TV's own file picker when it has a real one, otherwise its own simple browser: the Download folder, USB drives, and a *Loophole folder* that always works (copy the file into `Android/data/io.github.loopholetv/files/` with a file manager or adb). *Update playlist* reads the file again. If the file or the USB drive is missing, the channels stay and Settings says which copy is in use.

</details>

<details>
<summary><strong>MAC portals</strong></summary>

Enter the portal address and the MAC address your provider registered (usually starting `00:1A:79:`), plus the login and device details only if your provider gave them. A portal account usually allows one device at a time.

</details>

### Watching

- **Full screen with an info bar:** now and next, time left, and a row of channels to flip through without leaving the picture.
- **Catch-up TV:** on channels your provider records, a rewind icon marks them in the guide and Left walks back into finished programmes, as far as the channel's archive goes. OK on one plays it from the start in full screen; when it ends, the next one starts. Works with Xtream Codes accounts (`tv_archive`) and with M3U playlists that declare catch-up (`catchup="default"`, `"append"`, `"shift"`, `"flussonic"` or `"xc"`, with `catchup-source` and `catchup-days`). MAC (Stalker) portals have no catch-up yet.
- **Seek bar:** while a programme plays back, Rewind and Fast-forward jump 10 and 30 seconds (hold them to go faster; the picture moves once you let go), Play/Pause pauses, and the bar shows the title, times, elapsed and total time. *Live* (or fast-forwarding to the end) returns to the live channel. *Watch from start* in the quick menu restarts the current programme.
- **Films and series:** M3U entries marked `tvg-type="movie"` or `tvg-type="series"` leave the guide and appear under **Movies** and **Series** in the side menu, as rows of posters by category. *Continue watching* and *My list* come first, then *Recently added*. A film opens a page with *Play*, or *Resume from…* and *Start over*. A show groups its episodes into seasons from the `S01E03` in their names, with *Continue* picking up where you left off. *+ My list* on a film or show page keeps it for later. Your place is saved as you watch; past 90% counts as watched. Search finds films and shows too. Hold OK on a poster for a menu: add it to or remove it from My list, or hide its category; on a *Continue watching* poster, also *Remove from Continue watching* and *Open page*. When an episode ends, the next one plays by itself: a *Next episode* button shows in the last 2 minutes (OK plays it straight away), then a 10-second countdown runs between episodes, and after 3 episodes in a row Loophole asks *Still watching?* before going on. To turn this off, use Settings → Playback → *Auto-play next episode*.
- **Xtream films and series:** an Xtream Codes account brings its films and series into **Movies** and **Series** too, updated with the playlist. A show's episodes load the first time you open it. When a film or show has no TMDB match, its page shows the provider's own details (plot, cast, rating and so on) instead. To leave them out, turn off *Films and series* on the playlist's page in Settings → Playlists.
- **Rewind and pause live TV:** on a catch-up channel, Rewind goes back from live and Pause holds the picture; Play carries on from where you paused.
- **Pause live TV:** on a channel without catch-up, turn on Settings → Playback → *Pause live TV* and Loophole keeps the last stretch you watched (10, 20 or 30 minutes, your choice) in a temporary file on the TV, or on a USB drive if your recordings go to one and you pick it. Pause, rewind and fast-forward work inside that stretch, and *Live* jumps back to now. The file is deleted when you change channel, leave the player or close Loophole, and nothing is kept between runs. It still uses a single connection to your provider. Settings → Playback shows about how much space the buffer needs and how much is free. When less than 5 minutes fits, Loophole says so and plays the channel without pause; with less room it keeps a shorter stretch. It is off by default, and with it off playback works exactly as before. Recording the channel you're watching ends the buffer: the recording takes over the connection to your provider and the picture carries on from the growing recording, a second or two behind live, where pause and rewind work back to the recording's start. While this TV is casting its channel, Pause live TV stays out of the way.
- **Quick menu:** press Down, ≡ or hold OK while watching for Search, Cast to all TVs, Channels, Multiview, Video quality, Audio track, Audio delay, Subtitles, Aspect ratio, Sleep timer, Add to favourites, Pause (while Pause live TV is on), Channel options, Picture-in-picture (where the TV supports it) and Settings. Up opens the row of channels.
- **History:** channels you watched for 10 seconds or more, newest first, from the History tile in the full-screen overlay.
- **Sleep timer:** 15 minutes to 2 hours, with a warning before it stops.
- **Multiview:** choose *Multiview* in the quick menu while a live channel plays to watch 2 to 4 pictures at once: 2 side by side, or a 2×2 grid. Each picture is a live channel or one of your recordings, and *Add a picture* picks the next one. Sound follows the selected picture and the others are silent. OK on a picture opens it full screen and Back returns to the grid; hold OK for options (change or remove the picture, add one, leave). Every live picture uses one connection to your provider, so the playlist's connection limit decides how many live pictures can play, and recordings count against it too; when the limit is reached Loophole says so instead of opening another. The TV's video decoders limit how many pictures it can show, and Loophole lowers the number for the session if a decoder fails. Locked channels are left out of the picker and a picture whose channel locks again is closed; the grid never asks for the PIN, and nothing about the grid is remembered after you leave it. While this TV is casting, Multiview says *Stop casting first*. A recording shown as a picture plays its file from this TV and uses no connection.
- **Picture-in-picture:** on TVs that support it, from the quick menu or (if you turn it on) the Home button. Closing the small window stops the stream. Fire TV devices usually don't offer it, and then it isn't shown.
- **Cast to other TVs:** one TV shares what it's playing with the other Loophole TVs on your home network, using a single connection to your provider. Choose *Cast to all TVs* in the quick menu: TVs with nothing playing join by themselves, and a TV that is playing something gets a short prompt. Back on a following TV leaves the cast, and *TVs* in the side menu lists the other TVs and lets it join again. The casting label shrinks to a small dot with the number of watching TVs after a few seconds, and the label on a following TV steps aside after 10 seconds; both come back when something changes. Each TV takes part only while Loophole is open on it. To stop a TV joining by itself, turn off Settings → General → *Allow other TVs to cast to this TV*.
- **External players:** a channel can open in MX Player, VLC, Kodi or Just Player when they're installed, or ask each time. Loophole stops its own stream first, so a one-connection account isn't used twice.
- **Start and exit:** optionally reopen the last channel on start, and optionally confirm before Back leaves the app.
- **Open on start or wake:** optionally open Loophole when the TV starts, or when it wakes from standby (Settings → General). On Android 10 and later both need *Display over other apps*, and waking works while Loophole is still running in the background.
- **Back up and restore:** Settings → General → *Back up to a file* saves your playlists, channel edits, profiles, favourites and settings to a `.loophole` file on a USB drive or in Download, with an optional password. *Restore from a file* brings it back, and the phone page has *Download backup* and *Restore backup* too.

### Recording and reminders

- **From the guide:** open a programme for *Record*, *Record series*, *Remind me* or *Remind series*. A series follows the programme's title on that channel, and the guide marks what is booked.
- **Where recordings go:** choose in Settings → *Recordings & reminders* → *Where to record*. It can be a network folder on a NAS or computer (SMB or NFS), a USB drive, or the TV's internal storage (small on most TVs). *Test* checks the location and free space is shown. *Start early* and *End late* pad every recording, and *Keep recording in standby* carries on while the TV is in standby.
- **Connections allowed:** each playlist says how many streams your provider allows; an Xtream account fills this in by itself. Recordings, watching and Multiview stay within that number. When a recording holds the only connection, Loophole asks before stopping it.
- **Recordings in the side menu:** recordings are listed as *Recording now*, *Scheduled*, *Done* and *Not completed*, and clashes are shown first. You can play a recording while it is still recording. You can change a booking's padding or channel, keep only the last few episodes of a series, or retry a failed recording. If the channel has catch-up, *Record from catch-up* records a missed programme again. *Other TVs* lists the recordings on your other Loophole TVs and plays them over your home network.
- **Reminders:** a reminder pops up a few minutes before the start (you choose how many in *Remind me before*), so you can switch to the channel. With *Switch automatically* on, Loophole switches by itself if you don't answer. Outside Loophole the reminder shows over other apps when *Pop-ups over other apps* is allowed, and as a notification otherwise.

### Remote control

- **Settings → Remote control:** four switches choose whether Rewind/Fast-forward/Pause seek in catch-up, whether Rewind goes back from live, whether Left/Right seek when the controls are hidden, and whether Left goes back from live.
- **Your own buttons:** map any spare remote button (a colour key, for example) to an action in the player (channel up/down, channel list, TV guide, quick menu, favourite, subtitles, audio track, sleep timer, search, play/pause, rewind, fast-forward, live, watch from start) or in the guide (page up/down, back to now, previous/next day, favourite, search, Settings). *Reset buttons* puts them back.
- **Defaults:** CH+/CH− (or Page up/down) change channel full screen and page the guide; Rewind/Fast-forward move the guide a day. Full screen, D-pad Down opens the quick menu and Up the channel row; they never change channel.

### Playback & sound

- **Settings → Playback:** buffer size (Small, Normal, Large), hardware or software video and audio decoders, auto frame rate, surround sound by default, audio passthrough, DTS to PCM, audio delay, preferred audio and subtitle languages, subtitle size, colour, background and edge, and tunneled playback.
- **Audio delay (lip-sync):** −1000 to +1000 ms, from Settings or the quick menu.
- **Aspect ratio:** Fit, Stretch, Zoom, 16:9 or 4:3, remembered per channel.
- **Per-channel playback:** a channel can have its own video decoder, audio decoder and external player.
- **Extra audio formats:** built-in software decoders for MP2, AC3/E-AC3 and DTS sound, used only when the TV's own decoders can't play a channel's audio.
- **Network:** a user agent for every playlist, and a UDP proxy (udpxy-style) for multicast playlists.

### Organising channels

- **Favourites:** hold OK (or press ≡) on a channel → *Channel options* → *Add to favourites*. Favourites is the first group in the guide, and you can reorder it with *Move*.
- **Channel and group edits:** hide, rename (and restore the original name), move, sort a group, change a channel's logo with an image link, choose its TV guide channel and shift its guide time. Do it from the guide or from Settings → Playlists → (playlist) → *Groups and channels*.
- **Edits survive updates:** your changes stay when the playlist updates, and hidden channels and groups come back from *Groups and channels*.

### Film and show details

- **Your own TMDB key:** add a free key in Settings → *Film and show details* → *TMDB key*. To get one, make a free account at [themoviedb.org](https://www.themoviedb.org), then open Settings → API. Loophole accepts either the API key or the API read access token.
- **Checked on save:** the page shows *Working*, *Key not accepted* or *Couldn't reach TMDB*. *Remove key* stops the lookups.
- Without a key, Loophole makes no TMDB requests.

### Private by design

- No analytics, crash reporting or ads.
- Network requests go only to the playlist, guide, logo and stream addresses you supply, to TMDB when you add your own TMDB key, and, for casting, copying a setup, linked TVs and phone requests passed between TVs, to other Loophole TVs on your home network. The pause buffer is a local file.

## Install

Loophole isn't in any app store. Download the latest `loophole-<version>.apk` from the [Releases page](https://github.com/loopholetv/loophole/releases/latest) and sideload it.

> [!TIP]
> **Quickest way on a TV:** in the **Downloader** app, enter code **`8595455`**. It always downloads the latest release. Or use the link [aftv.news/8595455](http://aftv.news/8595455), or the direct download [`releases/latest/download/loophole.apk`](https://github.com/loopholetv/loophole/releases/latest/download/loophole.apk).

### Fire TV (Fire TV Stick, Fire TV Cube)

1. Settings → My Fire TV → Developer options: turn on *Apps from Unknown Sources* (or allow the Downloader app to install apps).
2. Install the **Downloader** app from the Amazon Appstore.
3. In Downloader, type the code **`8595455`** and press **Go**. Choose *Install* when the download finishes. The code always fetches the latest release.

### Android TV and Google TV

- **With a computer on the same network:** turn on *Developer options → USB/Network debugging* on the TV, then run:

  ```sh
  adb connect <tv-ip>:5555
  adb install loophole-<version>.apk
  ```

- **With the Downloader app** (from Google Play): enter code `8595455`, then allow Downloader to install apps when asked.
- **Without a computer:** copy the APK to the TV (on a USB drive or through a cloud drive) and open it with a file manager app, allowing that app to install unknown apps when asked.

### Optional: a smoother first run

After sideloading with adb, you can ask Android to compile the app ahead of time. Otherwise this happens gradually over the first few days.

```sh
adb shell cmd package compile -m speed-profile -f io.github.loopholetv
```

## Updating

From 0.4.1, Loophole checks for new releases by itself, at most once a day. When one is available, a small card on the guide offers it: choose **Update**, and Android asks you to confirm the install. The first time, Android asks you to allow Loophole to install apps. You can turn the check off in **Settings → General**, or check now with *Check for updates* in **Settings → General** or **Settings → About**.

You can also install a new APK over the old one by hand, the same way as above. Either way, your playlists and settings are kept.

Every release is signed with the same key. If Android refuses to update ("App not installed" or a signature conflict), the installed copy came from a different source. Uninstall it first, which removes its data, then install the new APK.

## Building from source

You need JDK 17 and the Android SDK (set `sdk.dir` in `local.properties` or `ANDROID_HOME`).

```sh
./gradlew assembleDebug      # debug build
./gradlew assembleRelease    # release build (R8)
./gradlew test               # unit tests
```

Release signing reads a `keystore.properties` file (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) from the path in the Gradle property `loophole.signing`, else the environment variable `LOOPHOLE_SIGNING_PROPERTIES`, else `~/.loophole-signing/keystore.properties`. Without it, the release APK is built unsigned and Gradle prints a warning. Keystores and signing properties are never committed.

## Privacy

Loophole has no analytics, crash reporting or ads, and no account of its own. The only network requests it makes are to the playlist, guide, logo and stream URLs you supply, and to TMDB once you add your own TMDB key (film and show names are looked up there; your key is never shown, logged or shared, except when you copy a setup to another of your TVs). When casting, Loophole talks to other Loophole TVs on your home network and never sends them playlist links or logins. Linked TVs talk only to each other on your home network (linking, keeping favourites and My list in step, and phone requests passed on to another TV), and nothing leaves your network. To keep favourites and My list in step they share each item's name, group and guide id and the item's own key; for an M3U playlist that key is the stream address, which can contain your provider login. When you use the phone page on another linked TV, what you see and type there (such as a playlist's address and user name, or a new password) passes through the TV your phone is paired with. Everything sent between linked TVs is signed and encrypted with a key only those TVs hold, which is kept out of setup copies and backups. Pause live TV keeps its buffer in local files that are deleted when you leave the channel or close Loophole.

Copying a setup is the one time playlist links and logins go to another TV. The setup is encrypted with a key made from the 4-digit code shown on the TV being set up, and only travels on your home network while Loophole is open on both TVs. The short code keeps out casual mistakes and look-alike devices, but it isn't strong encryption: only copy setups on a home network you trust, and only to your own TVs, because your playlist logins are included.

Playlist URLs and credentials are redacted from logs and error messages.

## Licence & third-party notices

Loophole is free software, licensed under the [GNU General Public License v3.0](LICENSE).

It bundles the FFmpeg audio decoder for Media3 built by the Jellyfin project ([jellyfin-androidx-media](https://github.com/jellyfin/jellyfin-androidx-media)), which contains code from [FFmpeg](https://ffmpeg.org) and is licensed under GPL-3.0. Its source code is available from that repository and from FFmpeg. [NOTICE](NOTICE) lists this and the other third-party components and their licences.

This product uses the TMDB API but is not endorsed or certified by TMDB.

## Contributing

Bug reports and pull requests are welcome. Please keep pull requests focused, run `./gradlew test` before opening one, and describe how you tested the change on a TV or emulator. By contributing, you agree that your work is licensed under GPL-3.0.

Please don't post playlist links, logins or screenshots of real subscriptions in issues.
