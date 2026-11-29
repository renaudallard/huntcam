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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.allard.huntcam.AppViewModel
import it.allard.huntcam.R
import it.allard.huntcam.camera.Setting
import it.allard.huntcam.camera.TimeStyle

/** The camera's settings as a list; a tap opens the editor that fits the setting. */
@Composable
fun SettingsTab(vm: AppViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val camera by vm.camera.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Setting?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pickFirmware) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val list = settings
        if (list != null && list.isEmpty()) {
            Text(
                stringResource(R.string.no_settings),
                Modifier.fillMaxWidth().padding(24.dp),
                textAlign = TextAlign.Center,
            )
        }
        if (!list.isNullOrEmpty()) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.padding(12.dp).fillMaxWidth(),
            ) {
                Column {
                    list.forEachIndexed { i, s ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                        SettingRow(s, enabled = s.enabled && !busy) { editing = s }
                    }
                }
            }
        }
        // Only for cameras that say they take firmware over Wi-Fi.
        if (camera?.canUpdateFirmware == true && settings != null) {
            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.padding(horizontal = 12.dp).fillMaxWidth(),
            ) {
                Column(Modifier.fillMaxWidth().clickable(enabled = !busy) { pick.launch(arrayOf("*/*")) }.padding(16.dp)) {
                    Text(stringResource(R.string.firmware_update))
                    Text(
                        stringResource(R.string.firmware_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    FirmwareDialogs(vm)
    editing?.let { s ->
        SettingDialog(s, onCancel = { editing = null }) { value ->
            editing = null
            vm.changeSetting(s.key, value)
        }
    }
}

@Composable
private fun SettingRow(s: Setting, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).alpha(if (s.enabled) 1f else 0.4f)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(s.label.text(), Modifier.weight(1f))
        valueText(s)?.let {
            Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.End)
        }
    }
}

@Composable
private fun valueText(s: Setting): String? = when (s) {
    is Setting.Choice -> s.options.firstOrNull { it.value == s.value }?.label?.text() ?: stringResource(R.string.unknown)
    is Setting.Time -> s.value?.let { timeText(it, s.style) } ?: stringResource(R.string.unknown)
    is Setting.Number -> s.value?.toString() ?: stringResource(R.string.unknown)
    is Setting.Text -> s.value
    is Setting.Secret -> stringResource(if (s.on) R.string.set_on else R.string.set_off)
    is Setting.Action -> null
}

/** Seconds as m:ss or h:mm:ss, or minutes since midnight as hh:mm. */
fun timeText(v: Int, style: TimeStyle): String = when (style) {
    TimeStyle.MIN_SEC -> "%d:%02d".format(v / 60, v % 60)
    TimeStyle.HOUR_MIN_SEC -> "%d:%02d:%02d".format(v / 3600, v / 60 % 60, v % 60)
    TimeStyle.TIME_OF_DAY -> "%02d:%02d".format(v / 60 % 24, v % 60)
}

