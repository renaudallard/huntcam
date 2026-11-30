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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.CameraInfo
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What the camera says about itself, as a settings style list. */
@Composable
fun StatusTab(vm: AppViewModel, info: CameraInfo) {
    val status by vm.status.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.refreshStatus() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Card(
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth(),
        ) {
            val rows = listOf(
                stringResource(R.string.status_model) to info.model.ifEmpty { null },
                stringResource(R.string.status_firmware) to info.firmware.ifEmpty { null },
            ) + info.details.map { (label, value) -> label.text() to value } + listOf(
                stringResource(if (status?.spare != null) R.string.status_main_battery else R.string.status_battery) to
                    batteryText(status, labelled = true),
            ) + listOfNotNull(
                spareText(status)?.let { stringResource(R.string.status_spare) to it },
            ) + listOf(
                stringResource(R.string.status_storage) to storageText(status),
                stringResource(R.string.status_temperature) to temperatureText(status),
            ) + listOfNotNull(status?.clock?.let { stringResource(R.string.status_clock) to it.format(CLOCK) })
            val storage = stringResource(R.string.status_storage)
            rows.forEachIndexed { i, (label, value) ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Row(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(label, modifier = Modifier.weight(1f))
                    Text(
                        value ?: stringResource(R.string.unknown),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier.weight(1.4f),
                    )
                }
                // How full the card is, when the camera tells its size.
                val free = status?.sdFreeBytes
                val total = status?.sdTotalBytes
                if (label == storage && free != null && total != null && total > 0) {
                    LinearProgressIndicator(
                        progress = { (1f - free.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = vm::refreshStatus) { Text(stringResource(R.string.refresh)) }
    }
}

// Made at each use: the app's language may change while it runs.
private val CLOCK: DateTimeFormatter get() = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
