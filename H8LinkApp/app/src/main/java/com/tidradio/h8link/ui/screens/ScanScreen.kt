package com.tidradio.h8link.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tidradio.h8link.model.*
import com.tidradio.h8link.ui.components.StatusPill
import com.tidradio.h8link.ui.theme.H8Colors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScanScreen(
    liveState: LiveRadioState,
    audioState: AudioEngineState,
    sweepState: SweepState,
    onSetMode: (SweepMode) -> Unit,
    onSetBankFilter: (ChannelBankFilter) -> Unit,
    onSetHitAction: (SweepHitAction) -> Unit,
    onSelectPreset: (BandSweepPreset) -> Unit,
    onSetCustomRange: (Double, Double, Long, Modulation) -> Unit,
    onSetDwellMs: (Long) -> Unit,
    onSetThresholdDb: (Float) -> Unit,
    onSetAutoNoiseFloor: (Boolean) -> Unit,
    onSetSnrMarginDb: (Float) -> Unit,
    onSetRfThresholdDbm: (Float) -> Unit,
    onSetAutoRecord: (Boolean) -> Unit,
    onSetAutoFingerprint: (Boolean) -> Unit = {},
    onCalibrateFloor: () -> Unit,
    onToggleSweep: () -> Unit,
    onHoldCurrentHit: () -> Unit,
    onResumeFromPause: () -> Unit,
    onClearHits: () -> Unit,
    onTuneHit: (SweepHit) -> Unit,
    onSaveHit: (SweepHit) -> Unit,
    onIgnoreFreq: (Long) -> Unit,
    onClearIgnored: () -> Unit
) {
    var showCustomDialog by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Clean 2-Mode Switcher (Channel Scan | Band Scan)
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            SweepMode.entries.forEachIndexed { idx, mode ->
                SegmentedButton(
                    selected = sweepState.mode == mode,
                    onClick = { onSetMode(mode) },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = SweepMode.entries.size),
                    label = { Text(mode.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
                )
            }
        }

        // 2. Tactical Scanner LCD HUD (Frequency, Live BK4819 S-Meter Bar, Progress & Rate)
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = H8Colors.LcdBackground,
            border = BorderStroke(
                1.5.dp,
                when {
                    sweepState.isPausedOnHit -> H8Colors.RxGreen
                    sweepState.isRunning -> H8Colors.CyanTelemetry.copy(alpha = 0.8f)
                    else -> H8Colors.BorderSubtle
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val useRf = sweepState.usingHardwareRssi
                val liveDbm = if (sweepState.isRunning) sweepState.currentRssiDbm else liveState.rssiDbm
                val isHot = if (useRf) liveDbm >= sweepState.effectiveRfThresholdDbm else audioState.audioDb >= sweepState.thresholdDb

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusPill(
                                text = when {
                                    sweepState.isPausedOnHit -> "ACTIVE SIGNAL"
                                    sweepState.isRunning -> "SCANNING"
                                    else -> "STANDBY"
                                },
                                textColor = when {
                                    sweepState.isPausedOnHit -> H8Colors.BgObsidian
                                    sweepState.isRunning -> H8Colors.BgObsidian
                                    else -> H8Colors.TextSecondary
                                },
                                bgColor = when {
                                    sweepState.isPausedOnHit -> H8Colors.RxGreen
                                    sweepState.isRunning -> H8Colors.CyanTelemetry
                                    else -> H8Colors.SurfaceElevated
                                }
                            )
                            StatusPill(
                                text = if (sweepState.currentFreqHz < 136_000_000L) "AM" else sweepState.modulation.label,
                                textColor = H8Colors.AmberPrimary,
                                bgColor = H8Colors.AmberDim
                            )
                            if (liveState.hasV3DigitalSubsystem || sweepState.usingV3BatchSweep) {
                                StatusPill(
                                    text = "v3 BATCH",
                                    textColor = H8Colors.BgObsidian,
                                    bgColor = H8Colors.CyanTelemetry
                                )
                            } else if (liveState.hasFastTuneFirmware || sweepState.usingFastRamTune) {
                                StatusPill(
                                    text = "RAM ⚡",
                                    textColor = H8Colors.RxGreen,
                                    bgColor = H8Colors.RxGreenDim
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${String.format(Locale.US, "%3.5f", sweepState.currentFreqHz / 1_000_000.0)} MHz",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 24.sp,
                            color = if (sweepState.isPausedOnHit) H8Colors.RxGreen else H8Colors.AmberPrimary
                        )
                        Text(
                            text = sweepState.statusText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = H8Colors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StatusPill(
                            text = if (useRf) "$liveDbm dBm • ${formatSUnit(liveDbm)}" else String.format(Locale.US, "%.0f dBFS", audioState.audioDb),
                            textColor = if (isHot) H8Colors.BgObsidian else H8Colors.CyanTelemetry,
                            bgColor = if (isHot) H8Colors.RxGreen else H8Colors.CyanDim
                        )
                        if (useRf) {
                            Text(
                                text = String.format(Locale.US, "FLR %.0f • TRG %.0f", sweepState.rfNoiseFloorDbm, sweepState.effectiveRfThresholdDbm),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                color = H8Colors.TextMuted
                            )
                        }
                        if (sweepState.isRunning && sweepState.scanRateChPerSec > 0.05f) {
                            Text(
                                text = String.format(Locale.US, "%.1f ch/s • PASS %d", sweepState.scanRateChPerSec, sweepState.sweepPassCount),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                color = H8Colors.CyanTelemetry
                            )
                        }
                    }
                }

                // Live BK4819 S-Meter Bar with Adaptive Floor & Trigger Markers
                val sigNorm = if (useRf) {
                    ((liveDbm + 135f) / 90f).coerceIn(0.02f, 1f)
                } else {
                    ((audioState.audioDb + 78f) / 62f).coerceIn(0.02f, 1f)
                }
                val trigNorm = if (useRf) {
                    ((sweepState.effectiveRfThresholdDbm + 135f) / 90f).coerceIn(0.05f, 0.95f)
                } else {
                    ((sweepState.thresholdDb + 78f) / 62f).coerceIn(0.05f, 0.95f)
                }
                val floorNorm = if (useRf) {
                    ((sweepState.rfNoiseFloorDbm + 135f) / 90f).coerceIn(0.02f, 0.90f)
                } else -1f

                ScannerSignalMeterBar(
                    signalNorm = sigNorm,
                    thresholdNorm = trigNorm,
                    floorNorm = floorNorm,
                    isHot = isHot,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF040B13))
                )

                // Scan Pass Progress Strip
                val progress = if (sweepState.totalSteps > 0) {
                    ((sweepState.currentStepIndex + 1).toFloat() / sweepState.totalSteps).coerceIn(0f, 1f)
                } else 0f
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    LinearProgressIndicator(
                        progress = { if (sweepState.isRunning) progress else 0f },
                        color = if (sweepState.isPausedOnHit) H8Colors.RxGreen else H8Colors.CyanTelemetry,
                        trackColor = Color(0xFF0A1624),
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = if (sweepState.isRunning) "CH ${sweepState.currentStepIndex + 1} / ${sweepState.totalSteps}" else "${sweepState.totalSteps} channels queued",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            color = H8Colors.TextMuted
                        )
                        Text(
                            text = if (liveState.hasLiveHardwareRssi || liveState.connectionState == ConnectionState.SIMULATED) {
                                "LIVE BK4819 RSSI ENGINE"
                            } else {
                                "AUDIO FALLBACK"
                            },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.sp,
                            color = H8Colors.RxGreen
                        )
                    }
                }
            }
        }

        // 2b. Live v3.1 Spectrum Analyzer & SDR Thermal Waterfall (shown automatically during/after Batch Sweep!)
        if (sweepState.spectrumBins.isNotEmpty()) {
            LiveSpectrumWaterfallCard(
                bins = sweepState.spectrumBins,
                waterfall = sweepState.spectrumWaterfall,
                noiseFloorDbm = sweepState.rfNoiseFloorDbm,
                thresholdDbm = sweepState.effectiveRfThresholdDbm
            )
        }

        // 3. Active Signal Hold Banner (Hold Forever / Skip / Lockout)
        if (sweepState.isPausedOnHit) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = H8Colors.RxGreenDim.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, H8Colors.RxGreen),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("ACTIVE TRANSMISSION", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = H8Colors.RxGreen)
                            Text(
                                "${sweepState.currentChannelLabel} • ${String.format(Locale.US, "%.5f MHz", sweepState.currentFreqHz / 1e6)}",
                                fontFamily = FontFamily.Monospace,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = onHoldCurrentHit,
                            colors = ButtonDefaults.buttonColors(containerColor = H8Colors.AmberPrimary, contentColor = Color.Black),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f).height(34.dp)
                        ) { Text("Hold Here", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold) }
                        FilledTonalButton(
                            onClick = onResumeFromPause,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f).height(34.dp)
                        ) { Text("Skip →", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            onClick = { onIgnoreFreq(sweepState.currentFreqHz) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) { Text("Lockout", fontSize = 11.sp) }
                    }
                }
            }
        }

        // 4. Primary Start / Stop Scan & Calibrate Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onToggleSweep,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (sweepState.isRunning) H8Colors.TxRed else H8Colors.AmberPrimary,
                    contentColor = if (sweepState.isRunning) Color.White else Color.Black
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Icon(
                    if (sweepState.isRunning) Icons.Rounded.Stop else Icons.Rounded.Radar,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (sweepState.isRunning) "STOP SCANNER" else when (sweepState.mode) {
                        SweepMode.CHANNEL_BANK -> "START CHANNEL SCAN"
                        SweepMode.BAND_VFO -> "START BAND SCAN"
                    },
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp
                )
            }
            FilledTonalButton(
                onClick = onCalibrateFloor,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.height(48.dp),
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) {
                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Calibrate", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 5. Channel Bank Picker OR Band Preset Picker
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = H8Colors.SurfaceCard,
            border = BorderStroke(1.dp, H8Colors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sweepState.mode == SweepMode.CHANNEL_BANK) {
                    Text("SAVED CHANNEL BANK", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextSecondary, letterSpacing = 1.sp)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChannelBankFilter.entries.forEach { bank ->
                            FilterChip(
                                selected = sweepState.bankFilter == bank,
                                onClick = { onSetBankFilter(bank) },
                                label = { Text(bank.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                            )
                        }
                    }
                    Text(
                        text = "Scans programmed memories in '${sweepState.bankFilter.label}' using live BK4819 RSSI.",
                        fontSize = 11.sp,
                        color = H8Colors.TextMuted
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("BAND PRESETS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextSecondary, letterSpacing = 1.sp)
                        TextButton(
                            onClick = { showCustomDialog = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Custom Range", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RadioTables.SWEEP_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = sweepState.selectedPresetId == preset.id,
                                onClick = { onSelectPreset(preset) },
                                label = { Text(preset.name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                            )
                        }
                    }
                    Text(
                        text = String.format(
                            Locale.US,
                            "Range: %.3f – %.3f MHz • Step %.1fk • %s (%d ch)",
                            sweepState.startFreqHz / 1e6,
                            sweepState.endFreqHz / 1e6,
                            sweepState.stepHz / 1000.0,
                            sweepState.modulation.label,
                            sweepState.totalSteps
                        ),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = H8Colors.CyanTelemetry
                    )
                }
            }
        }

        // 6. Detector, Hit Action & Auto-Record Controls
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = H8Colors.SurfaceCard,
            border = BorderStroke(1.dp, H8Colors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("SCANNER SETTINGS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextSecondary, letterSpacing = 1.sp)
                    FilterChip(
                        selected = sweepState.autoNoiseFloor,
                        onClick = { onSetAutoNoiseFloor(!sweepState.autoNoiseFloor) },
                        label = { Text(if (sweepState.autoNoiseFloor) "Auto-Floor CFAR" else "Manual dBm", fontSize = 10.sp) }
                    )
                }

                // Hit Action Chips
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("ON HIT:", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextMuted)
                    SweepHitAction.entries.forEach { act ->
                        FilterChip(
                            selected = sweepState.hitAction == act,
                            onClick = { onSetHitAction(act) },
                            label = { Text(act.label, fontSize = 11.sp) }
                        )
                    }
                }

                // RF Threshold / SNR Margin Slider
                if (sweepState.usingHardwareRssi) {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = if (sweepState.autoNoiseFloor) "Signal Margin Above Floor" else "Manual RF Trigger",
                                fontSize = 12.sp,
                                color = H8Colors.TextPrimary
                            )
                            Text(
                                text = if (sweepState.autoNoiseFloor) {
                                    String.format(Locale.US, "+%.0f dB (→ %.0f dBm)", sweepState.snrMarginDb, sweepState.effectiveRfThresholdDbm)
                                } else {
                                    String.format(Locale.US, "%.0f dBm (%s)", sweepState.rfThresholdDbm, formatSUnit(sweepState.rfThresholdDbm.toInt()))
                                },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = H8Colors.AmberPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (sweepState.autoNoiseFloor) {
                            Slider(
                                value = sweepState.snrMarginDb,
                                onValueChange = onSetSnrMarginDb,
                                valueRange = 4f..24f,
                                colors = SliderDefaults.colors(
                                    thumbColor = H8Colors.AmberPrimary,
                                    activeTrackColor = H8Colors.RxGreen,
                                    inactiveTrackColor = H8Colors.SurfaceElevated
                                )
                            )
                        } else {
                            Slider(
                                value = sweepState.rfThresholdDbm,
                                onValueChange = onSetRfThresholdDbm,
                                valueRange = -128f..-45f,
                                colors = SliderDefaults.colors(
                                    thumbColor = H8Colors.AmberPrimary,
                                    activeTrackColor = H8Colors.RxGreen,
                                    inactiveTrackColor = H8Colors.SurfaceElevated
                                )
                            )
                        }
                    }
                } else {
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Audio Trigger Threshold", fontSize = 12.sp, color = H8Colors.TextPrimary)
                            Text(
                                String.format(Locale.US, "%.0f dBFS", sweepState.thresholdDb),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                color = H8Colors.AmberPrimary,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Slider(
                            value = sweepState.thresholdDb,
                            onValueChange = onSetThresholdDb,
                            valueRange = -70f..-10f
                        )
                    }
                }

                // Speed & Auto-REC Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("SPEED:", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextMuted)
                        listOf("Fast" to 210L, "Std" to 280L, "Deep" to 500L).forEach { (lbl, ms) ->
                            FilterChip(
                                selected = sweepState.dwellMs == ms,
                                onClick = { onSetDwellMs(ms) },
                                label = { Text(lbl, fontFamily = FontFamily.Monospace, fontSize = 10.sp) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        FilterChip(
                            selected = sweepState.autoFingerprintHits,
                            onClick = { onSetAutoFingerprint(!sweepState.autoFingerprintHits) },
                            label = { Text("Auto-Tone", fontSize = 10.sp) }
                        )
                        FilterChip(
                            selected = sweepState.autoRecordHits,
                            onClick = { onSetAutoRecord(!sweepState.autoRecordHits) },
                            label = { Text("Auto-REC", fontSize = 10.sp) }
                        )
                    }
                }
            }
        }

        // 7. Found Channels Activity Log
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = H8Colors.SurfaceCard,
            border = BorderStroke(1.dp, H8Colors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "FOUND CHANNELS LOG (${sweepState.hits.size})",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = H8Colors.RxGreen,
                            letterSpacing = 1.sp
                        )
                        if (sweepState.ignoredFreqsHz.isNotEmpty()) {
                            TextButton(
                                onClick = onClearIgnored,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.height(24.dp)
                            ) {
                                Text("Unlock (${sweepState.ignoredFreqsHz.size})", fontSize = 10.sp)
                            }
                        }
                    }
                    if (sweepState.hits.isNotEmpty()) {
                        TextButton(
                            onClick = onClearHits,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.height(26.dp)
                        ) { Text("Clear", fontSize = 11.sp) }
                    }
                }

                if (sweepState.hits.isEmpty()) {
                    Text(
                        text = "No active channels logged yet. Pick a Channel Bank or Band Preset (try NOAA WX for a quick test!) and tap Start Scan.",
                        fontSize = 12.sp,
                        color = H8Colors.TextMuted
                    )
                } else {
                    sweepState.hits.forEach { hit ->
                        FoundChannelCard(
                            hit = hit,
                            onTune = { onTuneHit(hit) },
                            onSave = { onSaveHit(hit) },
                            onIgnore = { onIgnoreFreq(hit.freqHz) }
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showCustomDialog) {
        CustomScanRangeDialog(
            initialStartMhz = sweepState.startFreqHz / 1_000_000.0,
            initialEndMhz = sweepState.endFreqHz / 1_000_000.0,
            initialStepHz = sweepState.stepHz,
            initialMod = sweepState.modulation,
            onDismiss = { showCustomDialog = false },
            onApply = { s, e, st, mod ->
                onSetCustomRange(s, e, st, mod)
                showCustomDialog = false
            }
        )
    }
}

@Composable
private fun ScannerSignalMeterBar(
    signalNorm: Float,
    thresholdNorm: Float,
    floorNorm: Float,
    isHot: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val segs = 30
        val segW = (w / segs) * 0.78f
        val gap = (w / segs) * 0.22f
        val litCount = (signalNorm.coerceIn(0f, 1f) * segs).toInt()

        for (i in 0 until segs) {
            val frac = (i + 0.5f) / segs
            val lit = i < litCount
            val color = when {
                !lit -> Color(0xFF102030)
                frac >= 0.78f -> Color(0xFFFFB300)
                frac >= thresholdNorm -> Color(0xFF00E676)
                else -> Color(0xFF00C8FF)
            }
            drawRect(
                color = color,
                topLeft = Offset(i * (w / segs) + gap * 0.5f, 3f),
                size = Size(segW, h - 6f)
            )
        }

        // Subtle cyan floor marker
        if (floorNorm in 0.02f..0.95f) {
            val fx = floorNorm * w
            drawLine(color = Color(0xFF00D4FF), start = Offset(fx, 0f), end = Offset(fx, h), strokeWidth = 2f)
        }
        // Bright red/amber trigger threshold marker
        val tx = thresholdNorm.coerceIn(0.05f, 0.95f) * w
        drawLine(
            color = if (isHot) Color(0xFFFFB300) else Color(0xFFFF5252),
            start = Offset(tx, 0f),
            end = Offset(tx, h),
            strokeWidth = 2.5f
        )
    }
}

