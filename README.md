<p align="center">
  <img src="docs/banner.svg" alt="HuntCam: one Android app for Wildlife Cam and TrailCam Go trail cameras" width="880">
</p>

<p align="center">
  <a href="https://github.com/renaudallard/huntcam/releases/latest"><img src="https://img.shields.io/github/v/release/renaudallard/huntcam?label=Download%20APK&logo=android&logoColor=white&color=3DDC84" alt="Download the latest APK"></a>
  <a href="https://github.com/renaudallard/huntcam/releases"><img src="https://img.shields.io/github/downloads/renaudallard/huntcam/total?label=downloads&logo=github&logoColor=white&color=2C3E50" alt="Total downloads"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-BSD%202--Clause-blue.svg" alt="BSD 2-Clause license"></a>
  <img src="https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white" alt="Android 12 or newer">
  <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.2">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-2C3E50" alt="arm64-v8a">
  <a href="https://www.paypal.me/RenaudAllard"><img src="https://img.shields.io/badge/PayPal-Donate-blue.svg?logo=paypal&logoColor=white" alt="Donate with PayPal"></a>
</p>

One Android app for trail cameras that otherwise each need their own
vendor app: **live view**, a **night view** that lights the IR,
**gallery** with downloads, **status** and every **setting** the
vendor app offers. HuntCam talks to the cameras itself, over Bluetooth
LE and the camera's own Wi-Fi: no account, no cloud, no vendor library.

> [!NOTE]
> An independent project, not affiliated with WOLFANG or the makers of
> Wildlife Cam and TrailCam Go. The protocols were worked out from what
> the vendor apps do; see `docs/`.

