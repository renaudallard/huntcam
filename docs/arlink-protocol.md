# TrailCam Go ArLink protocol

Taken from TrailCam Go 2.10.12 (`com.xlink.trailcamgo`), decompiled with
jadx 1.5.7. Obfuscated class names are from that build and will change in
other versions.

## Wire protocol

TrailCam Go speaks to its cameras through its native library,
`libArLink.so`: the CS2 PPPP peer to peer protocol, carrying xlink's
ArLink messages. HuntCam implements both in Kotlin (`trailcam/Pppp.kt`,
`trailcam/ArLinkWire.kt`, `trailcam/ArLink.kt`). This was worked out from
a decompilation of the library and checked against a WT09.

### PPPP on the LAN

Every datagram is `F1`, a type byte and the payload length (u16 big
endian). Nothing is encrypted: Wi-Fi cameras use no P2P key.

1. The phone broadcasts LAN_SEARCH (`F1 30 00 00`) to UDP port 32108
   every 100 ms, on each interface's broadcast address and on
   255.255.255.255.
2. The camera (192.168.43.1 on its own access point) answers from its
   session port with PUNCH_PKT (type `41`), whose 20 byte payload is its
   device id: prefix (8 bytes, NUL padded), serial (u32 big endian),
   check code (8 bytes). Wi-Fi cameras all use `LBCS-000000-CCCJJ`:
   `F1 41 00 14 4C 42 43 53 00 00 00 00 00 00 00 00 43 43 43 4A 4A 00 00 00`.
3. The phone sends the same PUNCH_PKT back to that address; the camera
   confirms with P2P_RDY (type `42`, same payload), a few times.
4. The camera then sends `ACK` (3 bytes) on channel 0.

Data goes in DRW packets (type `D0`): `D1`, channel (0 to 7), sequence
number (u16 big endian), at most 1024 bytes. Each channel is a byte
stream in each direction with its own sequence from 0. DRW_ACK (type
`D1`) lists what arrived: `D1`, channel, count (u16, under 82), then the
sequence numbers. Every DRW is acknowledged, repeats included, within
10 ms or as soon as 17 are pending. ALIVE (`E0`) goes out after a second
without traffic and is answered with `E1`; about 7 s of silence ends the
session. CLOSE (`F0`) is sent once. Each side also sends
`F1 D1 00 06 D1 07 00 01 AA AA` once at the start, which lets the other
use a larger send window.

### ArLink messages

Each message starts with `ARTEMIS\0` and three u32 little endian
fields: message id, sequence number, payload length.

| Channel | Message id | Content |
|---|---|---|
| 0 | 2, 3 | JSON commands and their replies |
| 1 | 0 | live frames |
| 2 | 4 | played back frames |
| 3 | 5 | file downloads |
| 4 | 8 | thumbnails |
| 6 | 9 | events, plain NUL terminated JSON |

Commands and replies are AES-128-CBC with the key `xs38nul7cqf7m1va`
and a zero IV, zero padded to 16 bytes, then base64 followed by a NUL.
A WT09 pads its replies with more zeros after that NUL. A reply carries
the sequence number of its command. `result` 0 means success; for 771
`pbCmdRet` stands in when `result` is missing.

Login is the first command, sent by the client itself:
`{"cmdId":0,"usrName":"admin","password":"...","needVideo":0,"needAudio":0,"utcTime":<local seconds>,"supportHeartBeat":true}`.
Its reply `result` is 0 when accepted and -1 for a wrong password; its
`token` is added as `"token"` to every later command. After login the
client sends `{"cmdId":525}` every 3 s, sequence numbers from 65537,
without the token.

Live and played back frames have a 0x80 byte header (offsets from the
start of the message): frame number (u64) at 0x14, timestamp (i64,
microseconds live, milliseconds when played back) at 0x1c, video length
at 0x24, audio length at 0x28, keyframe flag at 0x2c, width at 0x30,
height at 0x34, frame type at 0x3c (2 start, 3 seek, 4 end of a
playback), playback session at 0x44, encrypted flag (byte) at 0x48,
H.265 flag (byte) at 0x49, a copy of the last 4 media bytes at 0x56,
whether to check that copy (byte) at 0x5a, seek number at 0x5b. Video
then audio follow at 0x80. The first 96 bytes of every 4 KiB of media
are AES-CBC encrypted with the same key, each with a fresh zero IV; live
frames are always encrypted.

