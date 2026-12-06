# MediaCard

A floating media controller for Android. When you play a video in **Google Chrome**, a minimal control capsule pops up at the bottom of the screen, so you can scrub, skip back/forward 10 seconds and play/pause with one thumb.

Built with Kotlin + Jetpack Compose. Tested mainly on Google Pixel (Android 14+).

## Download

Grab **`MediaCard.apk`** from the [latest release](https://github.com/AaronShen123/MediaCard/releases/latest), then follow [Install](#install) and [Permissions](#permissions).

## Features

- **Just 4 controls**: draggable seek bar (with current / total time), `-10s`, play/pause, `+10s`
- **Pops up automatically** the moment Chrome starts playing or switches videos (event-driven, no polling)
- **Chrome only**: playback from the YouTube app, Spotify or any other app is ignored
- **Auto-hide**: fades out after 1.8 s without a touch; tap anywhere on the screen to bring it back
- **Gone when you leave**: going home, switching apps, closing the video tab or stopping playback hides it immediately and locks tap-to-wake until Chrome plays again
- **Move and resize freely**: drag the top grabber or the empty space between buttons to put it anywhere; use the bottom-right handle or a two-finger pinch to scale it 0.7x–1.4x
- **Picture-in-Picture docking**: when Chrome goes into PiP, the bar shrinks to the PiP width and docks right under the PiP window
- **Tuck away**: drag the bar off the bottom edge to collapse it into a thin glow bar at the bottom-right; tap the glow bar to expand

## Install

### Option A: download the APK

1. Download `MediaCard.apk` from the [latest release](https://github.com/AaronShen123/MediaCard/releases/latest) on your phone.
2. Open it and install. If Android asks, allow your browser / file manager to "install unknown apps".

Or, with the phone connected over USB (USB debugging on):

```bash
adb install -r MediaCard.apk
```

The release APK is debug-signed, so it can be installed directly and updated in place by later releases.

### Option B: build it yourself

You need **JDK 17** and the **Android SDK** (`platforms;android-34`, `build-tools;34.0.0`, `platform-tools`).

Example setup on macOS with Homebrew:

```bash
brew install openjdk@17
brew install --cask android-commandlinetools

export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools

yes | sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"
```

Build:

```bash
git clone https://github.com/AaronShen123/MediaCard.git
cd MediaCard
./gradlew assembleDebug
```

The APK ends up at `app/build/outputs/apk/debug/app-debug.apk`.

## Permissions

Open the **MediaCard** app. The main screen has a button for each permission:

| # | Permission | What it's for | Required? |
|---|------------|---------------|-----------|
| 1 | Display over other apps | Shows the floating control bar | Yes |
| 2 | Notification access | Detects Chrome's playback state and controls playback | Yes |
| 3 | Accessibility: "MediaCard · PiP docking" | Hides the bar when you leave Chrome; docks it under the PiP window | Recommended |

> **Toggle greyed out?** (Android 13+ restricts apps installed from an APK)
> Go to **Settings → Apps → MediaCard → ⋮ (top-right) → Allow restricted settings**, then come back and turn on #2 and #3.
> The "App info (allow restricted settings)" button on the main screen takes you straight there.

Without #3 the app still works, but it can't tell when you've left Chrome, so the bar won't disappear when you go to the home screen (it still disappears when the video stops or the tab is closed), and PiP docking is off.

### Granting permissions with adb (optional)

With the phone connected over USB you can grant them from your computer:

```bash
PKG=com.mediacard.overlay

# 1. Display over other apps
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow

# Allow restricted settings (sideloaded apps on Android 13+)
adb shell appops set $PKG ACCESS_RESTRICTED_SETTINGS allow

# 2. Notification access
adb shell cmd notification allow_listener $PKG/$PKG.MediaListenerService

# Notification permission (so the standby notification is visible)
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
```

Turn on #3 (the accessibility service) on the phone: **Settings → Accessibility → MediaCard · PiP docking**.

## Usage

1. With the permissions granted, play any video in Chrome. The control bar pops up at the bottom of the screen.
2. It fades out after 1.8 s without a touch; tap anywhere to bring it back.
3. Drag the top grabber or the space between buttons to move it; use the bottom-right handle or pinch to resize.
4. Drag it off the bottom edge to collapse it into the glow bar; tap the glow bar to expand.

The "Show controls now (test)" button on the main screen only does something while Chrome is playing a video.

## Known limitations

- Chrome (`com.android.chrome`) only; other browsers and video apps never trigger it.
- Scrubbing needs the website to support Media Session seeking (YouTube on the web and other major sites do). Live streams have no duration, so the seek bar is disabled and shows `LIVE`.
- The tap that wakes the bar also reaches the page underneath (for example, it also shows YouTube's own web controls).
- While you drag the PiP window around, the bar may only catch up once the PiP window stops moving.
- The frosted-glass background needs cross-window blur; in battery saver it falls back to a solid dark background.

## Privacy

The app has no internet permission and collects no data. Notification access is used only to read media playback state. The accessibility service only reads the PiP window's position and the package name of the foreground app; it never reads on-screen text or anything you type.