**Contents**: [Screenshots](#screenshots) · [Cameras](#cameras) ·
[Features](#features) · [TrailCam Go cameras](#trailcam-go-cameras) ·
[Logs](#logs) · [Permissions](#permissions) · [Build](#build) ·
[Layout](#layout) · [License](#license)

## Screenshots

<p align="center">
  <img src="docs/screenshots/home.png" width="16%" alt="Home: the remembered cameras with their last known state">
  <img src="docs/screenshots/live.png" width="16%" alt="Live view with night view on">
  <img src="docs/screenshots/gallery.png" width="16%" alt="Gallery of the camera's files by day">
  <img src="docs/screenshots/viewer.png" width="16%" alt="A robin in a video played back from the camera">
  <img src="docs/screenshots/status.png" width="16%" alt="Camera status">
  <img src="docs/screenshots/settings.png" width="16%" alt="Camera settings">
</p>

<p align="center"><sub>Home · live view with night view on · gallery · a WT09 video played back · status · settings. All but the video on a WOLFANG WT03S.</sub></p>

## Cameras

| Brand | Vendor app | Tested on | Status |
|---|---|---|---|
| Wildlife Cam | WILDLIFE CAM (`com.jght.jgcam`) | WOLFANG WT03S | wake over BLE, join Wi-Fi, live view, night view, photo, video, file list with capture times, download, delete, settings, battery, temperature |
| TrailCam Go | TrailCam Go (`com.xlink.trailcamgo`) | WOLFANG WT09 | wake over BLE, join Wi-Fi, live view, photo, video, file list, thumbnails, download (videos through playback), delete, battery, temperature; settings, live sound, codes and firmware update not tried on a camera yet |

Cameras are recognized by their advertised Bluetooth name or, for
TrailCam Go ones, their advertised service and manufacturer data.

## Features

### Connecting

- HuntCam reads the camera's Wi-Fi credentials over BLE, the camera
  starts its access point and Android asks to join it. The whole app is
  then bound to that network.
- The camera clock is set from the phone on each connection.
- A link that drops is joined again by itself. When the phone cannot
  join, the failure screen gives the network name and password to join
  it by hand (from Android 13 HuntCam then needs the location
  permission to see that the phone is on that network).
- Leaving the camera screen, after a confirmation, turns the camera's
  Wi-Fi off, or **keeps it connected** while the home screen shows.

### Home screen

- Each remembered camera has a card with what HuntCam knew of it at the
  last connection, and shortcuts straight to **Live view**, **Gallery**
  or **Settings**.
- A new camera can be named before its first connection; a remembered
  one can be renamed on the phone.
- **Search** and **sort** by name or last connection, **export** the
  cameras to a file and **import** them back (codes and passwords are
  not in it).
- The menu lists the files **saved on the phone**, to open, share or
  delete, and has connection **help**, an about page and a way to
  **share the log**.

### Live view

- **Pinch to zoom**, double tap for the whole picture, full screen.
- **Snap** and **record**; on Wildlife cameras, **Photo** and **Video**
  buttons switch the camera's mode, and the record button and timer
  follow the camera, which stops by itself at its set length.
- **Night view**: Wildlife cameras light their IR only while they
  record, so night view records for as long as it shows, then deletes
  the clips it made.
- Live view pauses while the app is in the background.

### Gallery

- The camera's files in a grid by day, or **by card folder**; chips
  filter photos or videos, and files already saved carry a mark.
- TrailCam Go cameras list their files **a page at a time**, more as you
  scroll; until the end, filters, folders and counts cover the files
  loaded so far.
- A tap opens a file full screen to view or play it, **pinch to zoom**
  on photos and videos alike; swipe or the arrows for the next one.
- A long press selects several to **save** or **delete** at once, both
  with progress and a way to stop; with every file on the card
  listed and selected, delete can **format the card** instead.
- Saved files go to `Pictures/HuntCam` and `Movies/HuntCam`.

### Status and settings

- Model, firmware, **battery** (and the spare one on TrailCam Go
  cameras that take two), how full the **card** is, or that it is
  missing or unreadable, and **temperature**. Wildlife cameras only
  print their temperature on the picture, so it is read from live view.
- **Settings** lists what the camera's own app offers, greying out what
  the current mode makes pointless; formatting the card and restoring
  defaults ask first.
- On TrailCam Go cameras the screen **unlock code** and the app
  **access password** can be set, typed twice after a warning: a
  forgotten one takes a factory reset. Wildlife cameras offer no way to
  set their access code.
- TrailCam Go cameras that take firmware over Wi-Fi get a **firmware
  update** from a file on the phone (the WT09 does not, so it is
  untried).
- A low camera battery, or one about to give out, shows as a message.

### Languages

English, Czech, Dutch, French, German, Italian, Japanese, Polish,
Portuguese, Russian, Simplified Chinese, Slovak, Spanish and Turkish,
following the phone's language or the one chosen for it in Android's
app settings.

## TrailCam Go cameras

These cameras speak the CS2 PPPP peer to peer protocol carrying
TrailCam Go's ArLink messages, which TrailCam Go does in a native
library. HuntCam implements the protocol itself, so TrailCam Go is not
needed; `docs/arlink-protocol.md` describes it. HuntCam logs in with the
default password, admin; if it was changed in TrailCam Go, HuntCam asks
for it once and remembers it for that camera. As in TrailCam Go, snap
and record keep what live view shows: the picture goes to
`Pictures/HuntCam`, the live stream to `Movies/HuntCam`; a recording
goes on in other tabs and in the background. A Sound
button plays the camera's live sound. The camera sends saved videos by
playing them back, so they are saved as MP4, AVI ones included.

## Logs

The app keeps a log of everything it does with cameras: every BLE
device heard while scanning, the BLE exchange (Wi-Fi passphrases and
access codes are starred out), the Wi-Fi join, each HTTP request and
live view events. It is meant for field tests: share it from the home
screen's menu, or read it back over adb:

```
adb shell cat /sdcard/Android/data/it.allard.huntcam/files/huntcam.log
```

The debug build writes under `it.allard.huntcam.debug` instead. Past
5 MB the log moves to `huntcam.log.1`, replacing the previous one.

## Permissions

| Permission | Why |
|---|---|
| Bluetooth scan and connect | find and wake cameras |
| Nearby Wi-Fi devices (Android 13+), location (Android 12) | join the camera access point |
| Location (Android 13+, only asked on the failure screen) | recognize a camera network joined by hand in Android's settings |
| Network and Wi-Fi state | request and bind the camera network |
| Internet | talk to the camera over HTTP |
| Foreground service (connected device) | keep the camera link while recording, saving, deleting or updating firmware with HuntCam in the background |

Once they were refused for good, Android shows no dialog any more: the
Grant access button then opens the app's settings page.

The camera only speaks plain HTTP, so cleartext traffic is allowed.

## Build

| Requirement | Version |
|---|---|
| JDK | 17 or newer |
| Android SDK | platform 36, build-tools 36.0.0 |
| Gradle | 9.8 (wrapper) |
| Android Gradle Plugin | 9.4.1 |

```
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

The APK lands at `app/build/outputs/apk/debug/huntcam-YYYY.MM.N.apk`:
versions are the year, the month and the release within that month. The
debug build uses the application id `it.allard.huntcam.debug`.

`./gradlew assembleRelease` builds
`app/build/outputs/apk/release/huntcam-YYYY.MM.N.apk`, signed when these
Gradle properties are set (typically in `~/.gradle/gradle.properties`),
unsigned otherwise:

```
HUNTCAM_KEYSTORE_PATH=/path/to/huntcam-release.jks
HUNTCAM_KEYSTORE_PASSWORD=...
HUNTCAM_KEY_ALIAS=...
HUNTCAM_KEY_PASSWORD=...
```

For Google Play, `./gradlew bundleRelease` builds the App Bundle, signed
the same way; `docs/play-store.md` walks through the Play Console, with the
store listing in `fastlane/metadata/android/` and the privacy policy in
`docs/PRIVACY.md`.

Resource processing needs an x86-64 machine: the `aapt2` AGP downloads
is an x86-64 binary, and Debian's arm64 one is too old for platform 36.

Only `arm64-v8a` is packaged. Live view uses libVLC 3.7.8, the player the
Wildlife app uses, which makes the APK large.

## Layout

```
app/src/main/java/it/allard/huntcam/
  camera/    brand neutral: Camera interface and settings model, BLE
             scanner and GATT link, Wi-Fi join, EXIF reader, MP4 writer,
             AAC player
  wildlife/  Wildlife Cam driver: protocol, HTTP client, settings,
             temperature reader for the live picture
  trailcam/  TrailCam Go driver: BLE wake, PPPP and ArLink protocol,
             settings
  ui/        Compose screens, VLC and MediaCodec live views
docs/        protocol notes taken from the vendor apps, privacy policy,
             Play Store guide, README pictures
fastlane/    Play Store listing: texts, icon, feature graphic, screenshots
tools/       osd_learn.py, which learns the glyphs of the temperature a
             Wildlife camera prints on its live picture
```

## License

BSD 2-Clause, see `LICENSE`. libVLC is LGPL 2.1.
