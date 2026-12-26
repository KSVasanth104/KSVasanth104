# DriveTube

An Android app that is a music player, an ad-blocking YouTube browser, and a car player in one.

## Music player
- **Home** has collections that **update themselves** every 12 hours, in your **music language**
  (Tamil by default; Settings › Music language): *New Tamil songs*, *Trending Tamil songs* (charts plus independent/album songs, viral songs and songs popular from Vijay TV shows such as I-Pop Star), *Top Tamil songs*,
  *2020s/2010s/2000s/90s/80s Tamil hits*. New songs get a **NEW** badge and you get a notification.
  Add your own collection with any search (for example "A. R. Rahman", "Ilaiyaraaja 80s") or paste
  a YouTube playlist link. Changing the language reloads the built-in collections straight away.
- **Genres and moods:** *Gym workout*, *Motivation*, *Philosophy* (thathuva padalgal), *Love* and
  *Travel* are added automatically; **Add music** on Home adds more (Independent & viral, Melodies, Dance & party, Sad,
  Devotional, Chill & lo-fi, Sleep, BGM) or any artist, film or playlist link. They follow the music
  language and update themselves like the other collections.
- **Learns what you like:** songs you finish, skip and like are remembered (only on the phone).
  **For you** is a mix of similar songs and your favourite artists that you haven't heard this week,
  rebuilt every 12 hours.
- **No repeating the same songs:** each update pulls from different playlists, new finds go on top,
  shuffle plays songs you haven't heard lately first, and songs you skip twice stop being picked.
  When the queue runs out, it keeps going with similar songs (Settings › Keep playing similar songs).
- **YouTube** tab (also the video icon at the top): YouTube videos as **thumbnails**, starting with
  songs in your language. Search anything; tapping a video plays it **as audio only** in the music
  player, with related videos queued after it. No video is streamed.
- **Shuffle everything** (top of Home): **only songs that were hits**: Top songs right now taking turns
  with **Hits of every year** (each year's hits from this year back to 2000, newest year first), then
  90s and 80s hits. Only songs in your music language. This year's hits heard in the last day, and
  other songs heard in the last 3 days, wait until the end. Also a car autoplay choice. Shuffling a
  collection also puts the current hits first.
- **Search** YouTube Music songs, **Like** songs, make **playlists**, see **Recently played**.
- Lock-screen and notification controls, car display, steering-wheel buttons; pauses when
  Bluetooth/headphones disconnect.

## Uses less data
- Music always streams **audio only**. In *Auto* quality it uses the **best** stream on Wi-Fi and the
  **data-saver** stream (~64 kbps, about 0.5 MB a minute) on mobile data or a weak signal. The muffled
  ~30 kbps streams YouTube also offers are never used. Overnight downloads are in the best quality.
- **Shuffle everything** on mobile data plays songs already on the phone first within each group, so
  the newest hits still come first. Overnight downloads fetch the hits first.
- Songs you've played are **cached** (400 MB), so replaying them costs no data.
- **Browser:** when you leave the app or the screen turns off during a YouTube video, it continues
  as **audio only** (about 10× less data) and switches back to the video when you return.
  Videos play at **360p** by default. Both can be changed in Settings.
- Cover images use the small thumbnails.

## Overnight
While the phone charges on Wi-Fi and isn't in use (in practice, at night), DriveTube:
refreshes every collection, downloads tomorrow's music from every category, taking turns (all genres, For you,
New, Trending, decades, liked), as much as fits while keeping 3 GB of the phone free (or a fixed 1–8 GB if
you prefer), backs up to Google Drive, removes songs
it saved by itself that you haven't played for 30 days (they stay in Drive), and checks for an app
update. Settings › Overnight; *Run it now* does it immediately on Wi-Fi.

Shuffles keep repeats far apart: songs you haven't heard come first, then the ones heard longest ago,
and anything played in the last 3 days waits until the end of the queue.

## Weak signal
- The player buffers up to **10 minutes** ahead (only ~4 MB in data-saver quality), so music keeps
  playing through tunnels and dead spots, and the next song is fetched before the current one ends.
- On Wi-Fi, once the current song is fully loaded, the next 5 songs are fetched completely into the
  cache, ready for places without signal. Songs DriveTube saves by itself wait for Wi-Fi.
- Songs stream in 1 MB pieces (YouTube slows one long download to playback speed), so the buffer fills
  in seconds instead of keeping just ahead of the music.