Thumbnails and downloads have a 0x5c byte header: device id (32 bytes)
at 0x14, dirNum (u16) at 0x34, mediaNum (u16) at 0x36, size (u32) at
0x38. A thumbnail has the media id at 0x3c. A download repeats its last
8 bytes at 0x3c and has the media id at 0x44, the chunk count at 0x48
and the chunk index at 0x49 (bytes). A WT09 sends a 1.8 MB photo as one
message.

## Commands

Every command is a JSON object with a `cmdId` field. Most replies also
carry a command specific result field (`cmdRet`, `delRet`, `formatRet`,
...).

### Device

| cmdId | Name | Request fields | Reply fields |
|---|---|---|---|
| 512 | get device info | none | see below |
| 513 | set device info | any subset of the fields below | |
| 514 | change the login password | `oldPsw`, `newPsw` (`admin` turns it off) | `changePswRet` (0 done) |
| 517 | factory reset | none | |
| 518 | format SD card | none | `formatRet`, `sdTotalMB`, `sdFreeMB` |
| 1293 | start a firmware update | none | `cmdRet`: 0 go, -1 no SD card, -2 battery low, -3 card full |
| 1294 | abort a firmware update | `otaStatus: -1` | |

512 reply fields: `devId`, `fwVerName`, `fwVerCode`, `bleVerName`,
`bleVerCode`, `modelName`, `subModelName`, `customName`, `productName`,
`pwrFreq`, `timeUTC`, `timeZoneOffset`, `timeDst`, `batPercent`,
`emergencyBatPercent`, `batType`, `curBatType`, `isCharging`,
`isSolarCharging`, `temperature`, `sdTotalMB`, `sdFreeMB`,
`sdCardFormatErr`, `workMode`, `cameraWorkMode`, `timelapseInterval`,
`timelapseFps`, `shootMode`, `picResolution`, `continuousShootCnt`,
`videoResolution`, `videoFps`, `recordDuration`, `maxrecduration`,
`recordAudio`, `recordMode`, `dateFormat`, `timeFormat`, `languageCode`,
`workTimeOnOff`, `workTimeStartHour`, `workTimeStartMin`,
`workTimeEndHour`, `workTimeEndMin`, `workDate`, `pirSens`,
`pirCoolingTime`, `sidePirOnOff`, `enableAiFilter`,
`detectionAreaVertex[0-3][XY]`, `secureCodeOnOff`, `secureCode[0-3]`,
`charsecureCode[0-3]`, `spkVol`, `micVol`, `infraRedLum`,
`fillLightLedType`, `starlightNightVision`, `evComp`, `osdInfoEnable`,
`WiFiLedEnable`, `NeedWiFiLed`, `AppConnectScreenEnable`, `screenType`,
`wifiSocType`, `longitude`, `latitude`, `rtcStatus`, `rtcTime`, `bleMac`,
`iccid`, `imei`, `4gSignalPercent`, `4gSignalRsrp`, `motionRectOSDOnOff`,
`PTZAutoTraceOnOff`, `panMaxAngle`, `panCurAngle`, `tiltMaxAngle`,
`tiltCurAngle`, plus a capability object with `languages[].langCode`,
`imgResolutions[]`, `videoResolutions[]` and `support*` booleans.

`batType` 3 means a main and a spare battery: `batPercent` is the main
one, `emergencyBatPercent` the spare (over 100 when none is in), and
`curBatType` 2 means the camera runs on the main one. `sdFreeMB` and
`sdTotalMB` both -1 mean no card; `sdCardFormatErr` 1 an unreadable one.

513 uses the same names, except time is sent as `utcTime` and `timeZone`.

### Live view and audio

| cmdId | Name | Request fields |
|---|---|---|
| 258 | start live AV | `videoResolution` (optional) |
| 259 | stop live AV | none |
| 260 | start receiving audio | none |
| 261 | stop receiving audio | none |
| 256 | start talk (phone to camera) | none |
| 257 | stop talk | none |
| 523 | change stream | `streamType` (used on 4G live view) |

A WT09 acts on 260 and 261 but sends no reply to either: the AAC simply
starts or stops coming in the live frames.

Frames arrive on channel 1.

### Capture

| cmdId | Name | Request fields |
|---|---|---|
| 641 | take photo | none |
| 643 | start recording | `recordFileDurationS` (app sends 60) |
| 644 | stop recording | none |

### Media on SD card

Files are addressed by `fileType`, `dirNum`, `mediaNum`.

| cmdId | Name | Request fields | Reply fields |
|---|---|---|---|
| 768 | list media | see below | `getMediaListRet`, `mediaFiles[]`, `totalCount`, `hasMore`, ... |
| 772 | get thumbnails | `thumbnailReqs[] {fileType, dirNum, mediaNum}` | data on channel 4 |
| 1285 | download files | `downloadReqs[] {fileType, dirNum, mediaNum}` | data on channel 3 |
| 773 | delete file | `fileType`, `dirNum`, `mediaNum` | `delRet` |

