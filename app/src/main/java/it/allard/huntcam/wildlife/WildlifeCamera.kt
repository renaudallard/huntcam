/*
 * Copyright (c) 2026, Renaud Allard <renaud@allard.it>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF
 * THE POSSIBILITY OF SUCH DAMAGES.
 */

package it.allard.huntcam.wildlife

import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.core.content.edit
import it.allard.huntcam.AppLog
import it.allard.huntcam.R
import it.allard.huntcam.camera.Alert
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.CameraInfo
import it.allard.huntcam.camera.CameraState
import it.allard.huntcam.camera.CameraState.Step
import it.allard.huntcam.camera.CameraStatus
import it.allard.huntcam.camera.CameraWifi
import it.allard.huntcam.camera.CaptureMode
import it.allard.huntcam.camera.CardException
import it.allard.huntcam.camera.EXIF_HEAD_BYTES
import it.allard.huntcam.camera.GattLink
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.camera.RecordingEvent
import it.allard.huntcam.camera.Setting
import it.allard.huntcam.camera.WifiDetails
import it.allard.huntcam.camera.exifTime
import it.allard.huntcam.camera.res
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.io.OutputStream
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * A camera driven by the "WILDLIFE CAM" app: woken and asked for its
 * Wi-Fi credentials over BLE, then controlled over HTTP on its own
 * access point.
 */
