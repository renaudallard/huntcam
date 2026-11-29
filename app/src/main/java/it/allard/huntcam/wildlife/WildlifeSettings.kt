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

import it.allard.huntcam.R
import it.allard.huntcam.camera.Label
import it.allard.huntcam.camera.Option
import it.allard.huntcam.camera.Setting
import it.allard.huntcam.camera.TimeStyle
import it.allard.huntcam.camera.res

/*
 * The settings of a Wildlife camera, as its app shows them: a fixed list
 * per project id (3012 String1), current values from 3014, and only the
 * image and video sizes and the camera name from the 3031 menu. Every
 * value is sent back as cmd=N&par=V, the name as cmd=9010&str=NAME.
 */

internal const val SET_NAME = "9010"
internal const val SET_FORMAT = "3010"
internal const val SET_DEFAULTS = "3011"

/** What the camera's app accepts as a name. */
internal val CAMERA_NAME = Regex("[A-Za-z0-9]{0,12}")

private val DEFAULT_ORDER = listOf(
    "9001", "1002", "9007", "2002", "9008", "2007", "9002", "9003", "9005", "9012", "9004", "9006",
    "9013", "9014", "9015", "9016", "9009", "2008", "9010", "9017", "3010", "3011",
)
private val RD7000_ORDER = listOf(
    "9001", "9012", "9002", "9004", "1002", "9007", "2002", "9008", "2007", "9003", "2003", "9005",
    "9006", "9013", "9014", "9015", "9016", "9009", "2008", "9010", "9017", "3010", "3011",
)
private val NH01_ORDER = listOf(
    "9001", "9025", "9024", "9007", "9022", "9023", "9008", "2007", "9002", "9003", "9005", "9012",
    "9004", "9006", "9013", "9014", "9015", "9016", "9009", "2008", "9010", "9017", "3010", "3011",
)

/** The app's profile for a project id: some models list other settings. */
internal fun settingsProfile(project: String): String = when (project) {
    "RD7000", "RD7000_V01" -> "RD7000"
    "NH01", "RD5009PRO", "D20" -> "NH01"
    else -> ""
}

