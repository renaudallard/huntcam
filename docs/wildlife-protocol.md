# Wildlife Cam protocol

Taken from WILDLIFE CAM 1.1.3 (`com.jght.jgcam`), decompiled with jadx
1.5.7. Implemented in `app/src/main/java/it/allard/huntcam/wildlife/`.

## BLE

Cameras advertise a name containing `CMT`, `JGHT-` or `HTC-`. The app
shows the name without the `JGHT-` or `HTC-` prefix.

| UUID | Use |
|---|---|
| `0000ffe0-...` | service |
| `0000ffe9-...` | write ASCII commands |
| `0000ffea-...` | read firmware version |
| `0000ffeb-...` | notifications (descriptor `2902`) |
| `0000ff90-...` / `ff91` | rename, writes `HTC-<name>` (not used here) |

Connection sequence:

1. Connect, discover services, wait 200 ms, read FFEA.
2. Version string:
   * `v1.2 2022072900`: chip 675.
   * `label#chip[#battery[#mode]]`, e.g. `v27 250306#565#1#WF`. Battery
     `0` means too low to start. Mode `WF` means the camera announces its
     Wi-Fi with a `[WF]` push.
   * Anything without `#` is old firmware: write `GPIO3`, wait 10 s and
     join `Hunting 4K` with passphrase `12345678`.
3. Enable notifications on FFEB. The camera then pushes, and every push is
   acknowledged by writing the matching `GET..` command back:

| Push | Ack | Content |
|---|---|---|
| `[SD]<ssid>` | `GETSD` | access point name prefix |
| `[PD]<8 chars>` | `GETPD` | WPA2 passphrase |
| `[PD]<8 chars><4 chars>` | `GETPD` | passphrase and access code |
| `[BT]` + status + 6 bytes | `GETBT` | status `0` battery low, `2` refused, else ready. The 6 bytes are the MAC address, appended in lowercase hex to the SSID. A 15 byte form adds the camera IPv4 address. |
| `[WF]<n>` | `GETWF` | `1` or `2`: Wi-Fi is up |

4. Once SSID and passphrase are known and `[BT]` reports ready, join after
   3 s (chip 675) or 6 s (chip 565). In `WF` mode, join 1 s after `[WF]1`
   or `[WF]2` instead.
5. The camera's app drops BLE before joining the Wi-Fi.

The access code is sent in the clear. The app only compares it with what
the user types and remembers it per camera.

`GPIO2` is sent after the Wi-Fi off command when BLE is still connected;
it is not used here.

## HTTP

Camera at `192.168.8.120` unless the long `[BT]` push says otherwise.
Commands are `GET /?custom=1&cmd=<n>[&par=<p>][&str=<s>]` and answer
Novatek style XML:

```
<Function><Cmd>3016</Cmd><Status>0</Status></Function>
```

| cmd | Meaning |
|---|---|
| 1001 | take photo |
| 2001 | record, `par` 1 start, 0 stop; like 1001, Status -23 means no SD card and -11 a full one |
| 3001 | mode, `par` 0 photo, 1 video, 2 playback/menu |
| 3005 | set date, `str` `YYYY-MM-DD` |
| 3006 | set time, `str` `HH:MM:SS` |
| 3012 | device info, `<String>` list: MCU, project, project version, build date, OTG, video live URL, photo live URL. The app files the third and fourth crosswise. A WT03S sends `565`, `RD7010PRO_01`, `20190620`, `Apr 25 2026, 17:51:47`, `HUNTCAM`, then `RTSP://192.168.8.120//xxx.mov` twice. |
| 3014 | status list |
| 3016 | heartbeat, status is the current mode (the app sends it every 20 s) |
| 3031 | settings menu |
| 4001 | appended to a file URL: thumbnail |
| 4003 | delete, `str` `A:\DCIM\PHOTO\NAME.JPG` |
| 4004 | delete all |
| 9001 to 9026 | settings, 9018 turns the camera Wi-Fi off |

After joining, the app sends 3012, 3005, 3006 and 3016, in that order.

Live view: the URLs from 3012, `http://<host>:8192` when it gives none.
A WT03S gives `RTSP://192.168.8.120//xxx.mov`, H.264 640x368. The app
plays it with libVLC, `:network-caching=300`, hardware decoding. The
first stream after the camera Wi-Fi comes up can take about 10 s to show
a picture; later ones start within half a second.

