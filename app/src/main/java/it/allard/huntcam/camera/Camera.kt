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

package it.allard.huntcam.camera

import it.allard.huntcam.AppLog
import kotlinx.coroutines.flow.Flow
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import java.io.OutputStream
import java.time.LocalDateTime

/** One camera brand behind a common surface the UI talks to. */
interface Camera {
    val name: String
    val state: StateFlow<CameraState>

    /** Wake the camera and bring up the link. Returns when connected or failed. */
    suspend fun connect()

    /** Answer a [CameraState.NeedCode] prompt. */
    fun submitCode(code: String)

    /** Turn the camera's Wi-Fi off and drop the link. */
    suspend fun disconnect()

    /** Drop the link without telling the camera. */
    fun close()

    /**
     * Snap and record keep what live view shows on the phone, as TrailCam
     * Go does for most of its cameras, rather than the camera's own files.
     */
    val capturesOnPhone: Boolean get() = false

    /** Record the live stream into [file] until [stopPhoneRecording]. */
    fun startPhoneRecording(file: File) {}

    /** Finish the recording; false when nothing usable was recorded. */
    fun stopPhoneRecording(): Boolean = false

    /** The camera can send the sound of its live view, see [setLiveSound]. */
    val hasLiveSound: Boolean get() = false

    /** Play the camera's live sound, or stop it. */
    suspend fun setLiveSound(on: Boolean) {}

    suspend fun setMode(mode: CaptureMode): Boolean
    suspend fun takePhoto(): Boolean
    suspend fun setRecording(on: Boolean): Boolean

    /**
     * Where the live view of [mode] can be played from, or null when the
     * camera pushes encoded frames instead, see [startFrames].
     */
    fun liveUrl(mode: CaptureMode): String?

    /** Start pushing live frames to [sink], for cameras without a live URL. */
    suspend fun startFrames(sink: FrameSink) {}

    suspend fun stopFrames() {}

    /** Battery, storage and the like, as far as the camera tells. */
    suspend fun status(): CameraStatus

    /** Fires when the camera told something new that [status] would report. */
    val statusChanged: Flow<Unit> get() = emptyFlow()

    /** Warnings the camera raises, like a flat battery. */
    val alerts: Flow<Alert> get() = emptyFlow()

    /** What the camera says of its own recording, which it may start or stop by itself. */
    val recordingEvents: Flow<RecordingEvent> get() = emptyFlow()

    /** The number a camera shows in photo mode, as its app shows it on live view. */
    val photoCounter: Flow<Int> get() = emptyFlow()

    /** What each mode shoots at, as the camera words it (like "4K P30"), when it says. */
    suspend fun resolutions(): Map<CaptureMode, String> = emptyMap()

    /** The camera's settings, empty when it has none. May leave capture mode, call [setMode] when done. */
    suspend fun settings(): List<Setting> = emptyList()

    /** Change one setting, by its [Setting.key]; true when the camera took it. */
    suspend fun changeSetting(key: String, value: String): Boolean = false

    /** May leave capture mode, call [setMode] afterwards, also when it fails. */
    suspend fun listMedia(): List<MediaFile>

    /** A new listing to read page by page, or null when the camera lists everything at once, see [listMedia]. */
    fun mediaPager(): MediaPager? = null

    suspend fun thumbnail(file: MediaFile): ByteArray?

    /** When [file] was shot, read from the file itself, or null when it does not say. */
    suspend fun captureTime(file: MediaFile): LocalDateTime?

    /** Copy [file] into [out], telling [progress] the percentage done. */
    suspend fun download(file: MediaFile, out: OutputStream, progress: (Int) -> Unit = {})

    /** The name [download]'s copy goes by on the phone. */
    fun savedName(file: MediaFile): String = file.name

    suspend fun delete(file: MediaFile): Boolean

    /** Erase the SD card; true when the camera says it is done. */
    suspend fun formatCard(): Boolean