/** The 3031 option lists: per command, (Index, Id) pairs. */
internal fun settingsMenus(xml: String): Map<String, List<Pair<String, String>>> {
    val out = LinkedHashMap<String, List<Pair<String, String>>>()
    for (item in Regex("<Item>(.*?)</Item>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
        val body = item.groupValues[1]
        val cmd = Regex("<Cmd>\\s*(\\d+)\\s*</Cmd>").find(body)?.groupValues?.get(1) ?: continue
        val options = Regex("<Option>(.*?)</Option>", RegexOption.DOT_MATCHES_ALL).findAll(body).mapNotNull { o ->
            val tags = xmlTags(o.groupValues[1]).toMap()
            val index = tags["Index"]?.trim() ?: return@mapNotNull null
            index to (tags["Id"] ?: "")
        }.toList()
        out[cmd] = options
    }
    return out
}

/**
 * The rows to show for [values] (3014) and [menus] (3031), for a camera
 * of [project] with BLE chip [chip]. A command the camera does not report
 * is left out.
 */
internal fun wildlifeSettings(
    project: String,
    chip: String,
    values: Map<String, Int>,
    menus: Map<String, List<Pair<String, String>>>,
): List<Setting> {
    val profile = settingsProfile(project)
    val order = when (profile) {
        "RD7000" -> RD7000_ORDER
        "NH01" -> NH01_ORDER
        else -> DEFAULT_ORDER
    }
    val c565 = chip == "565"
    fun v(cmd: String) = values[cmd]
    fun s(cmd: String) = v(cmd)?.toString()
    fun choice(cmd: String, label: Label, labels: List<Label>, enabled: Boolean = true) =
        Setting.Choice(cmd, label, labels.mapIndexed { i, l -> Option("$i", l) }, s(cmd), enabled)
    fun fromMenu(cmd: String, label: Int) = Setting.Choice(
        cmd, res(label), menus[cmd].orEmpty().map { (i, id) -> Option(i, Label.Raw(id)) }, s(cmd),
    )
    val offOn = listOf(res(R.string.set_off), res(R.string.set_on))
    val timelapse = v("9012") == 1
    val timers = v("9006") != 0
    val out = ArrayList<Setting>()
    for (cmd in order) {
        if (cmd !in values) continue
        out += when (cmd) {
            "9001" -> choice(
                cmd, res(if (c565) R.string.set_capture_mode else R.string.set_mode),
                listOf(res(R.string.set_photo), res(R.string.set_video), res(R.string.set_photo_video)),
            )
            "1002" -> fromMenu(cmd, R.string.set_image_size)
            "9024" -> fromMenu(cmd, R.string.set_image_size_day)
            "9025" -> fromMenu(cmd, R.string.set_image_size_night)
            "2002" -> fromMenu(cmd, R.string.set_resolution)
            "9022" -> fromMenu(cmd, R.string.set_resolution_night)
            "9023" -> fromMenu(cmd, R.string.set_resolution_day)
            "9007" -> choice(cmd, res(R.string.set_burst), (1..10).map { Label.Plural(R.plurals.set_photos, it) })
            "9008" -> Setting.Time(cmd, res(R.string.set_record_time), v(cmd), TimeStyle.MIN_SEC, 5, 180)
            "2007" -> choice(cmd, res(R.string.set_record_audio), offOn)
            "2003" -> choice(cmd, res(R.string.set_loop_recording), offOn)
            // Shorter delays are refused outside photo mode, except on 565 chips.
            "9002" -> Setting.Time(
                cmd, res(if (c565) R.string.set_pir_delay else R.string.set_pir_interval), v(cmd),
                TimeStyle.MIN_SEC, if (c565 || v("9001") == 0) 5 else 10, enabled = !timelapse,
            )
            "9003" -> choice(
                cmd, res(R.string.set_pir_sensitivity),
                listOf(res(R.string.set_high), res(R.string.set_medium), res(R.string.set_low)), !timelapse,
            )
            "9005" -> choice(
                cmd, res(if (c565) R.string.set_fill_light else R.string.set_ir_led),
                if (profile.isEmpty()) {
                    listOf(res(R.string.set_auto), res(R.string.set_economy), res(R.string.set_off))
                } else {
                    listOf(res(R.string.set_auto), res(R.string.set_medium), res(R.string.set_low), res(R.string.set_off))
                },
            )
            "9012" -> choice(
                cmd, res(if (c565) R.string.set_trigger_mode else R.string.set_timelapse),
                if (c565) listOf(res(R.string.set_motion), res(R.string.set_timelapse)) else offOn,
            )
            "9004" -> Setting.Time(
                cmd, res(R.string.set_interval_time), v(cmd),
                TimeStyle.HOUR_MIN_SEC, 5, enabled = timelapse,
            )
            "9006" -> choice(cmd, res(R.string.set_work_hours), offOn)
            "9013" -> Setting.Time(cmd, res(R.string.set_timer_start, 1), v(cmd), TimeStyle.TIME_OF_DAY, enabled = timers)
            "9014" -> Setting.Time(cmd, res(R.string.set_timer_end, 1), v(cmd), TimeStyle.TIME_OF_DAY, enabled = timers)
            "9015" -> Setting.Time(cmd, res(R.string.set_timer_start, 2), v(cmd), TimeStyle.TIME_OF_DAY, enabled = timers)
            "9016" -> Setting.Time(cmd, res(R.string.set_timer_end, 2), v(cmd), TimeStyle.TIME_OF_DAY, enabled = timers)
            "9009" -> choice(cmd, res(R.string.set_time_format), listOf(res(R.string.set_12h), res(R.string.set_24h)))
            "2008" -> choice(cmd, res(R.string.set_date_stamp), offOn)
            SET_NAME -> Setting.Text(
                cmd, res(R.string.set_camera_name), menus[cmd]?.firstOrNull()?.second.orEmpty(),
                CAMERA_NAME, res(R.string.set_camera_name_hint),
            )
            "9017" -> choice(cmd, res(R.string.set_wifi_off), (1..3).map { Label.Plural(R.plurals.set_minutes, it) })
            SET_FORMAT -> Setting.Action(cmd, res(R.string.set_format), res(R.string.set_format_question))
            SET_DEFAULTS -> Setting.Action(cmd, res(R.string.set_defaults), res(R.string.set_defaults_question))
            else -> continue
        }
    }
    return out
}
