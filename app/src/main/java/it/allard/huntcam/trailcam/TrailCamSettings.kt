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

import it.allard.huntcam.R
import it.allard.huntcam.camera.Label
import it.allard.huntcam.camera.Option
import it.allard.huntcam.camera.Setting
import it.allard.huntcam.camera.TimeStyle
import it.allard.huntcam.camera.res
import org.json.JSONObject

/*
 * The settings of a TrailCam Wi-Fi camera, as TrailCam Go shows them,
 * read from the 512 reply: lists come from its capability object, rows
 * that do not apply to the mode are greyed out. A change sends 513 with
 * that field alone; sending back the whole reply, as TrailCam Go does on
 * some screens, would also set the camera clock back.
 */

internal const val TC_WORK_START = "workTimeStart"
internal const val TC_WORK_END = "workTimeEnd"
internal const val TC_SYNC = "syncTime"
internal const val TC_FORMAT = "format"
internal const val TC_RESET = "reset"
internal const val TC_UNLOCK = "unlockCode"
internal const val TC_UNLOCK_CHARS = "unlockChars"
internal const val TC_APP_PASSWORD = "appPassword"

/** picResolution codes in TrailCam Go's order. */
private val PICTURES = listOf(
    0 to "2 MP", 1 to "4 MP", 2 to "8 MP", 14 to "12 MP", 3 to "16 MP", 4 to "20 MP", 5 to "24 MP",
    6 to "32 MP", 7 to "36 MP", 8 to "42 MP", 9 to "48 MP", 13 to "50 MP", 15 to "56 MP",
    10 to "60 MP", 11 to "64 MP", 12 to "84 MP",
)

/** videoResolution codes in TrailCam Go's order. */
private val VIDEOS = listOf(
    1 to "720P", 2 to "1080P", 3 to "1296P", 9 to "2K", 4 to "2.7K", 5 to "4K", 8 to "5K", 7 to "6K", 6 to "8K",
)

/** Detection intervals TrailCam Go offers, in seconds. */
private val INTERVALS = listOf(
    5, 10, 15, 20, 30, 40, 50, 60, 120, 180, 240, 300, 360, 420, 480, 540, 600, 900, 1200, 1500, 1800,
    2100, 2400, 2700, 3000, 3300, 3600,
)

private val LANGUAGES = listOf(
    "en" to "English", "de" to "Deutsch", "fr" to "Français", "es" to "Español", "po" to "Português",
    "du" to "Nederlands", "it" to "Italiano", "sv" to "Svenska", "no" to "Norsk", "pl" to "Polski",
    "su" to "Suomi", "da" to "Dansk", "cn" to "简体中文", "kr" to "한국어", "jp" to "日本語", "ru" to "Русский",
    "cz" to "Čeština", "sk" to "Slovenčina", "hr" to "Hrvatski", "bg" to "Български", "ro" to "Română",
    "sl" to "Slovenščina", "hu" to "Magyar",
)

/** Seconds as TrailCam Go words them: seconds, whole minutes, one hour. */
private fun duration(s: Int): Label = when {
    s >= 3600 && s % 3600 == 0 -> Label.Plural(R.plurals.set_hours, s / 3600)
    s >= 60 && s % 60 == 0 -> Label.Plural(R.plurals.set_minutes, s / 60)
    else -> Label.Plural(R.plurals.set_seconds, s)
}

