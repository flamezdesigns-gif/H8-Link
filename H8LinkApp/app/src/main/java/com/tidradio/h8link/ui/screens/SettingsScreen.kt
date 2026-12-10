package com.tidradio.h8link.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tidradio.h8link.model.*
import com.tidradio.h8link.ui.theme.H8Colors

@Composable
fun SettingsScreen(
    liveState: LiveRadioState,
    settings: RadioSettings,
    onUpdateSettings: ((RadioSettings) -> RadioSettings) -> Unit,
    onPullSettings: () -> Unit,
    onPushSettings: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onToggleAutoOptimizeScan: (Boolean) -> Unit
) {
    // Auto-pull real settings once when user opens Setup while BLE-connected
    LaunchedEffect(liveState.isBleConnected) {
        if (liveState.isBleConnected && !liveState.settingsLoadedFromRadio && !liveState.syncInProgress) {
            onPullSettings()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 0. Live 4-Block Sync Header + Automation Switches
        item {
            SettingsCard(title = "LIVE RADIO SETTINGS SYNC", icon = Icons.Rounded.Sync) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPullSettings,
                        enabled = !liveState.syncInProgress,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pull Settings", fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = onPushSettings,
                        enabled = !liveState.syncInProgress,
                        colors = ButtonDefaults.buttonColors(containerColor = H8Colors.CyanTelemetry, contentColor = Color.Black),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Push Settings", fontWeight = FontWeight.Bold)
                    }
                }
                if (liveState.settingsSyncStatus.isNotBlank()) {
                    Text(
                        text = liveState.settingsSyncStatus,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = H8Colors.RxGreen
                    )
                }
                SettingSwitchRow(
                    "Auto-Apply Changes Live",
                    "Push any setting change to your TD-H8 Gen 4 in ~0.4s automatically",
                    liveState.autoSyncSettings,
                    onToggleAutoSync
                )
                SettingSwitchRow(
                    "Auto-Optimize Radio for Fast Scan",
                    "Temporarily pause Dual Watch & Power Save during RAM scans, then restore",
                    liveState.autoOptimizeForScan,
                    onToggleAutoOptimizeScan
                )
            }
        }

        // 1. RF, Squelch, Dual Watch & Power Save
        item {
            SettingsCard(title = "RF, DUAL WATCH & SQUELCH", icon = Icons.Rounded.GraphicEq) {
                SettingSwitchRow(
                    "Dual Watch (TDR)",
                    "Alternate listening between Top (A) and Bottom (B) frequencies",
                    settings.dualWatch
                ) { v -> onUpdateSettings { it.copy(dualWatch = v) } }

                SettingSliderRow("Squelch Level", if (settings.squelchLevel == 0) "OPEN (0)" else "LV ${settings.squelchLevel}", settings.squelchLevel.toFloat(), 0f..9f, 8) { v ->
                    onUpdateSettings { it.copy(squelchLevel = v.toInt()) }
                }

                ChipSelectorRow(
                    label = "Power Save (Battery Save)",
                    options = RadioTables.POWER_SAVE_OPTIONS,
                    selectedIndex = settings.powerSave.coerceIn(0, RadioTables.POWER_SAVE_OPTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(powerSave = idx) } }
                )

                ChipSelectorRow(
                    label = "Radio Step Frequency",
                    options = RadioTables.STEP_SIZES,
                    selectedIndex = settings.stepIndex.coerceIn(0, RadioTables.STEP_SIZES.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(stepIndex = idx) } }
                )

                ChipSelectorRow(
                    label = "Hardware Scan Mode",
                    options = RadioTables.SCAN_MODE_OPTIONS,
                    selectedIndex = settings.scanMode.coerceIn(0, RadioTables.SCAN_MODE_OPTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(scanMode = idx) } }
                )

                SettingSliderRow("Radio VOX Level", if (settings.voxLevel == 0) "OFF" else "LV ${settings.voxLevel}", settings.voxLevel.toFloat(), 0f..5f, 4) { v ->
                    onUpdateSettings { it.copy(voxLevel = v.toInt()) }
                }
                ChipSelectorRow(
                    label = "VOX Delay",
                    options = listOf("1.0s", "2.0s", "3.0s"),
                    selectedIndex = (settings.voxDelaySec - 1).coerceIn(0, 2),
                    onSelect = { idx -> onUpdateSettings { it.copy(voxDelaySec = idx + 1) } }
                )

                SettingSliderRow("Internal Mic Gain", "LV ${settings.micGain}", settings.micGain.toFloat(), 1f..5f, 3) { v ->
                    onUpdateSettings { it.copy(micGain = v.toInt()) }
                }

                ChipSelectorRow(
                    label = "Transmit Timeout Timer (TOT)",
                    options = RadioTables.TOT_OPTIONS.map { if (it == 0) "OFF" else "${it}s" },
                    selectedIndex = RadioTables.TOT_OPTIONS.indexOf(settings.totSeconds).coerceAtLeast(0),
                    onSelect = { idx -> onUpdateSettings { it.copy(totSeconds = RadioTables.TOT_OPTIONS[idx]) } }
                )

                ChipSelectorRow(
                    label = "Tone Burst Frequency",
                    options = RadioTables.TONE_BURST_OPTIONS,
                    selectedIndex = settings.toneBurstIdx.coerceIn(0, RadioTables.TONE_BURST_OPTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(toneBurstIdx = idx) } }
                )

                SettingSwitchRow("Squelch Tail Elimination (STE)", "Suppress burst noise at end of RX", settings.ste) { v ->
                    onUpdateSettings { it.copy(ste = v) }
                }
                SettingSwitchRow("FM Broadcast Interrupt", "Pause FM radio when VFO signal arrives", settings.fmInterrupt) { v ->
                    onUpdateSettings { it.copy(fmInterrupt = v) }
                }
                SettingSwitchRow("Talk Around", "Transmit on RX frequency bypassing repeater", settings.talkAround) { v ->
                    onUpdateSettings { it.copy(talkAround = v) }
                }
            }
        }

        // 2. TX Band Permissions
        item {
            SettingsCard(title = "FREQUENCY BAND PERMISSIONS", icon = Icons.Rounded.Tune) {
                Text("Detected Radio Work Mode: ${settings.workMode.label}", fontSize = 12.sp, color = H8Colors.CyanTelemetry, fontFamily = FontFamily.Monospace)
                SettingSwitchRow("200 MHz Band TX (200TX)", "Allow transmit in 200–260 MHz band", settings.tx200Enable) { v ->
                    onUpdateSettings { it.copy(tx200Enable = v) }
                }
                SettingSwitchRow("350 MHz Band TX (350TX)", "Allow transmit in 300–400 MHz band", settings.tx350Enable) { v ->
                    onUpdateSettings { it.copy(tx350Enable = v) }
                }
                SettingSwitchRow("500 MHz Band TX (500TX)", "Allow transmit above 500 MHz", settings.tx500Enable) { v ->
                    onUpdateSettings { it.copy(tx500Enable = v) }
                }
            }
        }

        // 3. Bluetooth & Odmaster (Verified 0x1F21..0x1F26)
        item {
            SettingsCard(title = "BLUETOOTH & ODMASTER", icon = Icons.Rounded.Bluetooth) {
                ChipSelectorRow(
                    label = "BT Mode (Keep Receiver for Phone Audio + BLE)",
                    options = RadioTables.BT_MODE_OPTIONS,
                    selectedIndex = settings.btMode.coerceIn(0, 1),
                    onSelect = { idx -> onUpdateSettings { it.copy(btMode = idx) } }
                )
                ChipSelectorRow(
                    label = "OD Mode (Odmaster Audio/PTT Routing)",
                    options = OdMode.entries.map { it.label.replace(" Mode", "") },
                    selectedIndex = OdMode.entries.indexOf(settings.odMode).coerceAtLeast(0),
                    onSelect = { idx -> onUpdateSettings { it.copy(odMode = OdMode.entries[idx]) } }
                )
                ChipSelectorRow(
                    label = "OD PTT Routing",
                    options = RadioTables.OD_PTT_OPTIONS,
                    selectedIndex = if (settings.odPtt) 1 else 0,
                    onSelect = { idx -> onUpdateSettings { it.copy(odPtt = idx == 1) } }
                )
                SettingSliderRow("BT Mic Gain", "LV ${settings.btMicGain}", settings.btMicGain.toFloat(), 1f..5f, 3) { v ->
                    onUpdateSettings { it.copy(btMicGain = v.toInt()) }
                }
                SettingSliderRow("BT Speaker Gain", "LV ${settings.btSpkGain}", settings.btSpkGain.toFloat(), 1f..5f, 3) { v ->
                    onUpdateSettings { it.copy(btSpkGain = v.toInt()) }
                }
                SettingSwitchRow(
                    "Radio Bluetooth Enabled",
                    "Warning: turning OFF disconnects H8 Link until re-enabled on radio",
                    settings.btEnabled
                ) { v -> onUpdateSettings { it.copy(btEnabled = v) } }
            }
        }

        // 4. Display, Backlight, Theme & Alerts
        item {
            SettingsCard(title = "DISPLAY, BACKLIGHT & ALERTS", icon = Icons.Rounded.Palette) {
                SettingSliderRow("LCD Brightness", "LV ${settings.brightness}", settings.brightness.toFloat(), 1f..5f, 3) { v ->
                    onUpdateSettings { it.copy(brightness = v.toInt()) }
                }
                ChipSelectorRow(
                    label = "Backlight Timeout",
                    options = RadioTables.BACKLIGHT_OPTIONS.map { it.second },
                    selectedIndex = RadioTables.BACKLIGHT_OPTIONS.indexOfFirst { it.first == settings.backlightSec }.let { if (it < 0) 3 else it },
                    onSelect = { idx -> onUpdateSettings { it.copy(backlightSec = RadioTables.BACKLIGHT_OPTIONS[idx].first) } }
                )
                ChipSelectorRow(
                    label = "Screen Layout Mode",
                    options = RadioTables.DISPLAY_MODE_OPTIONS,
                    selectedIndex = settings.displayMode.coerceIn(0, 2),
                    onSelect = { idx -> onUpdateSettings { it.copy(displayMode = idx) } }
                )
                ChipSelectorRow(
                    label = "Band A Display Type",
                    options = RadioTables.DISP_TYPE_OPTIONS,
                    selectedIndex = settings.dispTypeA.coerceIn(0, 1),
                    onSelect = { idx -> onUpdateSettings { it.copy(dispTypeA = idx) } }
                )
                ChipSelectorRow(
                    label = "Band B Display Type",
                    options = RadioTables.DISP_TYPE_OPTIONS,
                    selectedIndex = settings.dispTypeB.coerceIn(0, 1),
                    onSelect = { idx -> onUpdateSettings { it.copy(dispTypeB = idx) } }
                )
                ChipSelectorRow(
                    label = "Power-On Display",
                    options = RadioTables.PWR_ON_OPTIONS,
                    selectedIndex = settings.pwrOnDisp.coerceIn(0, 2),
                    onSelect = { idx -> onUpdateSettings { it.copy(pwrOnDisp = idx) } }
                )
                ChipSelectorRow(
                    label = "Menu Color Theme (${RadioTables.MENU_COLORS.getOrElse(settings.menuColorIndex) { "Blue" }})",
                    options = RadioTables.MENU_COLORS,
                    selectedIndex = settings.menuColorIndex.coerceIn(0, RadioTables.MENU_COLORS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(menuColorIndex = idx) } }
                )
                ChipSelectorRow(
                    label = "Voice & Menu Language",
                    options = RadioTables.LANGUAGES,
                    selectedIndex = settings.languageIndex.coerceIn(0, RadioTables.LANGUAGES.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(languageIndex = idx) } }
                )
                ChipSelectorRow(
                    label = "Roger Beep",
                    options = RadioTables.ROGER_OPTIONS,
                    selectedIndex = settings.rogerBeep.coerceIn(0, 2),
                    onSelect = { idx -> onUpdateSettings { it.copy(rogerBeep = idx) } }
                )
                SettingSwitchRow("Breathing Status LED", "Pulse top LED gently during standby", settings.breathLed) { v ->
                    onUpdateSettings { it.copy(breathLed = v) }
                }
                SettingSwitchRow("Keypad Beep", "Play tone on radio key presses", settings.keypadBeep) { v ->
                    onUpdateSettings { it.copy(keypadBeep = v) }
                }
                SettingSwitchRow("Auto Keypad Lock", "Automatically lock radio keypad after idle", settings.keypadLock) { v ->
                    onUpdateSettings { it.copy(keypadLock = v) }
                }
                SettingSwitchRow("Voice Prompts", "Speak channel numbers and menu confirmations", settings.voicePrompt) { v ->
                    onUpdateSettings { it.copy(voicePrompt = v) }
                }
            }
        }

        // 5. DTMF, Signaling, Alarm & SMS
        item {
            SettingsCard(title = "DTMF, SIGNALING & SMS", icon = Icons.Rounded.Badge) {
                SettingSwitchRow("DTMF Side Tone", "Hear DTMF tones through speaker while sending", settings.dtmfSideTone) { v ->
                    onUpdateSettings { it.copy(dtmfSideTone = v) }
                }
                SettingSwitchRow("DTMF Decode (DCD)", "Enable selective calling & remote decode", settings.dcd) { v ->
                    onUpdateSettings { it.copy(dcd = v) }
                }
                ChipSelectorRow(
                    label = "DTMF Speed",
                    options = RadioTables.DTMF_SPEED_OPTIONS,
                    selectedIndex = settings.dtmfSpeedIdx.coerceIn(0, RadioTables.DTMF_SPEED_OPTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(dtmfSpeedIdx = idx, dtmfSpeedMs = 80 + idx * 10) } }
                )
                ChipSelectorRow(
                    label = "DTMF Hold (D-Hold)",
                    options = RadioTables.DHOLD_OPTIONS,
                    selectedIndex = settings.dHoldIdx.coerceIn(0, RadioTables.DHOLD_OPTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(dHoldIdx = idx, dHoldSec = idx * 5) } }
                )
                ChipSelectorRow(
                    label = "DTMF Response (D-Rsp)",
                    options = RadioTables.DRSP_OPTIONS,
                    selectedIndex = settings.dRsp.coerceIn(0, RadioTables.DRSP_OPTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(dRsp = idx) } }
                )
                SettingSliderRow(
                    "PTT ID Delay",
                    "${(settings.pttDelayIdx + 1) * 100} ms",
                    settings.pttDelayIdx.toFloat(),
                    0f..29f,
                    28
                ) { v ->
                    val idx = v.toInt().coerceIn(0, 29)
                    onUpdateSettings { it.copy(pttDelayIdx = idx, pttDelayMs = (idx + 1) * 100) }
                }
                ChipSelectorRow(
                    label = "Alarm Mode",
                    options = RadioTables.ALARM_OPTIONS,
                    selectedIndex = settings.alarmMode.coerceIn(0, RadioTables.ALARM_OPTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(alarmMode = idx) } }
                )
                SettingSwitchRow("RF SMS Enabled", "Enable hardware digital SMS messaging on radio", settings.smsEnabled) { v ->
                    onUpdateSettings { it.copy(smsEnabled = v) }
                }
            }
        }

        // 6. Programmable Side & Top Keys (0x0C90..0x0C95)
        item {
            SettingsCard(title = "PROGRAMMABLE SIDE & TOP KEYS", icon = Icons.Rounded.TouchApp) {
                ChipSelectorRow(
                    label = "PF1 Short Press",
                    options = RadioTables.PF_ACTIONS,
                    selectedIndex = settings.pf1Short.coerceIn(0, RadioTables.PF_ACTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(pf1Short = idx) } }
                )
                ChipSelectorRow(
                    label = "PF1 Long Press",
                    options = RadioTables.PF_LONG_ACTIONS,
                    selectedIndex = settings.pf1Long.coerceIn(0, RadioTables.PF_LONG_ACTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(pf1Long = idx) } }
                )
                ChipSelectorRow(
                    label = "PF2 Short Press",
                    options = RadioTables.PF_ACTIONS,
                    selectedIndex = settings.pf2Short.coerceIn(0, RadioTables.PF_ACTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(pf2Short = idx) } }
                )
                ChipSelectorRow(
                    label = "PF2 Long Press",
                    options = RadioTables.PF_LONG_ACTIONS,
                    selectedIndex = settings.pf2Long.coerceIn(0, RadioTables.PF_LONG_ACTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(pf2Long = idx) } }
                )
                ChipSelectorRow(
                    label = "Top Button Short Press",
                    options = RadioTables.PF_LONG_ACTIONS,
                    selectedIndex = settings.topShort.coerceIn(0, RadioTables.PF_LONG_ACTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(topShort = idx) } }
                )
                ChipSelectorRow(
                    label = "Top Button Long Press",
                    options = RadioTables.PF_LONG_ACTIONS,
                    selectedIndex = settings.topLong.coerceIn(0, RadioTables.PF_LONG_ACTIONS.lastIndex),
                    onSelect = { idx -> onUpdateSettings { it.copy(topLong = idx) } }
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ChipSelectorRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, fontSize = 12.sp, color = H8Colors.TextSecondary)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEachIndexed { idx, opt ->
                FilterChip(
                    selected = selectedIndex == idx,
                    onClick = { onSelect(idx) },
                    label = { Text(opt, fontSize = 11.sp, maxLines = 1) }
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = H8Colors.SurfaceCard,
        border = BorderStroke(1.dp, H8Colors.BorderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = H8Colors.AmberPrimary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary, letterSpacing = 1.sp)
            }
            content()
        }
    }
}

@Composable
private fun SettingSwitchRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingSliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            Text(valueText, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry)
        }
        Slider(value = value, onValueChange = onValueChange, valueRange = range, steps = steps)
    }
}
