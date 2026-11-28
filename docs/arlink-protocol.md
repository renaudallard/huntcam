# TrailCam Go ArLink protocol

Taken from TrailCam Go 2.10.12 (`com.xlink.trailcamgo`), decompiled with
jadx 1.5.7. Obfuscated class names are from that build and will change in
other versions.

## Native layer

`libArLink.so` (arm64-v8a) wraps the CS2 PPPP P2P SDK. It binds to the
Java class `com/xlink/arlink/ArLinkApi` by name and has no Android package
or signature check. Its only dependencies are liblog, libc++_shared, libc,
libm and libdl.

Native methods:

| Method | Notes |
|---|---|
| `int init()` | |
| `int logIn(String uid, String pwd, int seq, int connType, int localTimeSec, int timeoutS, int a, int b)` | returns a session handle, result comes in `onLoginResult` |
| `int logOut(int handle)` | |
| `int sendCommand(int handle, String json, int len, int seq)` | reply comes in `onCmdResult` with the same seq |
| `int sendTalkData(int handle, byte[] data, int len, int a, int b)` | two-way audio |
| `int sendOtaData(int handle, byte[] data, int, int, int, int, byte[], int)` | firmware upload |
| `int[] YUV420P2ARGB8888(byte[] yuv, int w, int h)` | |
| `String getSdkVersion()` | |
| `setLogPath(String, int)`, `setLogsPath(String)`, `setP2pApiLogPath(String)` | |

Login calls seen:

* Wi-Fi camera: `uid = "LBCS-000000-CCCJJ"`, `pwd = "admin"` (user editable),
  `connType = 1`, `timeoutS = 15`, `a = 0`, `b = 0` (`DevSetupDialog`)
* 4G camera: `uid = p2pUUID`, `pwd = p2pPwd` from the cloud account,
  `connType = 4`, `timeoutS = 30`, `a = 1`, `b = 1`

`a` and `b` are not identified. `localTimeSec` is the phone's local time
in seconds (UTC plus zone and DST offsets).

Static callbacks the library calls by name:

| Callback | JNI signature |
|---|---|
| `onLoginResult(handle, errCode, seq)` | `(III)V` |
| `onCmdResult(handle, errCode, byte[] json, seq)` | `(II[BI)V` |
| `onEvent(handle, byte[] json, seq)` | `(I[BI)V` |
| `onDisconnected(handle)` | `(I)V` |
| `OnVideo_RecvData(handle, data, len, codec, ts, frameType, ?, w, h)` | `(I[BIIJIIII)V` |
| `OnAudio_RecvData(handle, data, len, ?, ts, ?)` | `(I[BIIJI)V` |
| `OnPBVideo_RecvData(...)` | `(I[BIIJIIIIII)V` |
| `OnPBAudio_RecvData(...)` | `(I[BIIJIII)V` |
| `OnPBSeek(handle, pbSession, ts, seq)` | `(IIJI)V` |
| `OnPBEnd(handle, pbSession, reason)` | `(III)V` |
| `OnThumbnail_RecvData(handle, name, ...)` | `(ILjava/lang/String;IIII[B)V` |
| `OnFileDownload_RecvData(handle, name, ...)` | `(ILjava/lang/String;IIII[BII)V` |
| `OnOtaResult(handle, result)` | `(II)V` |

The meaning of the video callback arguments is inferred from how
`widgets/l2` uses them: video is H.264 or H.265 fed to MediaCodec, audio
is AAC at 16 kHz. `errCode -2` on login means wrong password.

## Commands

Every command is a JSON object with a `cmdId` field, sent with
`sendCommand`. Most replies carry a result field (`cmdRet`, `delRet`,
`formatRet`, ...).

### Device

| cmdId | Name | Request fields | Reply fields |
|---|---|---|---|
| 512 | get device info | none | see below |
| 513 | set device info | any subset of the fields below | |
| 514 | change password | `oldPsw`, `newPsw` | `changePswRet` |
| 517 | factory reset | none | |
| 518 | format SD card | none | `formatRet`, `sdTotalMB`, `sdFreeMB` |
| 1293 | start OTA | firmware info | `cmdRet` |
| 1294 | end OTA | `otaStatus: -1` | |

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