@Composable
private fun FoundChannelCard(
    hit: SweepHit,
    onTune: () -> Unit,
    onSave: () -> Unit,
    onIgnore: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = H8Colors.SurfaceElevated,
        border = BorderStroke(1.dp, H8Colors.RxGreen.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${hit.freqMhzFormatted()} MHz",
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                            color = H8Colors.AmberPrimary
                        )
                        StatusPill(hit.modulation.label, H8Colors.CyanTelemetry, H8Colors.CyanDim)
                        StatusPill("×${hit.hitCount}", H8Colors.BgObsidian, H8Colors.RxGreen)
                    }
                    if (hit.signalTypeTag.isNotBlank() || hit.detectedSubAudio.type != SubAudioType.NONE || hit.detectedDtmf.isNotBlank()) {
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (hit.signalTypeTag.isNotBlank()) {
                                val tagColor = when (hit.signalTypeTag) {
                                    "VOICE" -> H8Colors.RxGreen
                                    "FSK", "DTMF" -> H8Colors.AmberPrimary
                                    else -> H8Colors.CyanTelemetry
                                }
                                StatusPill(hit.signalTypeTag, tagColor, tagColor.copy(alpha = 0.16f))
                            }
                            if (hit.detectedSubAudio.type != SubAudioType.NONE) {
                                StatusPill(
                                    hit.detectedSubAudio.shortTag(),
                                    H8Colors.AmberPrimary,
                                    H8Colors.AmberDim
                                )
                            } else if (hit.fingerprinted) {
                                StatusPill("CSQ", H8Colors.TextMuted, H8Colors.LcdBackground)
                            }
                            if (hit.detectedDtmf.isNotBlank()) {
                                StatusPill("DTMF ${hit.detectedDtmf}", H8Colors.BgObsidian, H8Colors.AmberPrimary)
                            }
                        }
                    }
                    Text(
                        text = if (hit.isHardwareRssi) {
                            "${hit.label} • ${String.format(Locale.US, "%.0f", hit.peakDb)} dBm (${hit.sUnitLabel()}) • +${String.format(Locale.US, "%.0f", hit.snrDb)} dB • ${hit.activeSec}s • ${hit.lastHeard}"
                        } else {
                            "${hit.label} • Peak ${String.format(Locale.US, "%.0f", hit.peakDb)} dB • ${hit.lastHeard}"
                        },
                        fontSize = 11.sp,
                        color = H8Colors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            LinearProgressIndicator(
                progress = { hit.peakNorm.coerceIn(0.05f, 1f) },
                color = H8Colors.RxGreen,
                trackColor = H8Colors.LcdBackground,
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp))
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onTune,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.weight(1f).height(32.dp)
                ) {
                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Tune", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                FilledTonalButton(
                    onClick = onSave,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                    modifier = Modifier.weight(1.1f).height(32.dp)
                ) {
                    Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = hit.savedToChannel?.let { String.format(Locale.US, "CH%03d ✓", it) } ?: "Save CH",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(
                    onClick = onIgnore,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Icon(Icons.Rounded.Block, contentDescription = null, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun CustomScanRangeDialog(
    initialStartMhz: Double,
    initialEndMhz: Double,
    initialStepHz: Long,
    initialMod: Modulation,
    onDismiss: () -> Unit,
    onApply: (Double, Double, Long, Modulation) -> Unit
) {
    var startStr by remember { mutableStateOf(String.format(Locale.US, "%.4f", initialStartMhz)) }
    var endStr by remember { mutableStateOf(String.format(Locale.US, "%.4f", initialEndMhz)) }
    var stepHz by remember { mutableStateOf(initialStepHz) }
    var mod by remember { mutableStateOf(initialMod) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = H8Colors.SurfaceCard,
        title = { Text("Custom Scan Range (18–999 MHz)", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = startStr,
                    onValueChange = { startStr = it },
                    label = { Text("Start Freq (MHz)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = endStr,
                    onValueChange = { endStr = it },
                    label = { Text("End Freq (MHz)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("5k" to 5_000L, "12.5k" to 12_500L, "25k" to 25_000L, "50k" to 50_000L, "100k" to 100_000L).forEach { (lbl, hz) ->
                        FilterChip(
                            selected = stepHz == hz,
                            onClick = { stepHz = hz },
                            label = { Text(lbl, fontSize = 11.sp) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Modulation.entries.forEach { m ->
                        FilterChip(
                            selected = mod == m,
                            onClick = { mod = m },
                            label = { Text(m.label) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val s = startStr.toDoubleOrNull() ?: initialStartMhz
                val e = endStr.toDoubleOrNull() ?: initialEndMhz
                if (e >= s) onApply(s, e, stepHz, mod)
            }) { Text("Apply Range") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun LiveSpectrumWaterfallCard(
    bins: List<Pair<Long, Int>>,
    waterfall: List<List<Int>>,
    noiseFloorDbm: Float,
    thresholdDbm: Float
) {
    val peak = bins.maxByOrNull { it.second } ?: return
    val startMhz = bins.first().first / 1_000_000.0
    val endMhz = bins.last().first / 1_000_000.0
    val midMhz = (startMhz + endMhz) / 2.0

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = H8Colors.LcdBackground,
        border = BorderStroke(1.dp, H8Colors.CyanTelemetry.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "LIVE SPECTRUM & WATERFALL",
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    color = H8Colors.CyanTelemetry,
                    letterSpacing = 1.sp
                )
                StatusPill(
                    text = String.format(Locale.US, "PEAK %.4f • %d dBm", peak.first / 1e6, peak.second),
                    textColor = H8Colors.BgObsidian,
                    bgColor = if (peak.second >= thresholdDbm) H8Colors.RxGreen else H8Colors.AmberPrimary
                )
            }

            // Real-Time Bar Spectrum (-132 dBm .. -52 dBm)
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(84.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xFF040B13))
            ) {
                val n = bins.size.coerceAtLeast(1)
                val barW = size.width / n
                val minDb = -132f
                val spanDb = 80f

                fun dbToY(db: Float): Float {
                    val norm = ((db - minDb) / spanDb).coerceIn(0.02f, 1f)
                    return size.height * (1f - norm)
                }

                // Subtle horizontal grid lines
                for (g in 1..3) {
                    val gy = size.height * (g / 4f)
                    drawLine(Color(0xFF0F2236), Offset(0f, gy), Offset(size.width, gy), strokeWidth = 1f)
                }

                // Draw RF spectrum bars
                bins.forEachIndexed { idx, (_, dbm) ->
                    val topY = dbToY(dbm.toFloat())
                    val isHot = dbm >= thresholdDbm
                    val color = when {
                        dbm >= thresholdDbm + 14f -> Color(0xFFFF5252)
                        isHot -> H8Colors.RxGreen
                        dbm >= noiseFloorDbm + 3f -> H8Colors.CyanTelemetry
                        else -> Color(0xFF1D4E6E)
                    }
                    val pad = if (barW > 4f) 1.5f else 0.5f
                    drawRect(
                        color = color,
                        topLeft = Offset(idx * barW + pad / 2f, topY),
                        size = Size((barW - pad).coerceAtLeast(1f), (size.height - topY).coerceAtLeast(1f))
                    )
                }

                // Noise floor (cyan) & trigger threshold (amber) lines
                val floorY = dbToY(noiseFloorDbm)
                val trigY = dbToY(thresholdDbm)
                drawLine(H8Colors.CyanTelemetry.copy(alpha = 0.65f), Offset(0f, floorY), Offset(size.width, floorY), strokeWidth = 1.5f)
                drawLine(H8Colors.AmberPrimary.copy(alpha = 0.85f), Offset(0f, trigY), Offset(size.width, trigY), strokeWidth = 2f)
            }

            // Scrolling SDR Thermal Waterfall (up to 18 passes)
            if (waterfall.isNotEmpty()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF030810))
                ) {
                    val rows = waterfall.size.coerceAtLeast(1)
                    val rowH = size.height / 18f
                    val cols = bins.size.coerceAtLeast(1)
                    val colW = size.width / cols
                    for (r in 0 until rows) {
                        val rowData = waterfall[r]
                        val y = r * rowH
                        for (c in 0 until minOf(cols, rowData.size)) {
                            val rel = ((rowData[c] - noiseFloorDbm) / 36f).coerceIn(0f, 1f)
                            val col = when {
                                rel < 0.15f -> Color(0xFF061322)
                                rel < 0.35f -> Color(0xFF0B3B5E)
                                rel < 0.55f -> Color(0xFF00B8D4)
                                rel < 0.78f -> Color(0xFF00E676)
                                rel < 0.92f -> Color(0xFFFFB300)
                                else -> Color(0xFFFF3D00)
                            }
                            drawRect(
                                color = col,
                                topLeft = Offset(c * colW, y),
                                size = Size(colW + 0.5f, rowH + 0.5f)
                            )
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(String.format(Locale.US, "%.3f", startMhz), fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = H8Colors.TextMuted)
                Text(String.format(Locale.US, "%.3f MHz (%d bins)", midMhz, bins.size), fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = H8Colors.TextSecondary)
                Text(String.format(Locale.US, "%.3f", endMhz), fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = H8Colors.TextMuted)
            }
        }
    }
}
