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

package it.allard.huntcam.trailcam

import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.core.content.edit
import it.allard.huntcam.AppLog
import it.allard.huntcam.R
import it.allard.huntcam.camera.AacPlayer
import it.allard.huntcam.camera.Alert
import it.allard.huntcam.camera.Camera
import it.allard.huntcam.camera.CameraInfo
import it.allard.huntcam.camera.CameraState
import it.allard.huntcam.camera.CameraState.Step
import it.allard.huntcam.camera.CameraStatus
import it.allard.huntcam.camera.CameraWifi
import it.allard.huntcam.camera.CaptureMode
import it.allard.huntcam.camera.CardException
import it.allard.huntcam.camera.FrameSink
import it.allard.huntcam.camera.MediaFile
import it.allard.huntcam.camera.MediaKind
import it.allard.huntcam.camera.Mp4Writer
import it.allard.huntcam.camera.Setting
import it.allard.huntcam.camera.WifiDetails
import it.allard.huntcam.camera.res
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * A Wi-Fi camera driven by the TrailCam Go app: woken over BLE, then
 * reached on its own access point through TrailCam Go's ArLink library,
 * which carries JSON commands, live frames and files.
 */
class TrailCamCamera(
    private val context: Context,
    private val device: BluetoothDevice,
    advertisedName: String,
    private val scope: CoroutineScope,
) : Camera {
    override val name = advertisedName

    private val _state = MutableStateFlow<CameraState>(CameraState.Idle)
    override val state: StateFlow<CameraState> = _state.asStateFlow()

    @Volatile
    private var wifi: CameraWifi? = null

    @Volatile
    private var handle = -1

    private var model = ""

    private val passwords = context.getSharedPreferences("trailcam_passwords", Context.MODE_PRIVATE)

    @Volatile
    private var passwordAnswer: CompletableDeferred<String>? = null

    override suspend fun connect() {
        // Offered for joining by hand when the phone cannot join it.
        var unjoined: WifiDetails? = null
        try {
            set(CameraState.Connecting(Step.BLUETOOTH))
            val ap = wake()
            set(CameraState.Connecting(Step.WAKING))
            delay(AP_BOOT_MS)

            set(CameraState.Connecting(Step.WIFI))
            unjoined = WifiDetails(ap.ssid, ap.passphrase)
            wifi = CameraWifi.join(context, ap.ssid, ap.passphrase, ::onLinkLost, ap.bssid)
            unjoined = null

            set(CameraState.Connecting(Step.SYNC))
            ArLink.onDisconnect = { h -> if (h == handle) onLinkLost() }
            ArLink.onEvent = ::onEvent
            handle = login()
            val info = ArLink.command(handle, JSONObject().put("cmdId", CMD_GET_INFO))
            model = info.optString("modelName")
            otaSupported = info.optJSONObject("capability")?.optBoolean("supportotaupgrade", false) == true
            set(
                CameraState.Connected(
                    CameraInfo(
                        model = info.optString("modelName"),
                        firmware = info.optString("fwVerName"),
                        details = listOf(
                            res(R.string.status_device_id) to info.optString("devId"),
                            res(R.string.status_ble) to info.optString("bleVerName"),
                        ).filter { it.second.isNotEmpty() },
                        mode = CaptureMode.VIDEO,
                    ),
                ),
            )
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

    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val statusChanged: Flow<Unit> = changes
    private val warnings = MutableSharedFlow<Alert>(extraBufferCapacity = 4)
    override val alerts: Flow<Alert> = warnings

    /* evtId 2 battery changed, 3 about to power off, 4 battery low. */
    private fun onEvent(e: JSONObject) {
        when (e.optInt("evtId")) {
            EVT_BATTERY -> changes.tryEmit(Unit)
            EVT_POWER_OFF -> warnings.tryEmit(Alert.POWER_OFF_SOON)
            EVT_BATTERY_LOW -> warnings.tryEmit(Alert.BATTERY_LOW)
            // Only rising values count, as TrailCam Go has it.
            EVT_OTA -> otaApplied?.let { p ->
                val v = e.optInt("progressPercent", -1)
                if (v in 0..100 && v > p.value) p.value = v
            }
        }
    }

    private val aps = context.getSharedPreferences("trailcam_wifi", Context.MODE_PRIVATE)

    /*
     * As TrailCam Go does, a camera that does not answer over BLE may still
     * have its access point up: try the details of the last wake then. One
     * that answered no (low battery, Wi-Fi failure) is taken at its word.
     */
    private suspend fun wake(): WakeReply.Wifi {
        val key = device.address
        return try {
            TrailCamBle(context, device).wake().also {
                aps.edit { putString(key, listOf(it.ssid, it.bssid, it.passphrase).joinToString("\n")) }
            }
        } catch (e: WakeRefusedException) {
            throw e
        } catch (e: IOException) {
            val last = aps.getString(key, null)?.split("\n")?.takeIf { it.size == 3 } ?: throw e
            AppLog.w(TAG, "BLE wake failed (${e.message}), trying the last access point '${last[0]}'")
            WakeReply.Wifi(last[0], last[1], last[2])
        }
    }

    private fun set(s: CameraState) {
        AppLog.i(TAG, "$name: $s")
        _state.value = s
    }

    /*
     * The password is admin unless the user changed it in TrailCam Go. When
     * the camera refuses it, ask for it and keep what works for next time.
     */
    private suspend fun login(): Int {
        val key = device.address
        var password = passwords.getString(key, null) ?: PASSWORD
        var asked = false
        while (true) {
            try {
                val h = ArLink.login(LAN_UID, password, LOGIN_TIMEOUT_S)
                if (password != passwords.getString(key, PASSWORD)) passwords.edit { putString(key, password) }
                return h
            } catch (_: WrongPasswordException) {
                AppLog.w(TAG, "camera refused the password, asking")
                val answer = CompletableDeferred<String>()
                passwordAnswer = answer
                set(CameraState.NeedCode(password = true, wrong = asked))
                asked = true
                password = answer.await()
                passwordAnswer = null
                set(CameraState.Connecting(Step.SYNC))
            }
        }
    }

    override fun submitCode(code: String) {
        passwordAnswer?.complete(code)
    }

    private fun onLinkLost() {
        AppLog.w(TAG, "link lost while ${_state.value}")
        scope.launch {
            if (_state.value is CameraState.Connected) {
                close()
                set(CameraState.Failed("camera link lost"))
            }
        }
    }

    override suspend fun disconnect() {
        close()
        set(CameraState.Disconnected)
    }

    override fun close() {
        ArLink.sink = null
        ArLink.player?.close()
        ArLink.player = null
        ArLink.onDisconnect = null
        ArLink.onEvent = null
        val h = handle
        handle = -1
        streaming = false
        if (h >= 0) ArLink.logout(h)
        wifi?.release()
        wifi = null
    }

    private suspend fun cmd(id: Int, json: JSONObject = JSONObject()): JSONObject {
        val h = handle
        if (h < 0) throw IOException("not connected")
        return ArLink.command(h, json.put("cmdId", id))
    }

    /* The camera captures with dedicated commands, so the mode only drives the screen. */
    override suspend fun setMode(mode: CaptureMode): Boolean = true

    /*
     * TrailCam Go snaps and records on the phone; only two models also get
     * the camera to shoot onto its card, and so they do here.
     */
    override val capturesOnPhone = true

    override suspend fun takePhoto(): Boolean {
        if (model in CAMERA_SIDE) cmd(CMD_SNAP)
        return true
    }

    override suspend fun setRecording(on: Boolean): Boolean {
        if (model !in CAMERA_SIDE) return true
        if (on) cmd(CMD_RECORD, JSONObject().put("recordFileDurationS", RECORD_S)) else cmd(CMD_STOP_RECORD)
        return true
    }

    override fun startPhoneRecording(file: File) {
        ArLink.recorder = Mp4Writer(file)
        scope.launch { audio() }
    }

    override fun stopPhoneRecording(): Boolean {
        val w = ArLink.recorder ?: return false
        ArLink.recorder = null
        scope.launch {
            audio()
            // Kept streaming for the recording after live view went away.
            if (ArLink.sink == null) stopAv()
        }
        return try {
            w.close()
            AppLog.i(TAG, "recorded ${w.videoFrames} frames")
            true
        } catch (e: IOException) {
            AppLog.w(TAG, "recording", e)
            false
        }
    }

    override fun liveUrl(mode: CaptureMode): String? = null

    /* The camera streams from 258 to 259; a phone recording may keep it going without live view. */
    private var streaming = false

    override suspend fun startFrames(sink: FrameSink) {
        ArLink.resetFrameLog()
        ArLink.sink = sink
        if (streaming) return
        cmd(CMD_START_AV)
        streaming = true
    }

    override val hasLiveSound = true

    @Volatile
    private var sound = false
    private var audioOn = false

    override suspend fun setLiveSound(on: Boolean) {
        sound = on
        if (on && ArLink.player == null) ArLink.player = AacPlayer()
        if (!on) {
            ArLink.player?.close()
            ArLink.player = null
        }
        audio()
    }

    private val audioLock = Mutex()

    /*
     * The camera sends sound after 260, wanted to hear it or to record it.
     * A WT09 never answers 260, so it goes without waiting, as 261 does.
     * One at a time: a call deciding while another sends would go by a
     * state about to change.
     */
    private suspend fun audio() = audioLock.withLock {
        val want = sound || ArLink.recorder != null
        val h = handle
        if (want == audioOn || h < 0) return@withLock
        try {
            ArLink.post(h, JSONObject().put("cmdId", if (want) CMD_START_AUDIO else CMD_STOP_AUDIO))
            audioOn = want
        } catch (e: IOException) {
            AppLog.w(TAG, "audio $want", e)
        }
    }

    override suspend fun stopFrames() {
        ArLink.sink = null
        // A phone recording goes on in another tab or in the background.
        if (ArLink.recorder == null) stopAv()
    }

    private suspend fun stopAv() {
        streaming = false
        if (handle < 0) return
        try {
            cmd(CMD_STOP_AV)
        } catch (e: IOException) {
            AppLog.w(TAG, "stop live", e)
        }
    }

    override suspend fun status(): CameraStatus = deviceStatus(cmd(CMD_GET_INFO))

    override suspend fun formatCard(): Boolean = cmd(CMD_FORMAT).optInt("formatRet", -1) == 0

    /* The camera says whether it takes firmware over Wi-Fi; a WT09 does not. */
    @Volatile
    private var otaSupported = false
    override val canUpdateFirmware: Boolean get() = otaSupported

    @Volatile
    private var otaApplied: MutableStateFlow<Int>? = null

    /*
     * As TrailCam Go does: 1293, the image in chunks, then wait for the
     * camera to report 100 %, all within a minute. Anything short of that
     * sends 1294 and drops the link; the camera then needs a new connection.
     */
    override suspend fun updateFirmware(image: ByteArray, progress: (sent: Int, applied: Int) -> Unit) {
        val applied = MutableStateFlow(0)
        otaApplied = applied
        var done = false
        try {
            val ret = cmd(CMD_OTA_START).optInt("cmdRet", Int.MIN_VALUE)
            AppLog.i(TAG, "firmware update start: $ret")
            when (ret) {
                0 -> {}
                -1 -> throw CardException(full = false)
                -2 -> throw IOException("camera battery too low")
                -3 -> throw CardException(full = true)
                else -> throw IOException("camera refused the update ($ret)")
            }
            var sent = 0
            val finished = withTimeoutOrNull(OTA_MS) {
                ArLink.sendFirmware(handle, image) { sent = it; progress(sent, applied.value) }
                applied.first { v ->
                    progress(sent, v)
                    v >= 100
                }
            }
            if (finished == null) throw IOException("the camera did not confirm the update in time")
            done = true
            AppLog.i(TAG, "firmware update done")
        } finally {
            otaApplied = null
            if (!done) {
                withContext(NonCancellable) {
                    withTimeoutOrNull(5_000) {
                        try {
                            cmd(CMD_OTA_END, JSONObject().put("otaStatus", -1))
                        } catch (e: IOException) {
                            AppLog.w(TAG, "firmware update abort", e)
                        }
                    }
                    close()
                }
            }
        }
    }

    override suspend fun settings(): List<Setting> = trailCamSettings(cmd(CMD_GET_INFO), password() != PASSWORD)

    private fun password() = passwords.getString(device.address, null) ?: PASSWORD

    /*
     * 514 changes the login password; off puts the default back. The new
     * one is kept at once, or the next login would be refused.
     */
    private suspend fun changePassword(value: String): Boolean {
        val new = value.ifEmpty { PASSWORD }
        val r = cmd(CMD_PASSWORD, JSONObject().put("oldPsw", password()).put("newPsw", new))
        if (r.optInt("changePswRet", -1) != 0) return false
        passwords.edit { if (new == PASSWORD) remove(device.address) else putString(device.address, new) }
        AppLog.i(TAG, "app access password ${if (new == PASSWORD) "back to the default" else "changed"}")
        return true
    }

    /* A refusal comes back as an IOException from the link: report it as false. */
    override suspend fun changeSetting(key: String, value: String): Boolean = try {
        when (key) {
            TC_FORMAT -> formatCard()
            TC_RESET -> cmd(CMD_RESET).let { true }
            TC_SYNC -> cmd(CMD_SET_INFO, JSONObject().put("utcTime", localSeconds())).let { true }
            TC_APP_PASSWORD -> changePassword(value)
            else -> trailCamChange(key, value)?.let { cmd(CMD_SET_INFO, it); true } ?: false
        }
    } catch (e: IOException) {
        AppLog.w(TAG, "setting $key: ${e.message}")
        false
    }

    override suspend fun listMedia(): List<MediaFile> {
        val files = LinkedHashMap<String, MediaFile>()
        var page = 0
        while (true) {
            val r = cmd(CMD_LIST, JSONObject().put("itemCntPerPage", PAGE_SIZE).put("pageNo", page))
            val ret = r.optInt("getMediaListRet", 0)
            if (ret != 0) throw IOException("media list refused ($ret)")
            val list = r.optJSONArray("mediaFiles") ?: break
            val before = files.size
            for (i in 0 until list.length()) list.optJSONObject(i)?.let(::mediaFile)?.let { files[it.id] = it }
            AppLog.i(
                TAG,
                "page $page: ${list.length()} files, hasMore ${r.opt("hasMore")}, total ${r.opt("totalCount")}",
            )
            // A page with nothing new would otherwise loop forever.
            if (!morePages(r, page, PAGE_SIZE, list.length()) || files.size == before) break
            page++
        }
        AppLog.i(TAG, "${files.size} files")
        return files.values.sortedByDescending { it.time?.toEpochSecond(ZoneOffset.UTC) ?: Long.MIN_VALUE }
    }

    override suspend fun thumbnail(file: MediaFile): ByteArray? {
        val (type, dir, num) = address(file)
        return try {
            ArLink.thumbnail(handle, type, dir, num)
        } catch (e: IOException) {
            AppLog.w(TAG, "thumbnail ${file.name}", e)
            null
        }
    }

    /* The listing already carries the camera's clock. */
    override suspend fun captureTime(file: MediaFile): LocalDateTime? = file.time

    /* Videos, AVI ones too, come out of saveVideo as MP4. */
    override fun savedName(file: MediaFile): String =
        if (file.kind == MediaKind.PHOTO) file.name else file.name.substringBeforeLast('.') + ".MP4"

    override suspend fun download(file: MediaFile, out: OutputStream, progress: (Int) -> Unit) {
        val (type, dir, num) = address(file)
        if (file.kind == MediaKind.PHOTO) {
            ArLink.download(handle, type, dir, num, out, progress)
        } else {
            saveVideo(type, dir, num, out, progress)
        }
    }

    /*
     * The camera answers the download command for a video with nothing, so
     * do what TrailCam Go does: play it back and record the frames into an
     * MP4, here in the cache first and then copied to [out].
     */
    private suspend fun saveVideo(type: Int, dir: Int, num: Int, out: OutputStream, progress: (Int) -> Unit) {
        val h = handle
        val tmp = File.createTempFile("video", ".mp4", context.cacheDir)
        val start = System.nanoTime()
        try {
            val writer = Mp4Writer(tmp)
            val done = CompletableDeferred<Unit>()
            var total = 0
            var skipped = 0
            val sink = object : ArLink.PlaybackSink {
                override fun video(
                    data: ByteArray, len: Int, hevc: Boolean, key: Boolean, width: Int, height: Int, ms: Long,
                ) {
                    // TrailCam Go drops these frames when saving.
                    if (len >= 5 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 0.toByte() &&
                        data[3] == 1.toByte() && data[4] == 1.toByte()
                    ) {
                        skipped++
                        return
                    }
                    writer.video(data, len, hevc, key, width, height, ms)
                    if (total > 0) progress(minOf(99, writer.videoFrames * 100 / total))
                }

                override fun audio(data: ByteArray, len: Int, ms: Long) = writer.audio(data, len, ms)

                override fun end() {
                    done.complete(Unit)
                }

                override fun fail(e: IOException) {
                    done.completeExceptionally(e)
                }
            }
            try {
                val (session, frames) = ArLink.startPlayback(h, type, dir, num, sink)
                total = frames
                try {
                    // No end mark but frames still coming: keep waiting.
                    var seen = 0
                    while (withTimeoutOrNull(STALL_MS) { done.await() } == null) {
                        if (writer.videoFrames == seen) throw IOException("video $dir/$num stalled after $seen frames")
                        seen = writer.videoFrames
                    }
                } finally {
                    // Also when the save is cancelled, or the camera keeps streaming;
                    // not for long from a camera that stopped answering.
                    withContext(NonCancellable) {
                        try {
                            withTimeoutOrNull(5_000) { ArLink.stopPlayback(h, session) }
                        } catch (e: IOException) {
                            AppLog.w(TAG, "stop playback", e)
                        }
                    }
                }
            } catch (e: Exception) {
                // Release the muxer; the first failure is the one to report.
                try {
                    writer.close()
                } catch (_: Exception) {
                }
                throw e
            }
            writer.close()
            AppLog.i(
                TAG,
                "video $dir/$num: ${writer.videoFrames}/$total frames, $skipped skipped, ${tmp.length()}B " +
                    "in ${(System.nanoTime() - start) / 1_000_000}ms",
            )
            tmp.inputStream().use { it.copyTo(out) }
            progress(100)
        } finally {
            tmp.delete()
        }
    }

    override suspend fun delete(file: MediaFile): Boolean {
        val (type, dir, num) = address(file)
        val r = cmd(CMD_DELETE, JSONObject().put("fileType", type).put("dirNum", dir).put("mediaNum", num))
        return r.optInt("delRet", -1) == 0
    }

    private companion object {
        const val TAG = "trailcam"

        // Wi-Fi cameras answer to this fixed id, with "admin" unless the
        // user changed the camera password in TrailCam Go.
        const val LAN_UID = "LBCS-000000-CCCJJ"
        const val PASSWORD = "admin"
        const val LOGIN_TIMEOUT_S = 15

        // TrailCam Go waits this long after BLE before joining the access point.
        const val AP_BOOT_MS = 5_000L

        const val CMD_GET_INFO = 512
        const val EVT_BATTERY = 2
        const val EVT_POWER_OFF = 3
        const val EVT_BATTERY_LOW = 4
        const val EVT_OTA = 6
        const val CMD_OTA_START = 1293
        const val CMD_OTA_END = 1294

        // TrailCam Go gives sending and the camera's confirmation one minute.
        const val OTA_MS = 60_000L
        const val CMD_SET_INFO = 513
        const val CMD_PASSWORD = 514
        const val CMD_RESET = 517
        const val CMD_FORMAT = 518
        const val CMD_START_AV = 258
        const val CMD_STOP_AV = 259
        const val CMD_START_AUDIO = 260
        const val CMD_STOP_AUDIO = 261
        const val CMD_SNAP = 641
        const val CMD_RECORD = 643
        const val CMD_STOP_RECORD = 644
        const val CMD_LIST = 768
        const val CMD_DELETE = 773
        const val RECORD_S = 60

        // Models TrailCam Go also has shoot onto their card.
        val CAMERA_SIDE = setOf("PH830WY", "SV-TCQW")

        // A video save fails when this long passes without a new frame.
        const val STALL_MS = 30_000L
        const val PAGE_SIZE = 30

        // fileType: 0 photo, 1 MP4, 2 AVI.
        private val EXT = arrayOf("JPG", "MP4", "AVI")

        /** id is "fileType/dirNum/mediaNum", the triple every file command takes. */
        fun mediaFile(o: JSONObject): MediaFile? {
            val type = o.optInt("fileType", -1)
            if (type !in EXT.indices) return null
            val dir = o.optInt("mediaDirNum")
            val num = o.optInt("mediaNum")
            // Seconds of the camera's local time, stored as if UTC.
            val t = o.optLong("mediaTime", 0L)
            val time = if (t > 0) LocalDateTime.ofEpochSecond(t, 0, ZoneOffset.UTC) else null
            val ms = o.optLong("durationMs", 0L)
            return MediaFile(
                id = "$type/$dir/$num",
                name = "%03d_%04d.%s".format(Locale.ROOT, dir, num, EXT[type]),
                kind = if (type == 0) MediaKind.PHOTO else MediaKind.VIDEO,
                size = if (type == 0 || ms <= 0) "" else "${(ms + 500) / 1000} s",
                time = time,
                seconds = if (type == 0 || ms <= 0) null else ((ms + 500) / 1000).toInt(),
                key = "$type/$dir/$num@$t",
                folder = "%03d".format(Locale.ROOT, dir),
            )
        }

        fun address(f: MediaFile): Triple<Int, Int, Int> {
            val p = f.id.split('/')
            return Triple(p[0].toInt(), p[1].toInt(), p[2].toInt())
        }
    }
}
