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

package it.allard.huntcam.ui

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import it.allard.huntcam.R
import it.allard.huntcam.camera.Brand
import it.allard.huntcam.camera.CameraStatus
import it.allard.huntcam.camera.CardState
import it.allard.huntcam.camera.Label
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/* Short texts for camera facts, shared by the home cards and the status tab. */

@Composable
fun brandName(b: Brand): String = stringResource(
    when (b) {
        Brand.WILDLIFE -> R.string.brand_wildlife
        Brand.TRAILCAM -> R.string.brand_trailcam
    },
)

/** "Battery 80%" on its own, as on the home cards; with [labelled], just "80%" next to a Battery label. */
@Composable
fun batteryText(s: CameraStatus?, labelled: Boolean = false): String? {
    // Some cameras say they charge without telling the level.
    val pct = s?.batteryPercent ?: return if (s?.charging == true) stringResource(R.string.charging) else null
    val charging = s.charging == true
    val res = when {
        labelled && charging -> R.string.level_charging
        labelled -> R.string.level
        charging -> R.string.battery_charging
        else -> R.string.battery
    }
    return stringResource(res, pct)
}

/** The spare battery's level and whether it is the one in use, or null without one. */
@Composable
fun spareText(s: CameraStatus?): String? {
    val b = s?.spare ?: return null
    val level = b.percent?.let { stringResource(R.string.level, it) } ?: return stringResource(R.string.spare_none)
    return if (b.inUse) stringResource(R.string.spare_in_use, level) else level
}

@Composable
fun storageText(s: CameraStatus?): String? {
    when (s?.card) {
        CardState.MISSING -> return stringResource(R.string.sd_missing)
        CardState.ERROR -> return stringResource(R.string.sd_error)
        else -> {}
    }
    val free = s?.sdFreeBytes ?: return null
    val ctx = LocalContext.current
    val f = Formatter.formatShortFileSize(ctx, free)
    val total = s.sdTotalBytes ?: return stringResource(R.string.sd_free, f)
    return stringResource(R.string.sd_free_of, f, Formatter.formatShortFileSize(ctx, total))
}

@Composable
fun temperatureText(s: CameraStatus?): String? =
    s?.temperatureC?.let { stringResource(R.string.temperature, it, Math.round(it * 9 / 5.0 + 32).toInt()) }

/*
 * [f] in the language the app shows. A language picked for the app alone
 * reaches its configuration at once, but Android's default locale stays the
 * phone's until the process restarts.
 */
@Composable
fun localized(f: DateTimeFormatter): DateTimeFormatter = f.withLocale(LocalConfiguration.current.locales[0])

private val WHEN = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

@Composable
fun whenText(epochMs: Long): String = localized(WHEN).format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

/** The words of a [Label], from resources or as the camera sent them. */
@Composable
fun Label.text(): String = when (this) {
    is Label.Res -> stringResource(id, *args.toTypedArray())
    is Label.Plural -> pluralStringResource(id, count, count)
    is Label.Raw -> text
}
