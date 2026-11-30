# HuntCam privacy policy

Effective 30 November 2026.

HuntCam is an Android app that talks to trail cameras directly, over
Bluetooth and the camera's own Wi-Fi. It has no account, no server, no
analytics and no advertising. Nothing HuntCam handles is sent to the
developer or to anyone else.

## What stays on the phone

- **Remembered cameras**: name, Bluetooth address, model, firmware and the
  last known battery, card and temperature, plus a small picture from the
  last live view, so the home screen can show them.
- **Camera codes, passwords and Wi-Fi details**: a Wildlife Cam camera's
  access code, a TrailCam Go camera's password when it is not the default,
  and its access point details, so you are not asked again and the next
  connection is quicker. They never leave the phone.
- **Which files you saved** from each camera, to mark them in its gallery.
- **Photos and videos you save**: in `Pictures/HuntCam` and
  `Movies/HuntCam`, like any other picture on the phone.
- **A log of what HuntCam does with cameras**, for troubleshooting, in the
  app's own storage. Passwords, codes, Wi-Fi passphrases and the camera's
  location are starred out in it.

Uninstalling HuntCam deletes all of this except the photos and videos you
saved.

## Permissions

- **Bluetooth (scan and connect)**: to find cameras nearby and wake them.
  HuntCam declares that it does not use Bluetooth scans for location.
- **Nearby Wi-Fi devices** (Android 13 and later), **location** (Android
  12): to join the camera's own Wi-Fi network.
- **Location** (Android 13 and later): only asked when a connection failed
  and you joined the camera's network by hand in Android's settings. Android
  hides the name of the network the phone is on from apps without it, so
  HuntCam cannot otherwise tell it is on the camera's network. HuntCam never
  reads or stores where the phone is.
- **Network and Wi-Fi state, Internet**: to talk to the camera over its
  Wi-Fi.
- **Foreground service**: to keep the link to the camera while a recording,
  a save, a delete or a firmware update goes on with HuntCam in the
  background. Android shows a notification meanwhile.

## Sharing

HuntCam shares nothing by itself. When you choose to share a photo, a
video, the list of your cameras (export) or the log, Android's share sheet
sends it where you pick.

## Children

HuntCam is not meant for children and does not knowingly handle their data.

## Changes and contact

Changes to this policy are published in this file, with the date above.
Questions: open an issue at <https://github.com/renaudallard/huntcam/issues>.