@Composable
private fun SettingDialog(s: Setting, onCancel: () -> Unit, onDone: (String) -> Unit) {
    when (s) {
        is Setting.Choice -> AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(s.label.text()) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    s.options.forEach { o ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onDone(o.value) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = o.value == s.value, onClick = { onDone(o.value) })
                            Text(o.label.text())
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
        )
        is Setting.Time -> TimeDialog(s, onCancel, onDone)
        is Setting.Number -> {
            var text by rememberSaveable { mutableStateOf(s.value?.toString().orEmpty()) }
            val v = text.toIntOrNull()
            AlertDialog(
                onDismissRequest = onCancel,
                title = { Text(s.label.text()) },
                text = {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { t -> if (t.length <= s.max.toString().length && t.all(Char::isDigit)) text = t },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        supportingText = { Text(stringResource(R.string.set_range, s.min.toString(), s.max.toString())) },
                    )
                },
                confirmButton = {
                    TextButton(onClick = { v?.let { onDone(it.toString()) } }, enabled = v != null && v in s.min..s.max) {
                        Text(stringResource(R.string.ok))
                    }
                },
                dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is Setting.Text -> {
            // The cursor starts after the current value, ready to edit it.
            var text by rememberSaveable(stateSaver = TextFieldValue.Saver) {
                mutableStateOf(TextFieldValue(s.value, TextRange(s.value.length)))
            }
            AlertDialog(
                onDismissRequest = onCancel,
                title = { Text(s.label.text()) },
                text = {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { if (s.pattern.matches(it.text)) text = it },
                        singleLine = true,
                        supportingText = s.hint?.let { { Text(it.text()) } },
                    )
                },
                confirmButton = { TextButton(onClick = { onDone(text.text) }) { Text(stringResource(R.string.ok)) } },
                dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is Setting.Secret -> SecretDialog(s, onCancel, onDone)
        is Setting.Action -> AlertDialog(
            onDismissRequest = onCancel,
            title = { Text(s.label.text()) },
            text = { Text(s.question.text()) },
            confirmButton = { TextButton(onClick = { onDone("1") }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** The go ahead for a picked firmware file, then the update's progress with a way out. */
@Composable
private fun FirmwareDialogs(vm: AppViewModel) {
    val file by vm.firmwareFile.collectAsStateWithLifecycle()
    val update by vm.firmware.collectAsStateWithLifecycle()
    val context = LocalContext.current
    file?.let { f ->
        AlertDialog(
            onDismissRequest = vm::dropFirmware,
            title = { Text(stringResource(R.string.firmware_confirm_title)) },
            text = { Text(stringResource(R.string.firmware_confirm, f.name, Formatter.formatShortFileSize(context, f.image.size.toLong()))) },
            confirmButton = { TextButton(onClick = vm::updateFirmware) { Text(stringResource(R.string.firmware_update)) } },
            dismissButton = { TextButton(onClick = vm::dropFirmware) { Text(stringResource(R.string.cancel)) } },
        )
    }
    update?.let { u ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.firmware_progress_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.firmware_sent, u.sent))
                    LinearProgressIndicator(progress = { u.sent / 100f }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.firmware_applied, u.applied))
                    LinearProgressIndicator(progress = { u.applied / 100f }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = vm::cancelFirmware) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** A new code typed twice, never shown, or the code turned off; what forgetting it costs comes first. */
@Composable
private fun SecretDialog(s: Setting.Secret, onCancel: () -> Unit, onDone: (String) -> Unit) {
    var first by rememberSaveable { mutableStateOf("") }
    var again by rememberSaveable { mutableStateOf("") }
    val valid = s.pattern.matches(first)
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(s.label.text()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(s.warning.text(), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = first,
                    onValueChange = { first = it },
                    label = { Text(stringResource(R.string.secret_new)) },
                    singleLine = true,
                    isError = first.isNotEmpty() && !valid,
                    supportingText = { Text(s.hint.text()) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                OutlinedTextField(
                    value = again,
                    onValueChange = { again = it },
                    label = { Text(stringResource(R.string.secret_again)) },
                    singleLine = true,
                    isError = again.isNotEmpty() && again != first,
                    supportingText = if (again.isNotEmpty() && again != first) {
                        { Text(stringResource(R.string.secret_mismatch)) }
                    } else {
                        null
                    },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                if (s.on) TextButton(onClick = { onDone("") }) { Text(stringResource(R.string.secret_off)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDone(first) }, enabled = valid && again == first) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Hours, minutes and seconds as the style has them, kept within the camera's limits. */
@Composable
private fun TimeDialog(s: Setting.Time, onCancel: () -> Unit, onDone: (String) -> Unit) {
    val v = s.value ?: s.min
    // Each field: its value now, its largest value and its weight in the total.
    val units = when (s.style) {
        TimeStyle.MIN_SEC -> listOf(Triple(v / 60, 59, 60), Triple(v % 60, 59, 1))
        TimeStyle.HOUR_MIN_SEC -> listOf(Triple(v / 3600, 23, 3600), Triple(v / 60 % 60, 59, 60), Triple(v % 60, 59, 1))
        TimeStyle.TIME_OF_DAY -> listOf(Triple(v / 60 % 24, 23, 60), Triple(v % 60, 59, 1))
    }
    val fields = remember(s) { units.map { mutableStateOf("%02d".format(it.first)) } }
    val total = fields.indices.sumOf { (fields[it].value.toIntOrNull() ?: 0) * units[it].third }
    val limits = when {
        s.style == TimeStyle.TIME_OF_DAY -> null
        s.max != Int.MAX_VALUE -> stringResource(R.string.set_range, timeText(s.min, s.style), timeText(s.max, s.style))
        s.min > 0 -> stringResource(R.string.set_at_least, timeText(s.min, s.style))
        else -> null
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(s.label.text()) },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    fields.forEachIndexed { i, f ->
                        if (i > 0) Text(":")
                        OutlinedTextField(
                            value = f.value,
                            onValueChange = { t ->
                                if (t.length <= 2 && t.all(Char::isDigit) && (t.toIntOrNull() ?: 0) <= units[i].second) {
                                    f.value = t
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.width(72.dp),
                        )
                    }
                }
                limits?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { onDone(total.coerceIn(s.min, s.max).toString()) }) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