/** [passwordSet] when the camera's app access password is not the default one. */
internal fun trailCamSettings(o: JSONObject, passwordSet: Boolean = false): List<Setting> {
    val cap = o.optJSONObject("capability") ?: JSONObject()
    fun has(k: String) = o.has(k) && !o.isNull(k)
    fun int(k: String): Int? = if (has(k)) o.optInt(k) else null
    fun flag(k: String): Int? = if (has(k)) (if (jsonFlag(o, k)) 1 else 0) else null
    fun supports(k: String) = cap.optBoolean(k, false)
    fun codes(list: String, key: String): Set<String> {
        val a = cap.optJSONArray(list) ?: return emptySet()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.opt(key)?.toString() }.toSet()
    }
    fun choice(key: String, label: Label, options: List<Option>, value: Int?, enabled: Boolean = true) =
        Setting.Choice(key, label, options, value?.toString(), enabled)
    fun options(vararg labels: Label) = labels.mapIndexed { i, l -> Option("$i", l) }
    val offOn = options(res(R.string.set_off), res(R.string.set_on))

    val mode = int("workMode") ?: 0
    val motion = mode == 0 || mode == 3 || mode == 4
    val shoot = int("shootMode") ?: 0
    val photo = mode != 2 && (shoot == 0 || shoot == 2)
    val video = mode == 2 || shoot == 1 || shoot == 2
    val out = ArrayList<Setting>()

    val modes = mutableListOf(
        Option("0", res(R.string.set_motion)),
        Option("1", res(R.string.set_period)),
        Option("2", res(R.string.set_timelapse)),
    )
    if (supports("supportHybridWorkingModel")) {
        modes += Option("3", res(R.string.set_motion_period))
        modes += Option("4", res(R.string.set_motion_timelapse))
    }
    out += choice("workMode", res(R.string.set_mode), modes, int("workMode"))
    out += choice(
        "shootMode", res(R.string.set_photo_or_video),
        options(res(R.string.set_photo), res(R.string.set_video), res(R.string.set_photo_video)), int("shootMode"),
        enabled = mode != 2,
    )
    out += choice(
        "pirSens", res(R.string.set_pir_sensitivity),
        options(res(R.string.set_low), res(R.string.set_medium), res(R.string.set_high)), int("pirSens"), motion,
    )
    out += choice(
        "pirCoolingTime", res(R.string.set_detection_interval), INTERVALS.map { Option("$it", duration(it)) },
        int("pirCoolingTime"), motion,
    )
    if (supports("supportSidePir")) out += choice("sidePirOnOff", res(R.string.set_side_pir), offOn, int("sidePirOnOff"), motion)
    out += Setting.Time(
        "timelapseInterval", res(R.string.set_capture_interval), int("timelapseInterval"), TimeStyle.HOUR_MIN_SEC,
        3, 86399, enabled = mode != 0,
    )
    if ((int("timelapseFps") ?: 0) > 0) {
        out += choice(
            "timelapseFps", res(R.string.set_frame_rate), listOf(2, 5, 10).map { Option("$it", res(R.string.set_fps, it)) },
            int("timelapseFps"), mode == 2,
        )
    }

    // Only what the camera lists; TrailCam Go falls back to a short list when it lists nothing.
    val pics = codes("imgResolutions", "resolution").ifEmpty { setOf("0", "1", "2", "14", "3", "4", "5") }
    out += choice(
        "picResolution", res(R.string.set_image_size),
        PICTURES.filter { "${it.first}" in pics }.map { Option("${it.first}", Label.Raw(it.second)) }, int("picResolution"), photo,
    )
    out += choice(
        "continuousShootCnt", res(R.string.set_burst), (1..5).map { Option("$it", Label.Plural(R.plurals.set_photos, it)) },
        int("continuousShootCnt"), photo,
    )
    val vids = codes("videoResolutions", "resolution").ifEmpty { setOf("1", "2", "3", "4") }
    out += choice(
        "videoResolution", res(R.string.set_resolution),
        VIDEOS.filter { "${it.first}" in vids }.map { Option("${it.first}", Label.Raw(it.second)) }, int("videoResolution"), video,
    )
    // 5 to 59 s, then whole minutes up to what the camera takes.
    val brand = o.optString("customName")
    val maxMin = when {
        (int("maxrecduration") ?: 0) > 0 -> int("maxrecduration")!! / 60
        brand == "HDKing" || o.optString("modelName") == "D61T1A" -> 3
        brand == "FuKe" -> 5
        else -> 10
    }
    val lengths = (5..59) + (1..maxMin).map { it * 60 }
    out += choice(
        "recordDuration", res(R.string.set_record_time), lengths.map { Option("$it", duration(it)) },
        int("recordDuration"), video && mode != 2,
    )
    out += choice("recordAudio", res(R.string.set_record_audio), offOn, int("recordAudio"), video && mode != 2)

    val working = int("workTimeOnOff") == 1
    out += choice("workTimeOnOff", res(R.string.set_work_hours), offOn, int("workTimeOnOff"))
    fun minutes(h: String, m: String) = if (has(h) && has(m)) o.optInt(h) * 60 + o.optInt(m) else null
    out += Setting.Time(
        TC_WORK_START, res(R.string.set_work_start), minutes("workTimeStartHour", "workTimeStartMin"),
        TimeStyle.TIME_OF_DAY, enabled = working,
    )
    out += Setting.Time(
        TC_WORK_END, res(R.string.set_work_end), minutes("workTimeEndHour", "workTimeEndMin"),
        TimeStyle.TIME_OF_DAY, enabled = working,
    )

    out += choice(
        "dateFormat", res(R.string.set_date_format),
        listOf("DD/MM/YYYY", "MM/DD/YYYY", "YYYY/MM/DD").mapIndexed { i, f -> Option("$i", Label.Raw(f)) }, int("dateFormat"),
    )
    out += choice("timeFormat", res(R.string.set_time_format), options(res(R.string.set_24h), res(R.string.set_12h)), int("timeFormat"))
    out += Setting.Action(TC_SYNC, res(R.string.set_sync_time), res(R.string.set_sync_time_question))
    // Loop recording is on when recordMode is 0.
    out += choice(
        "recordMode", res(R.string.set_loop_recording),
        listOf(Option("1", res(R.string.set_off)), Option("0", res(R.string.set_on))), int("recordMode"),
    )
    val langs = codes("languages", "langCode")
    if (langs.isNotEmpty() && has("languageCode")) {
        out += Setting.Choice(
            "languageCode", res(R.string.set_language),
            LANGUAGES.filter { it.first in langs }.map { Option(it.first, Label.Raw(it.second)) }, o.optString("languageCode"),
        )
    }
    if (supports("supportMicVolume")) out += Setting.Number("micVol", res(R.string.set_mic_volume), int("micVol"), 0, 100)
    if (supports("supportSpkVolume")) out += Setting.Number("spkVol", res(R.string.set_speaker_volume), int("spkVol"), 0, 100)
    if (supports("supportInfraRed")) {
        val ir = mutableListOf<Option>()
        if (supports("supportAutoInfraRed")) ir += Option("0", res(R.string.set_auto))
        ir += listOf(Option("1", res(R.string.set_low)), Option("2", res(R.string.set_medium)), Option("3", res(R.string.set_high)))
        out += choice("infraRedLum", res(R.string.set_infrared), ir, int("infraRedLum"))
    }
    if (supports("supportFillLightLedType")) {
        out += choice("starlightNightVision", res(R.string.set_starlight), offOn, flag("starlightNightVision"))
        out += choice(
            "fillLightLedType", res(R.string.set_night_vision),
            options(res(R.string.set_infrared_light), res(R.string.set_white_light), res(R.string.set_smart_light)),
            int("fillLightLedType"),
        )
    }
    if (supports("supportOsdInfo")) out += choice("osdInfoEnable", res(R.string.set_info_bar), offOn, flag("osdInfoEnable"))
    if (supports("supportWiFiLED")) out += choice("WiFiLedEnable", res(R.string.set_wifi_led), offOn, flag("WiFiLedEnable"))
    if (supports("supportScreenOnOff")) {
        out += choice("AppConnectScreenEnable", res(R.string.set_screen), offOn, flag("AppConnectScreenEnable"))
    }
    // Security, as TrailCam Go has it: the camera's own keypad lock, then the login password.
    if (supports("supportLockScreen")) {
        val chars = supports("supportcharacterpasswords")
        out += Setting.Secret(
            if (chars) TC_UNLOCK_CHARS else TC_UNLOCK, res(R.string.set_unlock_code), int("secureCodeOnOff") == 1,
            if (chars) Regex("[0-9a-z]{4}") else Regex("[0-9]{4}"),
            res(if (chars) R.string.set_unlock_chars_hint else R.string.set_unlock_digits_hint),
            res(R.string.set_unlock_warning),
        )
    }
    out += Setting.Secret(
        TC_APP_PASSWORD, res(R.string.set_app_password), passwordSet, Regex("[^\\s]{1,63}"),
        res(R.string.set_app_password_hint), res(R.string.set_app_password_warning),
    )
    out += Setting.Action(TC_FORMAT, res(R.string.set_format), res(R.string.set_format_question))
    out += Setting.Action(TC_RESET, res(R.string.set_defaults), res(R.string.set_defaults_question))
    return out
}