- When the measured speed is low, it switches to the data-saver stream automatically, even on Wi-Fi.
- If a song is stuck loading for 10 seconds, it reconnects by itself; an expired YouTube link is
  replaced with a fresh one and the song continues from the same spot.
- **Weak or no signal: it switches to songs on the phone** (overnight downloads and fully cached songs)
  within about 4 seconds, and keeps lining them up for at least 10 minutes, or for as long as there's no
  connection. They're picked so it doesn't feel like a repeat: nothing already in the queue, songs you
  haven't heard lately first (anything from the last 3 days last), categories taking turns, and never
  the same singer twice within a few songs. The song that got stuck plays after them. Live streams and
  talks wait for the signal instead.
- Browser videos drop to 144p while the signal is weak and go back up when it recovers; YouTube tab
  thumbnails are smaller on mobile data.

## Offline
- Download any song (⋮ › Download), or a whole collection (**Keep offline**). Downloads wait for
  Wi-Fi by default. **New releases** is kept offline automatically.
- **Offline mode** (cloud icon on Home): only downloaded songs play and no data is used.
  Without signal the app automatically plays only what's downloaded or cached.

## Google Drive
**Save every song I play** (on by default): any song you listen to for 30 seconds is downloaded
automatically, so you don't have to tap Download. Turn on **Settings › Save downloads to Google Drive**
and every song saved on the phone is also copied to
a **DriveTube Music** folder in your Google Drive (files are named "Artist - Title.m4a"; AAC audio,
which every phone, car and computer plays like an MP3). *Sync with Google Drive now* sends the
ones you already have. Songs stay in Drive when you remove them from the phone; **Library › In Google
Drive** lists them, and downloading one again takes it from Drive instead of YouTube. After a reinstall
or on a new phone, turning Drive on again finds the songs already there. Uploads follow the *Download on Wi-Fi only* setting.

