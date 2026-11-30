# Publishing HuntCam on Google Play

Everything the Play Console asks for, in the order it asks. The store
listing text and graphics are in `fastlane/metadata/android/en-US/`, in
the layout `fastlane supply` reads, so they can also be uploaded with it.

## Already checked

- Target API 36, min API 31: within Play's target level rule.
- The native libraries (libVLC, libc++, androidx graphics) have 16 KB
  aligned segments, as Play requires for apps targeting Android 15+.
- The release key is a 2048-bit RSA key valid until 2054: good as an upload
  key, and as an app signing key should you hand it to Play (it must be
  valid past 2033).
- No R8, so there is no mapping file to upload.

## 1. Developer account

1. Create a developer account at <https://play.google.com/console> (a
   one-off 25 USD fee) and complete the identity verification.
2. A personal account created after 13 November 2023 must run a closed
   test with at least 12 testers opted in for 14 days in a row before it
   can publish to production. Plan for it: see step 7.

## 2. Build the App Bundle

Play takes an Android App Bundle (`.aab`), not an APK. On an x86-64 machine
with the four `HUNTCAM_*` signing properties in `~/.gradle/gradle.properties`
(see the README), the bundle comes out signed:

```
./gradlew bundleRelease
```

It lands at `app/build/outputs/bundle/release/app-release.aab`. Built
without the properties, sign it afterwards with the same key (an App Bundle
is signed with `jarsigner`, not `apksigner`):

```
jarsigner -keystore ~/.keystores/huntcam-release.jks \
    -storepass:env HC_PW -keypass:env HC_PW \
    -sigalg SHA256withRSA -digestalg SHA-256 \
    -signedjar huntcam-YYYY.MM.N.aab app-release.aab huntcam
jarsigner -verify huntcam-YYYY.MM.N.aab
```

`jarsigner` warns that the certificate is self-signed: that is expected.

## 3. Create the app

All apps, Create app:

| Field | Value |
|---|---|
| App name | HuntCam |
| Default language | English (United States) |
| App or game | App |
| Free or paid | Free |

Accept the declarations (Developer Program Policies, US export laws).

## 4. App signing

On the first upload Play asks how to sign the app it delivers. Two choices:

- **Let Google create the key** (simplest). The key above becomes only the
  upload key. Play installs are then signed with Google's key, so a phone
  cannot move between the GitHub APK and the Play version without
  uninstalling first.
- **Use the existing key** ("Export and upload a key from Java keystore").
  Play signs with the same key as the GitHub releases, so both stay
  interchangeable. The console gives a `pepk.jar` and an encryption key;
  run, with the same password environment variable:

  ```
  java -jar pepk.jar --keystore=$HOME/.keystores/huntcam-release.jks \
      --alias=huntcam --output=huntcam-signing-key.zip --include-cert \
      --rsa-aes-encryption --encryption-key-path=encryption_public_key.pem
  ```

  and upload the zip. This hands the private key to Google: decide before
  the first upload, it cannot be changed afterwards.

Whatever the choice, keep `~/.keystores/huntcam-release.jks` and its
passwords backed up: they are needed for every update.

## 5. Store listing

Grow users, Store presence, Main store listing. Copy from
`fastlane/metadata/android/en-US/`:

| Field | File | Limit |
|---|---|---|
| App name | `title.txt` | 30 |
| Short description | `short_description.txt` | 80 |
| Full description | `full_description.txt` | 4000 |
| App icon | `images/icon.png` (512 x 512, 32-bit PNG) | |
| Feature graphic | `images/featureGraphic.png` (1024 x 500) | |
| Phone screenshots | `images/phoneScreenshots/1.png` to `6.png` (1080 x 1920) | 2 to 8 |

Store settings:

| Field | Value |
|---|---|
| Category | Tools |
| Tags | Camera, Photography, Tools (pick the closest offered) |
| Email | the address users may write to (required, shown publicly) |
| Website | https://github.com/renaudallard/huntcam |

The graphics are made from `docs/banner.svg`'s design and the README
screenshots; the WT09 picture is the robin clip. Other languages can be
added later from the same files, one folder per locale.

## 6. App content

