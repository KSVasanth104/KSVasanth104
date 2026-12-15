# NetBlock

An Android app that cuts off the internet for the apps **you** choose (for example WhatsApp),
while Wi-Fi / mobile data stays on and every other app keeps working normally.

## Install
Download **NetBlock.apk** on your Android phone from the
[NetBlock (latest) release](https://github.com/KSVasanth104/KSVasanth104/releases/tag/netblock-latest)
and open it. Android will ask you to allow installing from your browser/files app the first time.

## Use
1. Open NetBlock. You see all your apps.
2. Switch on the apps that should have **no internet** (search helps: type "whats").
3. Turn on the big **Blocking** switch at the top. The first time, Android asks
   *"NetBlock wants to set up a VPN connection"*. Tap **OK**.
4. Done. A small key icon in the status bar means blocking is on.

Switching an app on or off in the list takes effect immediately. Turn the top switch off to give
every app its internet back. Blocking turns itself back on after the phone restarts.

## How it works
Android lets an app create a VPN and choose exactly which apps go through it. NetBlock creates a
VPN that **only the blocked apps** go through, and drops everything they send on the phone itself.
Those apps act as if there is no internet. Other apps don't go through it at all.
No data is sent to any server, and NetBlock itself has no internet permission.

## Good to know
- **Only one VPN at a time:** Android allows one VPN app at a time. If you turn on another VPN
  (or one is set to "Always-on"), NetBlock stops and its switch turns off.
- **Notifications:** for apps like WhatsApp you may still see a *"You may have new messages"*
  notification, because that wake-up comes through Google, not WhatsApp. The messages themselves
  can't download until you unblock the app.
- **Calls and SMS** from the phone app are not internet traffic, so they are not affected.
- To keep it always on, set NetBlock as *Always-on VPN* in Android Settings › Network & internet › VPN
  (optional).

## Build it yourself
Every push to `apps/netblock/` is built by GitHub Actions (`.github/workflows/netblock-android.yml`),
which publishes the APK to the release above. Locally: `./gradlew assembleDebug` (needs the Android SDK).