768 request, by `queryType` (`LIST` if omitted):

* `LIST`: `itemCntPerPage` (1 to 40), `pageNo`
* `CATEGORY_OVERVIEW`: `datePageNo`, `datePageSize` (1 to 128), `yearMonth`
* `CATEGORY_OVERVIEW_ALL`: `maxBucketPerPkg`
* `CATEGORY_HOURLY`: no hour field allowed in the filter
* optional `filter`: `dates[]`, `temperatureRanges[] {minInclusiveCelsius,
  maxExclusiveCelsius}`, `moonPhases[]`, `detectionTypes[]`, `hour`

`mediaFiles[]` entries carry `fileType`, `mediaDirNum`, `mediaNum`,
`mediaId`, `mediaTime`, `durationMs`, `temperatureCelsius`. Category
replies use `dateBuckets`, `hours[].typeCounts`, `temperatureBuckets`,
`moonPhaseBuckets`.

### Playback of recorded video

| cmdId | Name | Request fields | Reply fields |
|---|---|---|---|
| 769 | start playback | `fileType`, `dirNum`, `mediaNum`, `sessionNo` | `startPbRet`, `videoWidth`, `videoHeight`, `totalFrame`, `totalTime` |
| 770 | stop playback | none | |
| 771 | playback control | `pbCmd` (0 seek, 1 pause, 2 resume), `seekTime` and `seekSeq` for seek, `seq` | `pbCmdRet`, `seekActualTime`, `seekSeq` |

Frames arrive on channel 2.

### PTZ models

| cmdId | Name | Request fields |
|---|---|---|
| 1025 | motor control | `MotorCtrl`: `UpStart`, `UpStop`, `DownStart`, `DownStop`, `LeftStart`, `LeftStop`, `RightStart`, `RightStop`; or `MotorCalibration: "calibrate"`; or `MotorCtrl: "View360Location"` with `locationX`, `locationY` |
| 1026 | 360 snapshot | `MotorCtrl: "View360Snap"` |

Reply: `cmdRet`.

### Factory test (Test4gDeviceActivity)

1281 (sleep), 1288 (`mode`), 1289, 1290, 1291, 1292. Only used by the
4G test screen and not needed by a normal client.

### Settings

TrailCam Go builds its settings from the 512 reply: the `capability`
lists (`imgResolutions`, `videoResolutions`, `languages`) and `support*`
flags decide what is offered. A change goes out as 513 with only the
changed field (the work hours as `workTimeStartHour`/`workTimeStartMin`
and `workTimeEndHour`/`workTimeEndMin`); on some screens TrailCam Go
sends back the whole 512 reply instead, which carries `utcTime` and
would set the camera clock back, so HuntCam never does. Notes:

* `osdInfoEnable`, `WiFiLedEnable`, `AppConnectScreenEnable` and
  `starlightNightVision` arrive as booleans and are written as 0/1.
* `recordMode` 0 means loop recording on.
* `recordDuration` is 5 to 59 s, then whole minutes up to 10 (5 when
  `customName` is `FuKe`, as on the WT09; 3 for `HDKing`).
* Setting the clock sends only `utcTime`, local seconds.
* 518 formats (success when `formatRet` is 0), 517 restores the factory
  settings.
* 514 changes the login password (`oldPsw`, `newPsw`, reply
  `changePswRet` 0) and 513 `securityCodeOnOff` with `secureCode0..3`
  (digits) or `charsecureCode0..3` (one character each) sets the camera's
  screen lock. HuntCam offers both, typed twice after a warning; the 512
  reply carries the code, so the log stars it out.
* With its app password off, a WT09 takes any login password.

## Events

Events carry `evtId`:

| evtId | Meaning |
|---|---|
| 2 | battery percent changed (`percent`) |
| 3 | camera will power off soon (battery) |
| 4 | battery low |
| 6 | OTA progress (`progressPercent`) |
| 100 | PTZ motor at limit |
| 101 | PTZ calibration finished |

## Connecting a Wi-Fi camera

Implemented in `app/src/main/java/it/allard/huntcam/trailcam/`, verified
on a WOLFANG WT09 (firmware `WOLFANG WT09 V2.1.0.2-D`, model `E330WHB`).

### Scan