Policy and programs, App content. Each section:

**Privacy policy**:
`https://github.com/renaudallard/huntcam/blob/main/docs/PRIVACY.md`
(push `docs/PRIVACY.md` first).

**Ads**: No, the app contains no ads.

**App access**: All or some functionality is restricted. Add instructions
for the reviewers:

> HuntCam needs a physical trail camera (Wildlife Cam or TrailCam Go
> models, for example WOLFANG WT03S or WT09): it talks to the camera over
> Bluetooth and the camera's own Wi-Fi. There is no account and no login.
> Without a camera, the home screen, Add Device (which scans and finds
> nothing), the menu's Help, About, Saved on the phone, Export and Import
> can be tried.

**Content rating**: start the IARC questionnaire, category "Utility,
Productivity, Communication, or Other". Answer No to
every question: no violence, sexual content, language, controlled
substances, gambling, user interaction or shared content, no location
sharing, no digital purchases. The result is the lowest rating everywhere.

**Target audience and content**: 18 and over only (the app is about
hunting cameras and is not designed for children). Not appealing to
children: confirm.

**News app**: No.

**COVID-19 apps**: not one.

**Data safety**:

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | No |
| Is all user data encrypted in transit? | not asked once the answer above is No |
| Account creation | the app does not create accounts |

Why No is right: nothing leaves the phone except what the user shares
through Android's share sheet (a photo, a video, the camera list, the log),
which Play does not count as collection or sharing. The location permission
only lets Android show the Wi-Fi network name; no location is read or kept.

**Government apps**: No. **Financial features**: none. **Health**: none.

**Foreground service permissions**: Play asks why the app uses
`FOREGROUND_SERVICE_CONNECTED_DEVICE`. Choose "Connected device" and write:

> While the user records the camera's live video on the phone, saves or
> deletes files on the camera's card, keeps night view on, or updates the
> camera's firmware, HuntCam keeps its Bluetooth and Wi-Fi link to the
> trail camera open with a foreground service, so the work goes on if the
> user switches apps. The service stops as soon as that work ends. Without
> it Android cuts a background app off the network after a few seconds and
> the transfer to the camera fails.

It also asks for a video link (YouTube, unlisted is fine) showing the
feature: record the phone screen while starting a recording in Live view,
pressing Home, coming back after 30 seconds and stopping it, with the
"Keeping the camera link" notification visible. HuntCam does not ask for
the notification permission, so on Android 13+ allow notifications for it
first (Settings, Apps, HuntCam, Notifications); otherwise the service only
shows in the quick settings list of active apps.

**Location**: HuntCam only asks for location while in use (never in the
background), so no location declaration is needed. If the console asks,
the reason is in the privacy policy: reading the Wi-Fi network name on
Android 13+ after the user joined the camera's network by hand.

## 7. Testing tracks

1. **Internal testing** (optional, instant): Test and release, Testing,
   Internal testing, create a release, upload the `.aab`, add yourself as a
   tester, install from the opt-in link.
2. **Closed testing** (required first for new personal accounts): create a
   track, add at least 12 testers (an email list or a Google Group), upload
   the same `.aab`, roll out. The testers must opt in through the link and
   stay opted in for 14 days in a row.
3. After the 14 days the console offers to apply for production access;
   answer its questions about the test.

Release notes for each release: `changelogs/<versionCode>.txt`
(`10.txt` for 2026.11.1).

## 8. Production

Test and release, Production, Create new release: upload the `.aab`, paste
the release notes, choose the countries (Countries/regions: all, or a
selection), Review release, Start rollout. The first review usually takes a
few days; later updates hours to a couple of days.

## Later updates

1. Bump `versionCode` (Play refuses a code it has seen) and `versionName`
   (`YYYY.MM.N`, N from 0 within the month).
2. `./gradlew bundleRelease`, signed as in step 2.
3. Add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
4. Upload the `.aab` to the production track (or a test track first) with
   those notes.

With fastlane installed and a Play service account JSON key
(Setup, API access), step 4 and the listing can also be sent from the
repository: `fastlane supply --aab huntcam-YYYY.MM.N.aab --json_key key.json
--package_name it.allard.huntcam`.