    /** The camera takes a firmware image over Wi-Fi, see [updateFirmware]. */
    val canUpdateFirmware: Boolean get() = false

    /**
     * Send firmware [image] to the camera, telling [progress] the
     * percentage sent and the percentage the camera took. Returns once the
     * camera confirmed it; the link may be gone after, either way.
     */
    suspend fun updateFirmware(image: ByteArray, progress: (sent: Int, applied: Int) -> Unit) {
        throw IOException("not supported")
    }
}

/** One encoded video frame, Annex B, H.264 or H.265. */
class VideoFrame(
    val data: ByteArray,
    val size: Int,
    val hevc: Boolean,
    val keyFrame: Boolean,
    val width: Int,
    val height: Int,
)

/** Receives live frames on the driver's thread; must not block. */
fun interface FrameSink {
    fun onFrame(frame: VideoFrame)
}

enum class CaptureMode { PHOTO, VIDEO }

enum class Alert { BATTERY_LOW, POWER_OFF_SOON }

sealed interface RecordingEvent {
    /** Recording, [seconds] long so far. */
    data class Running(val seconds: Int) : RecordingEvent

    /** Stopped, by the user, at the set length, or because [cardFull]. */
    data class Stopped(val cardFull: Boolean) : RecordingEvent
}

/** The camera could not shoot: its SD card is missing, or [full]. */
class CardException(val full: Boolean) : IOException(if (full) "SD card full" else "no SD card")

/** A camera's access point. */
data class WifiDetails(val ssid: String, val passphrase: String) {
    // Kept out of the log, which the user may share.
    override fun toString() = "WifiDetails(ssid=$ssid, passphrase=${AppLog.secret(passphrase)})"
}

enum class MediaKind { PHOTO, VIDEO }

/**
 * A file on the camera's SD card. [id] is whatever the driver needs to
 * address it again, the other fields are for display.
 */
data class MediaFile(
    val id: String,
    val name: String,
    val kind: MediaKind,
    val size: String,
    val time: LocalDateTime?,
    /** A video's length in seconds, when the listing tells it. */
    val seconds: Int? = null,
    /**
     * The same for this file while it is on the card: names come back after
     * a format, and [time] may be corrected after listing.
     */
    val key: String = id,
    /** The card folder it is in, as the camera names it. */
    val folder: String? = null,
)

/** What a camera reports about itself; null is unknown. */
data class CameraStatus(
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    val sdFreeBytes: Long? = null,
    val sdTotalBytes: Long? = null,
    val temperatureC: Int? = null,
    /** The camera's own clock when asked, not kept with the card. */
    val clock: LocalDateTime? = null,
    /** Whether a usable SD card is in, when the camera says; not kept with the card. */
    val card: CardState? = null,
    /** A second battery, on cameras that take one; [batteryPercent] is then the main one. */
    val spare: SpareBattery? = null,
)

/** The second battery: its level, null when none is in, and whether the camera runs on it. */
data class SpareBattery(val percent: Int?, val inUse: Boolean)

enum class CardState { OK, MISSING, ERROR }

data class CameraInfo(
    val model: String,
    val firmware: String,
    /** More to show on the Status tab: a label and its value. */
    val details: List<Pair<Label, String>> = emptyList(),
    val mode: CaptureMode,
)

sealed interface CameraState {
    data object Idle : CameraState
    data class Connecting(val step: Step) : CameraState
    /** The camera wants a 4 digit access code, or with [password] its password; [wrong] after a refusal. */
    data class NeedCode(val password: Boolean = false, val wrong: Boolean = false) : CameraState
    data class Connected(val info: CameraInfo) : CameraState
    /** With [wifi], the access point the phone could not join, to join by hand. */
    data class Failed(val reason: String, val wifi: WifiDetails? = null) : CameraState
    data object Disconnected : CameraState

    enum class Step { BLUETOOTH, WAKING, WIFI, SYNC }
}