Frames arrive in `OnVideo_RecvData` and `OnAudio_RecvData`.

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
| 772 | get thumbnails | `thumbnailReqs[] {fileType, dirNum, mediaNum}` | data in `OnThumbnail_RecvData` |
| 1285 | download files | `downloadReqs[] {fileType, dirNum, mediaNum}` | data in `OnFileDownload_RecvData` |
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

Frames arrive in `OnPBVideo_RecvData` and `OnPBAudio_RecvData`.

### PTZ models

| cmdId | Name | Request fields |
|---|---|---|
| 1025 | motor control | `MotorCtrl`: `UpStart`, `UpStop`, `DownStart`, `DownStop`, `LeftStart`, `LeftStop`, `RightStart`, `RightStop`; or `MotorCalibration: "calibrate"`; or `MotorCtrl: "View360Location"` with `locationX`, `locationY` |
| 1026 | 360 snapshot | `MotorCtrl: "View360Snap"` |

Reply: `cmdRet`.

### Factory test (Test4gDeviceActivity)

1281 (sleep), 1288 (`mode`), 1289, 1290, 1291, 1292. Only used by the
4G test screen and not needed by a normal client.

## Events

`onEvent` delivers JSON with `evtId`:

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
The WT09 advertises as `TC100_66E4` with data
`f4c1561466e4015ef4c1561466e4015e`, product 350.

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
{"ret":0,"ssid":"TrailCam_42FD","bssid":"34:1F:C4:58:42:FD","pwd":"..."}
```

`ret` -1 battery low, -2 Wi-Fi failed, -4 powered off. The app waits
20 s and retries once, then falls back to Wi-Fi details cached from an
earlier connection (HuntCam does not cache).

### Wi-Fi and login

Close BLE, wait 5 s, join the access point with `WifiNetworkSpecifier`
(SSID, BSSID, WPA2 passphrase), bind the process to it. Then
`logIn("LBCS-000000-CCCJJ", "admin", seq, 1, localTimeSec, 15, 0, 0)`;
the native library finds the camera on the LAN itself. First command
`{"cmdId":512}`. There is no keepalive at the Java level and no BLE
sleep command; disconnecting is `logOut` and unbinding.

On the WT09: join about 23 s, login 0.7 s, `258` answers
`{"errorMsg":"Success","result":0,"cmdId":258}`, then H.264 1280x720 at
about 25 fps arrives in `OnVideo_RecvData` with codec 0.

### Saving files

Photos come through `1285` as one packet: a 2.9 MB WT09 photo in about
1 s. For a video the camera acknowledges `1285` and sends nothing.
TrailCam Go saves videos by playing them back and writing the frames
into an MP4, and HuntCam does the same with MediaMuxer:

1. `{"cmdId":769,"fileType":1,"dirNum":..,"mediaNum":..,"sessionNo":N}`
   with a fresh random N in 10000..99999; the reply has `startPbRet` (0
   is fine), `totalFrame` and `totalTime` (ms).
2. `OnPBVideo_RecvData(handle, data, len, codec, ts, seq, frameType,
   width, height, session, seekSeq)`: Annex B, codec 1 H.265 else H.264,
   frameType 1 for keyframes, ts in ms. The parameter sets come in band
   with keyframes. Frames starting `00 00 00 01 01` are dropped by the
   app.
3. `OnPBAudio_RecvData(handle, data, len, codec, ts, seq, session,
   seekSeq)`: ADTS AAC LC, 16 kHz, mono.
4. `OnPBEnd(handle, session, seekSeq)` closes the file, then `770`.

Playback for saving is not paced: a 7.7 s WT09 clip (193 frames, H.264
1280x720 with AAC) arrived in 1.2 s.

Paging of `768`: a WT09 sends neither `hasMore` nor `totalCount`.
TrailCam Go asks for no page after an empty one, else follows `hasMore`
(boolean or 0/1), else `totalCount`, else asks again when the page came
back full.