/**
 * What 513 must carry to set [key] to [value]: the language as text, the
 * work hours as an hour and minute pair, anything else as one number.
 * Null for a value that does not fit.
 */
internal fun trailCamChange(key: String, value: String): JSONObject? {
    if (key == "languageCode") return if (value.matches(Regex("[a-z]{2}"))) JSONObject().put(key, value) else null
    // Written as securityCodeOnOff though 512 reads secureCodeOnOff, as TrailCam Go does.
    if (key == TC_UNLOCK || key == TC_UNLOCK_CHARS) {
        val o = JSONObject().put("securityCodeOnOff", if (value.isEmpty()) 0 else 1)
        if (value.isEmpty()) return o
        if (key == TC_UNLOCK) {
            if (!value.matches(Regex("[0-9]{4}"))) return null
            value.forEachIndexed { i, c -> o.put("secureCode$i", c - '0') }
        } else {
            if (!value.matches(Regex("[0-9a-z]{4}"))) return null
            value.forEachIndexed { i, c -> o.put("charsecureCode$i", c.toString()) }
        }
        return o
    }
    val v = value.toIntOrNull() ?: return null
    return when (key) {
        TC_WORK_START -> JSONObject().put("workTimeStartHour", v / 60).put("workTimeStartMin", v % 60)
        TC_WORK_END -> JSONObject().put("workTimeEndHour", v / 60).put("workTimeEndMin", v % 60)
        else -> JSONObject().put(key, v)
    }
}