**One-time setup** (Google requires it for any app that isn't on the Play Store; ~5 minutes, free).
The app shows these steps, with a *Copy SHA-1* button, under *Settings › Google Drive setup*:
1. Open <https://console.cloud.google.com>, create a project.
2. *APIs & Services › Library*: enable **Google Drive API**.
3. *OAuth consent screen*: External; app name and your email; add your own Gmail as a **test user**.
4. *Credentials › Create credentials › OAuth client ID › Android*:
   package `com.drivetube.app` and the SHA-1 shown in the app (also in the download page's notes).
5. Back in the app, turn on *Save downloads to Google Drive* and pick your account.

The app asks only for the `drive.file` permission: it can see the files it created, nothing else in
your Drive.

## Car
When your phone connects to the car's Bluetooth, it starts playing **audio only**: what you were
last playing, your car pick (a song, playlist or collection), your downloads shuffled (good for
places with no signal), or New releases. Then the app goes into the background.

One-time setup in **⋮ › Settings**: Step 1 *Display over other apps*, Step 2 *unrestricted battery*,
then **Test it now**.


### Voice and Android Auto (e.g. Hyundai Kona 2021)
- Connect the phone to the car's USB port for **Android Auto**. DriveTube appears as a music app with
  Shuffle everything, For you, New, Trending, your genres, Liked and Downloaded.
- **Hold the voice button on the steering wheel** (long press) for Google Assistant / Gemini and say
  "play gym playlist on DriveTube", "play Anirudh songs on DriveTube", "play trending playlist on
  DriveTube", "shuffle everything on DriveTube" or "play Vaathi Coming video on DriveTube". Songs,
  artists, films, genres, collections and YouTube videos (as audio) all work.
- Talk works too, from YouTube as audio: "play Tamil news" (today's latest bulletins), "play Tamil
  news live" (a live news channel, audio only, roughly 1–2 MB a minute), podcasts, interviews,
  speeches, debates, comedy, stories, devotional talks, cricket commentary.
- **Steering wheel ^ / v buttons** jump **10 seconds** forward / back in whatever is playing; press twice
  quickly for the next / previous song. Press **^ v ^** quickly to **start Talk with Gemini** (again to end
  the chat). Press **v ^ v** quickly and **the phone listens** (its own microphone, no Google Assistant or
  Android Auto needed): after the beep say "Tamil news", "gym playlist", "Anirudh songs", "next song",
  or "let's talk" / a question for Gemini. (Settings › Car autoplay › *Steering wheel ^ / v buttons* switches
  back to plain next / previous song.) The volume +/− buttons stay volume: the car handles those itself
  and never passes them to the phone.
- **DriveTube missing in Android Auto?** Android Auto hides apps that aren't from the Play Store. Turn on
  **Unknown sources** once: Android Auto settings › tap *Version* about 10 times › ⋮ › *Developer
  settings* › tick *Unknown sources*, then reconnect the phone to the car. DriveTube then shows up, also
  in *Customise launcher*. DriveTube › Settings › *Show DriveTube in Android Auto* has the same steps and
  a button that opens Android Auto's settings.
- If a request finds nothing, DriveTube says so out loud in the car instead of Android Auto's "This content
  is not available". Pressing play with nothing queued continues what played last.
- In the app, the **microphone** on Home understands the same requests, plus "next", "pause",
  "resume" and "previous".

## YouTube app with the screen off
Without YouTube Premium, the YouTube app stops when you turn the screen off. Drive Tube notices and
**resumes your music** where it left off (or shuffles everything if nothing was playing before).
- Set up once: Settings › *YouTube app with the screen off* › **Allow Drive Tube to see when YouTube
  plays** › Open › turn on Drive Tube. If the switch is greyed out ("Restricted setting"), go to
  Android Settings › Apps › Drive Tube › ⋮ › *Allow restricted settings* first.
- Also set Battery to **Unrestricted** (Settings › Car autoplay), so Drive Tube may start playing with
  the screen off.
- Android calls this "notification access", but Drive Tube only uses it to see whether YouTube is
  playing. Turn it off with the *Resume music when YouTube stops* switch.

## Talk with Gemini
A spoken conversation with Gemini for the drive (maths, physics, cars, countries, money, news…).
**The phone's own microphone listens** (it hears you better than the car's), and **Gemini answers
through the car speakers** over Bluetooth or Android Auto. Music pauses while you talk and carries
on afterwards.

**Set up once (about a minute):**
1. Settings › *Talk with Gemini* › **Gemini API key** › *Get a free key*. Sign in with your Google
   account at Google AI Studio, tap **Create API key**, copy it, come back and paste it, then *Save*.
   (A Gemini app subscription can't be used by other apps; the API key is separate and free within
   a daily limit.)
2. Tap **Talk now** once and allow the microphone.
3. For starting it from the car with the phone locked: Settings › Car autoplay › allow
   *Display over other apps*.

**Using it:**
- **In the car:** tap **Talk with Gemini** on DriveTube's car screen (most reliable), or hold the
  steering-wheel voice button and say **"Play Gemini podcast on DriveTube"** ("Play nanba podcast on
  DriveTube" works too). Google Assistant refuses plain "play Gemini" because it isn't music, but
  passes podcasts to DriveTube. Gemini says hello and listens; then ask anything.
- **The app is called "Drive Tube" (two words)**, because that's how Google hears it. Say
  "…on Drive Tube" naturally; the old one-word "DriveTube" didn't match, so Google sometimes sent the
  request elsewhere ("this content is not available…").
- **Song or video?** Ask for a song with **"paatu"**, **"songs"**, **"music"** or **"by" the singer**:
  "play Vaathi Coming paatu on Drive Tube", "play Vaathi Coming by Anirudh on Drive Tube", "Anirudh
  songs", "gym music". (Google drops a trailing "song" before Drive Tube hears it.) A film or song
  name on its own ("play Motha Rathiri on Drive Tube") also plays the songs, because YouTube's results
  for it are trailers and video songs; say "trailer", "full movie" or "video" to get those instead. Without it, Drive Tube plays the best **YouTube video** on
  it as audio: "play Airbus vs Boeing on Drive Tube", "play podcast on women's struggle on Drive Tube".
  "Play music", "liked songs" and "downloads" still play your own lists.
- **Playlists:** a mood or collection on its own plays that playlist from the app: "play trending songs",
  "play love songs", "gym", "90s", "travel", or a playlist you made, by its name. Add **"on YouTube"**
  to get YouTube instead, as audio: "play love songs on YouTube on Drive Tube".
- **Back to music after YouTube / Shorts:** when the YouTube app pauses Drive Tube music and you turn the screen
  off without closing it, the music carries on once YouTube goes quiet, only when all of these are true: you were
  watching YouTube (not another app), the screen went off, and Bluetooth audio is connected (the car, earbuds).
  Within an hour of YouTube taking over; music you paused yourself stays paused. For Shorts, allow "Usage access"
  in Settings › YouTube app with the screen off, so Drive Tube can see YouTube was on screen.
- **Playing from:** the player screens (and the car screen's album line) show where the song is playing
  from: the playlist, "Shuffle everything (hits)", your voice request, Search, "Similar songs".
- **News in the car:** Google blocks "play … news" as video while driving. Say **"Play Tamil
  seithigal on DriveTube"** or **"Play Tamil news podcast on DriveTube"** instead.
- **On the phone:** the ✦ button on Home, a question asked to DriveTube's microphone, or
  Settings › *Talk now*.
- Just talk. Gemini answers when you pause. Tap the words on screen to stop Gemini mid-answer.
- Say **"bye"**, **"podhum"** or **"that's all"** to end, or it ends by itself after 90 seconds of quiet.
- Settings choose how Gemini talks (Tamil and English mixed, English, or Tamil), its voice, and
  whether it checks Google for news and prices.

**Good to know:** it uses mobile data while you talk, roughly 2–4 MB per minute of conversation
(the microphone is only sent while you're speaking). On the free tier Google limits how much you can talk each day and may use the
conversations to improve its products; don't share anything private. The key stays on the phone
and is left out of backups.

## Ad-free browser
⋮ › *Ad-free web browser*. Blocks ad/tracker servers on every site, removes and skips YouTube ads,
plays in the background. Menu › *Play as audio only* sends the current video to the music player.

## Install
On your Android phone, open this link. It downloads the newest APK straight away:

**https://github.com/KSVasanth104/KSVasanth104/releases/download/drivetube-latest/DriveTube.apk**

Open the downloaded file to install (allow installing from your browser the first time).
Every new build replaces the file behind the same link, so reinstalling from it updates the app.

**Updates:** the app checks the link twice a day and shows an *"Update available"* notification
when there's a newer build (also *Settings › Check for app updates*). Tap it, open the download and
tap Install. Your music and settings stay. The download link is rebuilt every Monday and Thursday with the newest
YouTube support, and whenever the app changes.

**Version 3.0 and later are signed with one fixed key**, so later updates install over the top.
If you installed an earlier build, uninstall it once before installing 3.0. The key is kept in this
repository's private GitHub Actions cache, not in the code. GitHub drops a cache that isn't used for
7 days; if that happens the next build gets a new key, and you uninstall once more and redo step 4
of the Google Drive setup with the new SHA-1.

## Privacy
See [PRIVACY.md](PRIVACY.md): no servers, no ads, no analytics; Google Drive access is limited to
the files the app creates.

## Notes
- Android only.
- Uses [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPLv3) for YouTube
  search, playlists and audio. If you share this app, share its source under the GPL as well.
- Blocking ads, background play and downloading from YouTube are against YouTube's terms of
  service; the app can't be on the Play Store and is meant for your own phone. YouTube Premium is
  the official way to get offline YouTube Music.
- Google may refuse sign-in inside the browser; nothing in the app needs an account.

## How it works
| File | Job |
|---|---|
| `MusicActivity.kt`, `CollectionActivity.kt`, `NowPlayingActivity.kt`, `MusicUi.kt` | Music screens |
| `MusicService.kt`, `MusicPlayer.kt` | Audio player (Media3 ExoPlayer + media session) |
| `YouTubeMusic.kt` | Search, playlists, audio-only streams via NewPipe Extractor |
| `MusicCache.kt` | Downloaded files → cache → stream; picks data-saver quality on mobile data |
| `Downloads.kt` | Offline downloads (WorkManager, Wi-Fi only by default) |
| `LibraryUpdater.kt` | Auto-updating collections and new-release notifications |
| `Taste.kt` | Learns from plays/skips/likes; rotation, "For you" mix, endless similar songs |
| `MusicStore.kt` | Library: collections (per language), liked, downloads, recently played |
| `DriveSync.kt` | Copies downloads to Google Drive (drive.file, resumable upload) |
| `MainActivity.kt`, `assets/inject.js`, `AdBlocker.kt`, `PlaybackService.kt` | Ad-blocking browser, background video, audio-only switch |
| `BluetoothReceiver.kt`, `CarAutoplay.kt` | Start playing when the car connects |