Files: switch to mode 2 and fetch the HTML listing of `/DCIM/`, one row
per folder. The app keeps `PHOTO` and `MOVIE` on chip 675, folders whose
name contains `HUNTI` or `HELTC` on chip 565, and every folder otherwise.
Each kept folder's listing has one row per file with link, name, size
(e.g. `396.77 KB`) and time, followed by a Remove link. Photos and videos
share a folder; only `.JPG` and `.MP4` are shown. A WOLFANG WT03S keeps
everything in `/DCIM/100HUNTI/`; `/DCIM/PHOTO/` answers 404 there.

A photo whose name contains `A.JPG` is shown as is, any other file gets
its thumbnail from `<file>?custom=1&cmd=4001`.

File times: the listing is not on the camera's clock as set. An
unconfigured WT03S lists files 8 hours early (apparently UTC+8) while its
OSD and the EXIF of its photos have the right local time. Its MP4s carry
no time at all: creation times in `mvhd`, `tkhd` and `mdhd` are zero, the
`gps ` box is empty, and `moov` sits at the start of the file. HuntCam
reads EXIF from the first 64 KB of the newest photo, rounds the gap to
its listing time to 15 minutes and shifts every listing time by it; each
photo then shows its own EXIF time. The server (`hfs/1.00.000`) answers
`Range: bytes=0-N` with 206 and sends no `Date` or `Last-Modified`.

TCP port 3333 pushes XML status updates (3020 recording state, 9019
battery, 9020 solar charging, 2020, 1013), as `<Cmd>`/`<Status>` pairs
in a `<Function>`. The client only reads; a WT03S sends 9019 and 9020
as soon as the socket opens, then again about every 10 s. The camera's app reads
9019 as: 0..100 and 300..400 a percentage (the second range drawn with
another battery icon), 101 and 206 charging, 200..205 bars from full to
empty, 401 a battery icon without a level. HuntCam keeps the socket
open while connected, opens it again when it closes or stays silent for
30 s, and refreshes the status shown when either value changes. It
also follows 3020 (8 recording started, 9 stopped, -7 stopped because the
card is full) and 2020 (seconds recorded so far), so its Record button and
timer match the camera, which stops by itself at the set video length.
1013 is a number the camera's app prints on live view in photo mode,
without saying whether it counts shots or the room left; HuntCam shows
it the same way.
HTTP 3019 answers a `Value` (0 on a WT03S at 90 %) that the camera's
app ignores.

No command reports the temperature. The camera only prints it on its
pictures and live view, as in `2026/11/29 14:34:27  17℃  62℉  WT03`;
its app shows nothing but that picture. HuntCam copies the bottom fifth
of the live picture every 5 s and reads the text: the longest run of
bright rows, cut into glyphs at dark columns (pieces 1 pixel apart are
one glyph, and a degree sign touching a digit is cut off), each glyph
scaled by the line height into a 16x16 cell and matched to templates
learnt from 90 WT03S frames by `tools/osd_learn.py`. A reading counts
only when °C and °F agree. The minus sign never showed in a warm room,
so its template is drawn by hand and unverified.

## Settings

The camera's app lists a fixed set of settings, chosen by the project id
(3012 String1): `NH01` (also `RD5009PRO`, `D20`), `RD7000` (also
`RD7000_V01`) or the default list, which a WT03S (`RD7010PRO_01`) gets.
It switches to playback mode first (3001 par 2), reads 3014 for the
current values and 3031 for the image and video size lists and the
camera name, and switches back on leaving. 3031 must carry an empty
`str` (`cmd=3031&str=`); without it a WT03S answers status -21. Its menu
holds only 1002 (sizes 112M to 2M), 2002 (4K P30 to 360 P30) and 9010
(the name, `WT03`); every other label and value is the app's own.

A value is set with `cmd=N&par=V` (V the option number, or seconds for
9008, 9002 and 9004, minutes of the day for 9013 to 9016) and status 0
means done; the name with `cmd=9010&str=NAME`, letters and digits, up to
12. 3010 par 1 formats the card (1.5 s on a WT03S), 3011 par 1 restores
the defaults. 9002 and 9003 do not apply in time lapse (9012 = 1), 9004
only then, 9013 to 9016 only with 9006 on. On chip 565 cameras some
labels differ and 9012 chooses between motion detection and time lapse.
No command sets a Wi-Fi password, an access code or the firmware.
