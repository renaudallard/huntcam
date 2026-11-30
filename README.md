# HuntCam

One Android app for trail cameras that otherwise each need their own
vendor app.

## Status

Early. The protocol code follows what the vendor apps do (see `docs/`).

| Brand | Vendor app | Status |
|---|---|---|
| Wildlife Cam | WILDLIFE CAM (`com.jght.jgcam`) | works on a WOLFANG WT03S: wake over BLE, join Wi-Fi, live view, photo, video, file list with capture times, download, delete, settings, battery, temperature |
| TrailCam Go | TrailCam Go (`com.xlink.trailcamgo`) | works on a WOLFANG WT09: wake over BLE, join Wi-Fi, live view, photo, video, file list, thumbnails, download (videos through playback), delete, battery, temperature; settings and live sound not tried on a camera yet |

## How it works

1. Scan over BLE. Cameras are recognized by their advertised name or,
   for TrailCam Go ones, their advertised service and manufacturer data.
2. Connect: the app reads the camera's Wi-Fi credentials over BLE, the
   camera starts its access point, and Android shows its dialog to join
   it. The whole app is then bound to that network. A new camera can be
   named before its first connection. A remembered camera
   can be renamed on the phone from its card's menu, which also shows
   what HuntCam knew of it at the last connection. The list can be
   searched and sorted by name or by last connection, and exported to a
   file or imported from one (codes and passwords are not in it).
3. The camera clock is set from the phone, then live view starts. It
   pauses while the app is in the background.
4. The camera screen has four tabs, as in TrailCam Go: Live view
   (pinch to zoom; photo or video mode on Wildlife cameras, record,
   snap, full screen;
   the record button and timer follow the camera, which stops by itself
   at its set length; night view, since Wildlife cameras light their IR
   only while they record: it records for as long as it shows, then
   deletes the clips it made), Gallery, Status (model, firmware,
   battery, and the spare one on TrailCam Go cameras that take two,
   storage with how full the card is, or that it is missing or
   unreadable, temperature; Wildlife cameras only print their
   temperature on the picture, so it is read from live view) and
   Settings. The gallery shows the camera's files in a grid by day; a
   tap opens one full screen to view or play it, pinch to zoom on photos
   and videos alike (swipe or the arrows for the next one), a long press selects
   several to save or delete at once, both with progress and a way to stop;
   with every file selected, delete can format the card instead. Chips filter photos or videos or group by card folder, and
   files already saved to the phone carry a mark. Settings lists what the camera's
   own app offers, greying out what the current mode makes pointless;
   formatting the card and restoring defaults ask first. On TrailCam Go
   cameras the screen unlock code and the app access password can be
   set, typed twice after a warning: a forgotten one takes a factory
   reset. Wildlife cameras offer no way to set their access code.
   TrailCam Go cameras that take firmware over Wi-Fi get a firmware
   update from a file on the phone (the WT09 does not, so it is untried). A
   low camera battery, or one about to give out, shows as a message.
5. Leaving the camera screen, after a confirmation, turns the camera's
   Wi-Fi off, or keeps the camera connected while the home screen shows;
   its card then has Disconnect. Card shortcuts open a camera straight on
   Live view, Gallery or Settings. A link that drops is joined again by itself; when the
   phone cannot join a camera's Wi-Fi, the failure screen gives its name
   and password to join it by hand (from Android 13 HuntCam then needs
   the location permission to see that the phone is on that network).

HuntCam speaks English, Czech, Dutch, French, German, Italian,
Japanese, Polish, Portuguese, Russian, Simplified Chinese, Slovak,
Spanish and Turkish, following the phone's language or the one chosen
for it in Android's app settings.

Saved files go to `Pictures/HuntCam` and `Movies/HuntCam`; the home
screen's menu lists them to open, share or delete. The same menu has
connection help, an about page and a way to share the log.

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

The APK lands at `app/build/outputs/apk/debug/huntcam-X.Y.Z.apk`. The
debug build uses the application id `it.allard.huntcam.debug`.

`./gradlew assembleRelease` builds
`app/build/outputs/apk/release/huntcam-X.Y.Z.apk`, signed when these
Gradle properties are set (typically in `~/.gradle/gradle.properties`),
unsigned otherwise:

```
HUNTCAM_KEYSTORE_PATH=/path/to/huntcam-release.jks
HUNTCAM_KEYSTORE_PASSWORD=...
HUNTCAM_KEY_ALIAS=...
HUNTCAM_KEY_PASSWORD=...
```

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
docs/        protocol notes taken from the vendor apps
tools/       osd_learn.py, which learns the glyphs of the temperature a
             Wildlife camera prints on its live picture
```

## License

BSD 2-Clause, see `LICENSE`. libVLC is LGPL 2.1.