Service UUID `00008801-0000-1000-8000-00805f9b34fb` and manufacturer
data ID 6535 (0x1987), at least 8 bytes. Bytes 0 to 5 are the camera MAC,
bytes 6 and 7 a big endian product id; 4096 and up are cellular cameras.
A WT09 advertises as `TC100_` and the last two bytes of its MAC; with
MAC 02:11:22:33:44:55, the data is `021122334455015e021122334455015e`,
product 350.

### BLE wake

Service 8801: notifications on `00000003-...`, writes (with response)
on `00000002-...`. The app only calls `setCharacteristicNotification`;
writing the 0x2902 descriptor as well does no harm.

Messages both ways: `13 57`, message id (u16 LE), body length (u32 LE, at
most 512), body. No checksum, no encryption. Notifications are at most
20 bytes and get reassembled.

The only command: message 1 with no body, `13 57 01 00 00 00 00 00`,
always written as 20 bytes (zero padded). The camera answers message 1
with JSON about 7 s later:

```
{"ret":0,"ssid":"TrailCam_XXXX","bssid":"xx:xx:xx:xx:xx:xx","pwd":"..."}
```

`ret` -1 battery low, -2 Wi-Fi failed, -4 powered off. The app waits
20 s and retries once, then falls back to Wi-Fi details cached from an
earlier connection. HuntCam does the same, but not after a `ret` refusal.

### Wi-Fi and login

Close BLE, wait 5 s, join the access point with `WifiNetworkSpecifier`
(SSID, BSSID, WPA2 passphrase), bind the process to it. Then find the
camera and log in as above (password `admin` unless changed in TrailCam
Go); TrailCam Go gives up after 15 s. First command `{"cmdId":512}`.
There is no BLE sleep command; disconnecting is a PPPP CLOSE and
unbinding.

On the WT09: join about 14 s, then the PPPP handshake and the login take
0.3 s; `258` answers `{"errorMsg":"Success","result":0,"cmdId":258}`,
then H.264 1280x720 at about 21 fps arrives on channel 1.

### Saving files

Photos come through `1285` as one packet: a 2.9 MB WT09 photo in about
1 s. For a video the camera acknowledges `1285` and sends nothing.
TrailCam Go saves videos by playing them back and writing the frames
into an MP4, and HuntCam does the same with MediaMuxer:

1. `{"cmdId":769,"fileType":1,"dirNum":..,"mediaNum":..,"sessionNo":N}`
   with a fresh random N in 10000..99999; the reply has `startPbRet` (0
   is fine), `totalFrame` and `totalTime` (ms).
2. Frames come on channel 2, those before a start frame (type 2) belong
   to an earlier playback. Video is Annex B with the parameter sets in
   band with keyframes; frames starting `00 00 00 01 01` are dropped by
   the app. Audio is ADTS AAC LC, 16 kHz, mono.
3. A frame of type 4 ends the playback, then `770`.

Playback for saving is not paced: a 7.7 s WT09 clip (193 frames, H.264
1280x720 with AAC) arrived in 1.2 s, a 30 s 4K one (880 frames, 36 MB)
in 9 s.

Paging of `768`: a WT09 sends neither `hasMore` nor `totalCount`.
TrailCam Go asks for no page after an empty one, else follows `hasMore`
(boolean or 0/1), else `totalCount`, else asks again when the page came
back full.

A TC100 (PH960W, firmware 2.3.6.0) sends neither field either: 30 files a
page, newest first, about 1 s for page 0 and 3 to 7 s for older folders,
so over 4 minutes for 1860 files. HuntCam's gallery reads a page at a
time there. Pages are counted from the newest file, so they shift when
files come or go between two requests; see `MediaPager`.

### Firmware update

Only on cameras whose 512 capability has `supportotaupgrade` (not the
WT09, so this was never run on a camera). After 1293 answers `cmdRet`
0, the image goes out on PPPP channel 1 in 20480 byte chunks numbered
from 1, as msgId 10 messages with seq = index - 1, not encrypted:

```
0x14 char[128] "AA_BB_CC", NUL padded
0x94 u32 image size    0x98 u32 index    0x9c u32 total    0xa0 u32 chunk length
0xa4 8 bytes: the chunk's last 8 bytes (shorter chunk: its bytes, then zeros)
0xac 32 zero bytes
0xcc chunk
```

TrailCam Go writes while less than 256 KiB wait in the PPPP buffer and
gives up after 5 s without progress. The camera reports
`{"evtId":6,"progressPercent":N}`; the update is done when everything
was sent and N reached 100, all within 60 s of 1293. Otherwise the app
sends 1294 with `otaStatus` -1 and logs out. Nothing in TrailCam Go
checks the image itself. HuntCam does the same, from a file picked on
the phone instead of a URL.