class WildlifeCamera(
    private val context: Context,
    private val device: BluetoothDevice,
    advertisedName: String,
    private val scope: CoroutineScope,
) : Camera {
    override val name = Wildlife.displayName(advertisedName)

    private val _state = MutableStateFlow<CameraState>(CameraState.Idle)
    override val state: StateFlow<CameraState> = _state.asStateFlow()

    private val http = WildlifeHttp(Wildlife.DEFAULT_HOST)
    private val codes = context.getSharedPreferences("wildlife_codes", Context.MODE_PRIVATE)

    @Volatile
    private var wifi: CameraWifi? = null
    private var heartbeat: Job? = null
    private var pushes: Job? = null

    @Volatile
    private var pushSocket: Socket? = null

    /** Percentage and charging from the last battery push. */
    @Volatile
    private var battery: Pair<Int?, Boolean?>? = null

    /** The solar panel charges, from the last 9020 push. */
    @Volatile
    private var solar: Boolean? = null

    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val statusChanged: Flow<Unit> = changes
    private val warnings = MutableSharedFlow<Alert>(extraBufferCapacity = 1)
    override val alerts: Flow<Alert> = warnings
    private val recording = MutableSharedFlow<RecordingEvent>(extraBufferCapacity = 8)
    override val recordingEvents: Flow<RecordingEvent> = recording
    private val counter = MutableSharedFlow<Int>(replay = 1, extraBufferCapacity = 1)
    override val photoCounter: Flow<Int> = counter
    private var warnedLow = false
    private var codeAnswer: CompletableDeferred<String>? = null
    private var liveVideo = ""
    private var livePhoto = ""

    // From the BLE version string: shown as the firmware, and the chip
    // decides which folders hold media.
    private var firmware = ""

    // 3012 String1, which picks the settings the camera's app lists.
    private var project = ""

    // Last mode set with 3001, -1 when unsure.
    @Volatile
    private var cameraMode = -1
    private var chip = "675"

    private class Credentials(
        val ssid: String,
        val passphrase: String,
        val host: String,
        val code: String?,
        val delayMs: Long,
    )

    override suspend fun connect() {
        // Offered for joining by hand when the phone cannot join it.
        var unjoined: WifiDetails? = null
        try {
            val creds = wake()
            checkCode(creds.code)
            set(CameraState.Connecting(Step.WAKING))
            delay(creds.delayMs)

            set(CameraState.Connecting(Step.WIFI))
            http.host = creds.host
            unjoined = WifiDetails(creds.ssid, creds.passphrase)
            wifi = CameraWifi.join(context, creds.ssid, creds.passphrase, ::onLinkLost)
            unjoined = null
            delay(500)

            set(CameraState.Connecting(Step.SYNC))
            set(CameraState.Connected(sync()))
            pushes = scope.launch(Dispatchers.IO) {
                // Opened again when it fails or falls silent, for as long as connected.
                while (isActive) {
                    listen()
                    delay(PUSH_RETRY_MS)
                }
            }
            heartbeat = scope.launch {
                while (isActive) {
                    delay(HEARTBEAT_MS)
                    try {
                        http.command("3016")
                    } catch (_: IOException) {
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            AppLog.e(TAG, "timed out", e)
            close()
            set(CameraState.Failed("camera did not answer in time"))
        } catch (e: CancellationException) {
            AppLog.i(TAG, "connect cancelled")
            close()
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "connect failed", e)
            close()
            set(CameraState.Failed(e.message ?: e.toString(), unjoined))
        }
    }

    private fun set(s: CameraState) {
        AppLog.i(TAG, "$name: $s")
        _state.value = s
    }

    /* BLE part: read the firmware version, then collect what the camera pushes. */
    private suspend fun wake(): Credentials {
        set(CameraState.Connecting(Step.BLUETOOTH))
        val ble = GattLink(context, device, Wildlife.SERVICE, Wildlife.NOTIFY, Wildlife.WRITE)
        try {
            ble.connect()
            firmware = String(ble.read(Wildlife.VERSION), Charsets.ISO_8859_1).trim()
            AppLog.i(TAG, "version '$firmware'")
            val version = parseVersion(firmware)
            chip = version.chip
            if (version.legacy) {
                send(ble, Wildlife.CMD_WAKE)
                return Credentials(
                    Wildlife.LEGACY_SSID,
                    Wildlife.LEGACY_PASSPHRASE,
                    Wildlife.DEFAULT_HOST,
                    null,
                    Wildlife.LEGACY_WAKE_MS,
                )
            }
            AppLog.i(TAG, "parsed $version")
            if (version.batteryLow) throw IOException("camera battery too low")
            ble.enableNotify()
            val hs = Handshake(version)
            return withTimeout(HANDSHAKE_TIMEOUT_MS) {
                for (raw in ble.notifications) {
                    val push = decodePush(raw)
                    AppLog.i(TAG, "push ${raw.size}B: ${loggable(push.text)}" + (push.host?.let { " host $it" } ?: ""))
                    for (step in hs.onPush(push)) {
                        when (step) {
                            is Handshake.Step.Ack -> send(ble, step.command)
                            is Handshake.Step.Fail -> throw IOException(step.reason)
                            is Handshake.Step.Ready -> {
                                AppLog.i(
                                    TAG,
                                    "credentials ssid '${hs.ssid}' passphrase ${AppLog.secret(hs.passphrase)} " +
                                        "host ${hs.host} code ${AppLog.secret(hs.code)} join in ${step.delayMs}ms",
                                )
                                return@withTimeout Credentials(
                                    hs.ssid,
                                    hs.passphrase,
                                    hs.host,
                                    hs.code,
                                    step.delayMs,
                                )
                            }
                        }
                    }
                }
                throw IOException("Bluetooth link lost")
            }
        } finally {
            // The camera's app also drops BLE before joining the Wi-Fi.
            ble.close()
        }
    }

    /** An ASCII command on FFE9. */
    private suspend fun send(ble: GattLink, command: String) {
        AppLog.i(TAG, "write $command")
        ble.write(command.toByteArray(Charsets.ISO_8859_1))
    }

    /*
     * Some cameras carry a 4 digit access code. The camera sends it in the
     * clear and its app only compares it with what the user types, so this
     * is a courtesy check, not security.
     */
    private suspend fun checkCode(code: String?) {
        if (code == null) return
        val key = device.address
        if (code.equals(codes.getString(key, null), ignoreCase = true)) return
        // Asked again after a wrong one, as its app does, until right or cancelled.
        var wrong = false
        while (true) {
            val answer = CompletableDeferred<String>()
            codeAnswer = answer
            set(CameraState.NeedCode(wrong = wrong))
            val typed = answer.await()
            codeAnswer = null
            if (typed.equals(code, ignoreCase = true)) break
            AppLog.w(TAG, "wrong access code")
            wrong = true
        }
        codes.edit { putString(key, code) }
    }

    override fun submitCode(code: String) {
        codeAnswer?.complete(code)
    }

    /* HTTP part: what the camera's app does right after joining. */
    private suspend fun sync(): CameraInfo {
        // String0 MCU, String1 project, String3 the firmware build date (a
        // WT03S sends "Apr 25 2026, 17:51:47"), String4 OTG, String5 and
        // String6 the live URLs for video and photo mode.
        val s = stringsOf(http.command("3012"))
        project = s.getOrNull(1).orEmpty()
        val fallback = "http://${http.host}:${Wildlife.LIVE_PORT}"
        liveVideo = s.getOrNull(5)?.takeIf { it.isNotBlank() } ?: fallback
        livePhoto = s.getOrNull(6)?.takeIf { it.isNotBlank() } ?: fallback
        AppLog.i(TAG, "info $s, live video $liveVideo photo $livePhoto")

        val now = LocalDateTime.now()
        http.ok("3005", str = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd")))
        http.ok("3006", str = now.format(DateTimeFormatter.ofPattern("HH:mm:ss")))

        // 3016 is the heartbeat, its status is the current mode. Anything
        // but photo, playback included, starts in video like the app does.
        val mode = if (statusOf(http.command("3016"), "3016") == MODE_PHOTO) {
            CaptureMode.PHOTO
        } else {
            CaptureMode.VIDEO
        }
        setMode(mode)
        return CameraInfo(
            model = s.getOrNull(1).orEmpty(),
            firmware = firmware,
            details = listOf(res(R.string.status_device_id) to device.address),
            mode = mode,
        )
    }

    private fun onLinkLost() {
        AppLog.w(TAG, "camera Wi-Fi lost while ${_state.value}")
        scope.launch {
            if (_state.value is CameraState.Connected) {
                close()
                set(CameraState.Failed("camera Wi-Fi lost"))
            }
        }
    }

    override suspend fun disconnect() {
        heartbeat?.cancel()
        if (_state.value is CameraState.Connected) {
            // 9018 turns the camera's Wi-Fi off. Its app tries five times;
            // once the Wi-Fi is gone they would go out on another network.
            for (i in 0 until 5) {
                if (_state.value !is CameraState.Connected) break
                val off = try {
                    http.ok("9018")
                } catch (_: IOException) {
                    false
                }
                if (off) break
            }
        }
        close()
        set(CameraState.Disconnected)
    }

    override fun close() {
        heartbeat?.cancel()
        heartbeat = null
        pushes?.cancel()
        pushes = null
        pushSocket?.close()
        wifi?.release()
        wifi = null
    }

    override suspend fun setMode(mode: CaptureMode): Boolean =
        switchTo(if (mode == CaptureMode.PHOTO) MODE_PHOTO else MODE_VIDEO)

    // Switching took up to 3 s, and over 5 s right after a 20 MB download.
    private suspend fun switchTo(mode: Int): Boolean {
        cameraMode = -1
        val ok = http.ok("3001", par = "$mode", timeoutMs = SWITCH_TIMEOUT_MS)
        if (ok) cameraMode = mode
        return ok
    }

    /*
     * Settings are read and changed in playback mode, as the camera's app
     * does; the caller switches back with setMode.
     */
    override suspend fun settings(): List<Setting> {
        if (cameraMode != MODE_PLAYBACK && !switchTo(MODE_PLAYBACK)) throw IOException("camera refused settings mode")
        val (values, menus) = readSettings()
        return wildlifeSettings(project, chip, values, menus)
    }

    /* 3014 and 3031 also answer in capture mode, where live view shows the sizes. */
    override suspend fun resolutions(): Map<CaptureMode, String> {
        val (values, menus) = readSettings()
        fun label(cmd: String) = menus[cmd]?.firstOrNull { it.first == values[cmd]?.toString() }?.second
        return buildMap {
            label("1002")?.let { put(CaptureMode.PHOTO, it) }
            label("2002")?.let { put(CaptureMode.VIDEO, it) }
        }
    }

    /** Current values (3014) and the camera's option lists (3031). */
    private suspend fun readSettings(): Pair<Map<String, Int>, Map<String, List<Pair<String, String>>>> {
        // Without an empty str the camera answers 3031 with -21, its app always sends one.
        val menus = settingsMenus(http.command("3031", str = ""))
        return cmdStatuses(http.command("3014")) to menus
    }

    override suspend fun changeSetting(key: String, value: String): Boolean = when (key) {
        // Its app allows letters and digits only, so nothing needs escaping.
        SET_NAME -> CAMERA_NAME.matches(value) && http.ok(key, str = value)
        SET_FORMAT, SET_DEFAULTS -> http.ok(key, par = value, timeoutMs = ACTION_TIMEOUT_MS)
        else -> value.toIntOrNull() != null && http.ok(key, par = value)
    }

    override suspend fun formatCard(): Boolean = http.ok(SET_FORMAT, par = "1", timeoutMs = ACTION_TIMEOUT_MS)

    override suspend fun takePhoto(): Boolean = shot("1001")

    override suspend fun setRecording(on: Boolean): Boolean = shot("2001", if (on) "1" else "0")

    // The camera's app tells a missing (-23) or full (-11) card apart.
    private suspend fun shot(cmd: String, par: String? = null): Boolean =
        when (statusOf(http.command(cmd, par), cmd)) {
            0 -> true
            CARD_MISSING -> throw CardException(full = false)
            CARD_FULL -> throw CardException(full = true)
            else -> false
        }

    override fun liveUrl(mode: CaptureMode): String = if (mode == CaptureMode.PHOTO) livePhoto else liveVideo

    /*
     * 3017 gives the free space in bytes. The battery only comes as pushes
     * on TCP port 3333 when it changes, so it stays unknown here.
     */
    override suspend fun status(): CameraStatus {
        val free = valueOf(http.command("3017"))
        val b = battery
        return CameraStatus(sdFreeBytes = free, batteryPercent = b?.first, charging = b?.second ?: solar)
    }

    /*
     * The camera pushes changes on TCP port 3333, the battery among them
     * (9019), as XML like its HTTP replies. Its app keeps this socket open
     * and never writes to it.
     */
    private fun listen() {
        val s = Socket()
        pushSocket = s
        try {
            s.connect(InetSocketAddress(http.host, PUSH_PORT), PUSH_CONNECT_MS)
            // The camera repeats its battery every 10 s: past this, the link is dead.
            s.soTimeout = PUSH_SILENCE_MS
            val input = s.getInputStream()
            val buf = ByteArray(1024)
            val pending = StringBuilder()
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                pending.append(String(buf, 0, n, Charsets.UTF_8))
                while (true) {
                    val end = pending.indexOf(PUSH_END)
                    if (end < 0) break
                    push(pending.substring(0, end + PUSH_END.length))
                    pending.delete(0, end + PUSH_END.length)
                }
                // Junk without an end tag must not grow forever.
                if (pending.length > PUSH_MAX) pending.setLength(0)
            }
            AppLog.i(TAG, "push socket closed by the camera")
        } catch (e: IOException) {
            if (pushes?.isActive == true) AppLog.w(TAG, "push socket: ${e.message}")
        } finally {
            s.close()
        }
    }

    private fun push(xml: String) {
        val values = cmdStatuses(xml)
        if (values.keys.any { it != "9019" && it != "9020" }) AppLog.i(TAG, "push $values")
        // The camera repeats both every 10 s: only a change is news.
        val before = battery to solar
        values["9019"]?.let { v -> battery = batteryOf(v) ?: battery }
        values["9020"]?.let { solar = it == 1 }
        // 3020: 8 started, 9 stopped, -7 stopped with the card full; 2020: seconds recorded.
        when (values["3020"]) {
            8 -> recording.tryEmit(RecordingEvent.Running(0))
            9 -> recording.tryEmit(RecordingEvent.Stopped(cardFull = false))
            -7 -> recording.tryEmit(RecordingEvent.Stopped(cardFull = true))
        }
        values["2020"]?.takeIf { it >= 0 }?.let { recording.tryEmit(RecordingEvent.Running(it)) }
        // 1013: the number the camera's app prints in photo mode; whether shots or room left, it does not say.
        values["1013"]?.takeIf { it >= 0 }?.let { counter.tryEmit(it) }
        if ((battery to solar) != before) {
            AppLog.i(TAG, "battery $battery, solar $solar")
            changes.tryEmit(Unit)
        }
        // Its app warns at 10 % or less, once.
        val pct = battery?.first
        if (pct != null && pct <= LOW_BATTERY && battery?.second != true && solar != true && !warnedLow) {
            warnedLow = true
            warnings.tryEmit(Alert.BATTERY_LOW)
        }
    }

    override suspend fun listMedia(): List<MediaFile> {
        // The camera's app switches to playback mode before listing; thumbnails
        // fetched in capture mode can kill the camera's web server.
        if (!switchTo(MODE_PLAYBACK)) throw IOException("camera refused playback mode")
        val files = mediaFolders(page("/DCIM/"), chip).flatMap { parseListing(page("/DCIM/$it/")) }
        // Correct the listing times by what the newest photo's EXIF says.
        val ref = files.filter { it.kind == MediaKind.PHOTO }.maxByOrNull { epoch(it.time) }
        val listed = ref?.time
        val shot = ref?.let { captureTime(it) }
        val shift = if (listed != null && shot != null) listingShift(listed, shot) else Duration.ZERO
        AppLog.i(TAG, "${files.size} files, reference ${ref?.name} listed $listed shot $shot, shift $shift")
        return files.map { it.copy(time = it.time?.plus(shift)) }.sortedByDescending { epoch(it.time) }
    }

    private fun epoch(t: LocalDateTime?): Long = t?.toEpochSecond(ZoneOffset.UTC) ?: Long.MIN_VALUE

    private suspend fun page(path: String) = String(http.fetch(path), Charsets.UTF_8)

    override suspend fun thumbnail(file: MediaFile): ByteArray? = try {
        http.fetch(thumbnailPath(file))
    } catch (_: IOException) {
        null
    }

    /* Photos carry their time in EXIF. The camera's MP4s have none. */
    override suspend fun captureTime(file: MediaFile): LocalDateTime? {
        if (file.kind != MediaKind.PHOTO) return null
        return try {
            exifTime(http.fetch(file.id, EXIF_HEAD_BYTES)).also { AppLog.i(TAG, "${file.name} shot $it") }
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun download(file: MediaFile, out: OutputStream, progress: (Int) -> Unit) =
        http.stream(file.id, out, progress = progress)

    override suspend fun delete(file: MediaFile): Boolean = http.ok("4003", str = cameraPath(file.id))

    private companion object {
        const val MODE_PHOTO = 0
        const val MODE_VIDEO = 1
        const val MODE_PLAYBACK = 2
        const val CARD_MISSING = -23
        const val CARD_FULL = -11
        const val PUSH_PORT = 3333
        const val LOW_BATTERY = 10
        const val PUSH_CONNECT_MS = 5_000
        const val PUSH_SILENCE_MS = 30_000
        const val PUSH_RETRY_MS = 10_000L
        const val PUSH_END = "</Function>"
        const val PUSH_MAX = 16 * 1024
        const val SWITCH_TIMEOUT_MS = 15_000
        const val ACTION_TIMEOUT_MS = 30_000
        const val HEARTBEAT_MS = 20_000L
        const val HANDSHAKE_TIMEOUT_MS = 40_000L
        const val TAG = "wildlife"
    }
}
