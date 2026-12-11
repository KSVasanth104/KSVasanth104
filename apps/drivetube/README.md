# DriveTube

An Android app that is a mix of an ad-blocking browser and a music player:

- **Ad-free YouTube and web browsing.** Blocks ad and tracker servers on every site, removes
  YouTube's ad data, fast-forwards and skips any video ad that still gets through, and hides
  ad slots in the feed.
- **Background play.** Keeps playing when you switch apps or the screen turns off, with
  lock-screen and notification controls.
- **Starts playing when the car connects.** When your phone connects to the car's Bluetooth,
  DriveTube opens and continues what you were last playing, or a song or playlist you pinned.
  Car display shows the title and artwork; steering-wheel buttons play, pause and skip.
  It pauses automatically when the car disconnects.
- **Library.** Save videos, songs and playlists, see Recently played, and choose what plays
  in the car. YouTube Music works in it too (Menu › YouTube Music).

## Install

1. Open the repository on GitHub › **Actions** › **DriveTube Android app** › the latest
   successful run, and download the **DriveTube-apk** artifact (a zip containing the APK).
2. Copy the APK to your phone and open it. Android asks you to allow installing from this
   source the first time.

To build it yourself: open `apps/drivetube` in Android Studio and press Run, or run
`./gradlew assembleDebug` (needs the Android SDK).

## Set up car autoplay (one time)

Open **Menu › Settings**:

1. **Step 1: Allow opening automatically.** Turn on *Display over other apps*. Android does not
   let apps open themselves in the background without it.
2. **Step 2: Allow background playback.** Choose *Allow* (unrestricted battery), so playback
   isn't paused when the screen is off.
3. **My car** (optional). Pick your car from the paired Bluetooth devices. If you don't, any
   Bluetooth device that reports itself as a car stereo or hands-free kit counts.
4. **What to play.** *Resume what I was last playing*, or *My car pick* (long-press anything in
   the Library and choose *Play this when the car connects*).
5. Tap **Test it now** to check it.

If Step 1 is not allowed, you get a "Car connected — tap to play" notification instead.

## Notes and limits

- Android only. iPhones don't let apps start by themselves when Bluetooth connects.
- YouTube changes its site often. If ads start getting through, the rules in
  `app/src/main/assets/inject.js` and `AdBlocker.kt` need an update.
- Blocking YouTube ads and playing in the background is against YouTube's terms of service,
  so the app can't go on the Google Play Store. It's for your own phone (sideloading).
- Google may refuse sign-in inside apps like this one. Everything works without signing in;
  use the Library to keep your favourites.

## How it works

| File | Job |
|---|---|
| `MainActivity.kt` | The browser: address bar, WebView, mini player, fullscreen video |
| `assets/inject.js` | Runs in every page: background play, YouTube ad removal/skipping, reports what's playing |
| `AdBlocker.kt` | Blocks requests to ad/tracker hosts and YouTube ad endpoints |
| `PlaybackService.kt` | Foreground service + media session: notification, lock screen, car display and buttons |
| `BluetoothReceiver.kt`, `CarAutoplay.kt` | Detect the car connecting and start playback |
| `LibraryActivity.kt`, `Prefs.kt` | Saved items, recently played, resume position |
| `SettingsActivity.kt` | Car autoplay setup and ad-block options |
