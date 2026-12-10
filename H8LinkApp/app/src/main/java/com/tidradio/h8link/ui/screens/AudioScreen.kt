package com.tidradio.h8link.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tidradio.h8link.model.AudioEngineState
import com.tidradio.h8link.model.ChannelMemory
import com.tidradio.h8link.model.LiveRadioState
import com.tidradio.h8link.model.RadioFilterPreset
import com.tidradio.h8link.model.RecordingItem
import com.tidradio.h8link.ui.components.AudioWaveformView
import com.tidradio.h8link.ui.components.StatusPill
import com.tidradio.h8link.ui.theme.H8Colors
import java.util.Locale

@Composable
fun AudioScreen(
    liveState: LiveRadioState,
    audioState: AudioEngineState,
    activeChannel: ChannelMemory,
    onTogglePlayOnPhone: (Boolean) -> Unit,
    onToggleRadioSpeakerMute: (Boolean) -> Unit,
    onReconnectClassicBt: () -> Unit,
    onPhoneGainChange: (Float) -> Unit,
    onSelectFilterPreset: (RadioFilterPreset) -> Unit,
    onToggleNoiseBlanker: (Boolean) -> Unit,
    onToggleAutoNotch: (Boolean) -> Unit,
    onToggleApplyFilterToRecordings: (Boolean) -> Unit,
    onToggleRemoteMic: (Boolean) -> Unit,
    onToggleBtSco: (Boolean) -> Unit,
    onOpenBtSettings: () -> Unit,
    onToggleAutoRecordPtt: (Boolean) -> Unit,
    onToggleAutoRecordRx: (Boolean) -> Unit,
    onRxRecordThresholdChange: (Float) -> Unit,
    onRxRecordHangChange: (Float) -> Unit,
    onToggleRecording: () -> Unit,
    onToggleVox: (Boolean) -> Unit,
    onVoxThresholdChange: (Float) -> Unit,
    onVoxHangChange: (Float) -> Unit,
    onPlayRecording: (RecordingItem) -> Unit,
    onShareRecording: (RecordingItem) -> Unit,
    onDeleteRecording: (RecordingItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Bluetooth Remote Mic & HFP/SCO Audio Bridge Card
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    if (audioState.bluetoothScoActive) H8Colors.CyanTelemetry else H8Colors.BorderSubtle
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.HeadsetMic, contentDescription = null, tint = H8Colors.CyanTelemetry)
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Radio Bluetooth & Cable Audio", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    audioState.btAudioDeviceName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (audioState.isRadioClassicBtAudioDetected || audioState.bluetoothScoActive) H8Colors.RxGreen else H8Colors.TextSecondary
                                )
                            }
                        }
                        StatusPill(
                            text = when {
                                audioState.bluetoothScoActive && audioState.playRadioOnPhoneEnabled -> "BT SCO LIVE"
                                audioState.bluetoothScoActive -> "BT SCO ON"
                                audioState.playRadioOnPhoneEnabled -> "LIVE OUT"
                                audioState.isRadioClassicBtAudioDetected -> "BT READY"
                                else -> "PHONE MIC"
                            },
                            textColor = if (audioState.bluetoothScoActive || audioState.playRadioOnPhoneEnabled || audioState.isRadioClassicBtAudioDetected) H8Colors.RxGreen else H8Colors.TextSecondary,
                            bgColor = if (audioState.bluetoothScoActive || audioState.playRadioOnPhoneEnabled || audioState.isRadioClassicBtAudioDetected) H8Colors.RxGreenDim else H8Colors.SurfaceElevated
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Play Radio Audio on Phone", fontWeight = FontWeight.Bold, color = H8Colors.RxGreen)
                            Text(
                                if (audioState.isRadioClassicBtAudioDetected) {
                                    "Opens BT SCO / cable audio → ${audioState.audioOutputRouteLabel}"
                                } else {
                                    "Routes radio input → ${audioState.audioOutputRouteLabel}"
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(checked = audioState.playRadioOnPhoneEnabled, onCheckedChange = onTogglePlayOnPhone)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Mute Radio Speaker (AT+SPK)", fontWeight = FontWeight.Medium)
                            Text(
                                if (liveState.radioSpeakerMuted) {
                                    "Physical radio speaker amp MUTED (AT+SPK=0)"
                                } else {
                                    "Directly toggles TD-H8 speaker amplifier GPIO via BLE"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (liveState.radioSpeakerMuted) H8Colors.AmberPrimary else H8Colors.TextSecondary
                            )
                        }
                        Switch(
                            checked = liveState.radioSpeakerMuted,
                            enabled = liveState.isBleConnected || liveState.radioSpeakerMuted,
                            onCheckedChange = onToggleRadioSpeakerMute
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Bluetooth HFP / SCO Audio Link", fontWeight = FontWeight.Medium)
                            Text("Connects bidirectional 16 kHz / 8 kHz Classic BT audio channel", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = audioState.bluetoothScoActive, onCheckedChange = onToggleBtSco)
                    }

                    if (audioState.playRadioOnPhoneEnabled) {
                        Column {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Phone Monitor Gain", fontSize = 12.sp, color = H8Colors.TextSecondary)
                                Text(
                                    String.format(Locale.US, "%.1f×", audioState.phoneSpeakerGain),
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = H8Colors.AmberPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Slider(
                                value = audioState.phoneSpeakerGain,
                                onValueChange = onPhoneGainChange,
                                valueRange = 0.4f..6.0f,
                                colors = SliderDefaults.colors(
                                    thumbColor = H8Colors.RxGreen,
                                    activeTrackColor = H8Colors.RxGreen
                                )
                            )
                        }
                    }

                    if (!audioState.isRadioClassicBtAudioDetected) {
                        if (liveState.isBleConnected) {
                            FilledTonalButton(
                                onClick = onReconnectClassicBt,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.BluetoothSearching, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Auto-Reconnect TD-H8 Classic BT Audio", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        OutlinedButton(
                            onClick = onOpenBtSettings,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.BluetoothSearching, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Open Android Bluetooth Settings", fontSize = 12.sp)
                        }
                    }

                    HorizontalDivider(color = H8Colors.BorderSubtle.copy(alpha = 0.5f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keep Mic / Cable Input Active", fontWeight = FontWeight.Medium)
                            Text("Live level meter & instant PTT recording readiness", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = audioState.remoteMicEnabled, onCheckedChange = onToggleRemoteMic)
                    }

                    // Live Waveform & Mic Meter
                    AudioWaveformView(
                        samples = audioState.waveformHistory,
                        isActive = audioState.isRecording || audioState.remoteMicEnabled || audioState.voxHandsFreeEnabled || audioState.playRadioOnPhoneEnabled,
                        accentColor = when {
                            audioState.isRecording -> H8Colors.TxRed
                            audioState.playRadioOnPhoneEnabled -> H8Colors.RxGreen
                            else -> H8Colors.CyanTelemetry
                        },
                        thresholdLine = if (audioState.voxHandsFreeEnabled) audioState.voxThreshold else null
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "LEVEL: ${(audioState.micLevel * 100).toInt()}%  •  ${String.format(Locale.US, "%.1f", audioState.audioDb)} dBFS",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = H8Colors.TextSecondary
                        )
                        if (audioState.voxTriggered) {
                            StatusPill("VOX TX ACTIVE", Color.White, H8Colors.TxRed)
                        }
                    }
                }
            }
        }

        // 2. Real-Time Hiss Filter & Live Audio Cleanup DSP Card
        item {
            val nrActive = audioState.filterPreset != RadioFilterPreset.OFF
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    if (nrActive) H8Colors.RxGreen.copy(alpha = 0.7f) else H8Colors.BorderSubtle
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.AutoFixHigh,
                                contentDescription = null,
                                tint = if (nrActive) H8Colors.RxGreen else H8Colors.TextSecondary
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Live Hiss Filter & Audio Cleanup", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    audioState.filterPreset.desc,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = H8Colors.TextSecondary
                                )
                            }
                        }
                        StatusPill(
                            text = when {
                                !nrActive -> "BYPASS"
                                audioState.activeNotchHz > 0 -> String.format(Locale.US, "NOTCH %.1fk", audioState.activeNotchHz / 1000f)
                                audioState.noiseReductionDb >= 1f -> "NR -${audioState.noiseReductionDb.toInt()} dB"
                                else -> audioState.filterPreset.label.uppercase(Locale.US)
                            },
                            textColor = if (audioState.activeNotchHz > 0) H8Colors.BgObsidian else if (nrActive) H8Colors.RxGreen else H8Colors.TextSecondary,
                            bgColor = if (audioState.activeNotchHz > 0) H8Colors.AmberPrimary else if (nrActive) H8Colors.RxGreenDim else H8Colors.SurfaceElevated
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RadioFilterPreset.entries.forEach { preset ->
                            val selected = audioState.filterPreset == preset
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectFilterPreset(preset) },
                                label = {
                                    Text(
                                        preset.label,
                                        fontSize = 12.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = if (preset == RadioFilterPreset.OFF) H8Colors.SurfaceElevated else H8Colors.RxGreenDim,
                                    selectedLabelColor = if (preset == RadioFilterPreset.OFF) H8Colors.TextPrimary else H8Colors.RxGreen
                                )
                            )
                        }
                    }

                    if (nrActive) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = audioState.noiseBlankerEnabled,
                                onClick = { onToggleNoiseBlanker(!audioState.noiseBlankerEnabled) },
                                label = { Text("AM/CB Noise Blanker", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.FlashOff, contentDescription = null, modifier = Modifier.size(14.dp))
                                },
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                selected = audioState.autoNotchEnabled,
                                onClick = { onToggleAutoNotch(!audioState.autoNotchEnabled) },
                                label = { Text("Auto-Notch", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.GraphicEq, contentDescription = null, modifier = Modifier.size(14.dp))
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Apply Cleanup to Recordings", fontWeight = FontWeight.Medium)
                            Text(
                                if (audioState.applyFilterToRecordings && nrActive) {
                                    "Saved WAV files get voice bandpass + hiss reduction"
                                } else {
                                    "Saved WAV files capture raw unfiltered radio PCM"
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = audioState.applyFilterToRecordings,
                            onCheckedChange = onToggleApplyFilterToRecordings
                        )
                    }
                }
            }
        }

        // 3. QSO WAV Audio Recorder & Auto-RX Capture Card
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    when {
                        audioState.isRecording -> H8Colors.TxRed
                        audioState.autoRecordRxEnabled -> H8Colors.AmberPrimary.copy(alpha = 0.7f)
                        else -> H8Colors.BorderSubtle
                    }
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("QSO WAV Recorder", style = MaterialTheme.typography.titleMedium)
                                if (audioState.isAutoRxRecording) {
                                    StatusPill("AUTO RX", Color.White, H8Colors.TxRed)
                                } else if (audioState.autoRecordRxEnabled) {
                                    StatusPill("RX ARMED", H8Colors.AmberPrimary, H8Colors.AmberDim)
                                }
                            }
                            Text(
                                "Tag: ${activeChannel.rxMhzFormatted()} MHz (${activeChannel.name.ifBlank { "CH${activeChannel.index}" }})",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace
                            )
                            Text(
                                "Source: ${audioState.btAudioDeviceName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (audioState.isRadioClassicBtAudioDetected || audioState.bluetoothScoActive) H8Colors.RxGreen else H8Colors.TextSecondary
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = onToggleRecording,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (audioState.isRecording) H8Colors.TxRed else H8Colors.AmberPrimary,
                                contentColor = if (audioState.isRecording) Color.White else Color.Black
                            ),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                if (audioState.isRecording) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (audioState.isRecording) "Stop (${audioState.recordingElapsedSec}s)" else "Record QSO",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    HorizontalDivider(color = H8Colors.BorderSubtle.copy(alpha = 0.5f))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Record Incoming RX", fontWeight = FontWeight.Bold, color = H8Colors.AmberPrimary)
                            Text("Voice/squelch-activated recording with 0.6 s pre-roll buffer", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = audioState.autoRecordRxEnabled, onCheckedChange = onToggleAutoRecordRx)
                    }

                    if (audioState.autoRecordRxEnabled) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("RX Trigger Threshold", fontSize = 12.sp, color = H8Colors.TextSecondary)
                                Text(
                                    "${audioState.rxRecordThresholdDb.toInt()} dBFS  (live: ${audioState.audioDb.toInt()} dB)",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = H8Colors.AmberPrimary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Slider(
                                value = audioState.rxRecordThresholdDb,
                                onValueChange = onRxRecordThresholdChange,
                                valueRange = -55f..-15f,
                                colors = SliderDefaults.colors(
                                    thumbColor = H8Colors.AmberPrimary,
                                    activeTrackColor = H8Colors.AmberPrimary
                                )
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Silence Hang Delay", fontSize = 12.sp, color = H8Colors.TextSecondary)
                                Text(
                                    "${String.format(Locale.US, "%.1f", audioState.rxRecordHangSec)} s",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = H8Colors.CyanTelemetry,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Slider(
                                value = audioState.rxRecordHangSec,
                                onValueChange = onRxRecordHangChange,
                                valueRange = 1.0f..6.0f
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Record on PTT", fontWeight = FontWeight.Medium)
                            Text("Automatically capture a timestamped WAV file on each app TX", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = audioState.autoRecordOnPtt, onCheckedChange = onToggleAutoRecordPtt)
                    }
                }
            }
        }

        // 4. Hands-Free VOX Auto-PTT Card
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = H8Colors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    if (audioState.voxTriggered) H8Colors.TxRed else H8Colors.BorderSubtle
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("App VOX (Hands-Free Auto-PTT)", style = MaterialTheme.typography.titleMedium)
                            Text("Automatically sends AT+MPTT=1 when voice exceeds threshold", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = audioState.voxHandsFreeEnabled, onCheckedChange = onToggleVox)
                    }

                    if (audioState.voxHandsFreeEnabled) {
                        Text(
                            "Trigger Threshold: ${(audioState.voxThreshold * 100).toInt()}%",
                            fontSize = 12.sp,
                            color = H8Colors.AmberPrimary,
                            fontFamily = FontFamily.Monospace
                        )
                        Slider(
                            value = audioState.voxThreshold,
                            onValueChange = onVoxThresholdChange,
                            valueRange = 0.08f..0.85f
                        )
                        Text(
                            "VOX Hang Delay: ${String.format(Locale.US, "%.1f", audioState.voxHangSec)} s",
                            fontSize = 12.sp,
                            color = H8Colors.CyanTelemetry,
                            fontFamily = FontFamily.Monospace
                        )
                        Slider(
                            value = audioState.voxHangSec,
                            onValueChange = onVoxHangChange,
                            valueRange = 0.5f..4.0f
                        )
                    }
                }
            }
        }

        // 4. Recordings Library Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "QSO RECORDINGS (${audioState.recordings.size})",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = H8Colors.TextSecondary,
                    letterSpacing = 1.sp
                )
                Text("16 kHz PCM WAV", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = H8Colors.TextMuted)
            }
        }

        if (audioState.recordings.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = H8Colors.SurfaceCard,
                    border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = H8Colors.TextMuted, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("No QSO recordings yet", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Tap Record QSO above or key PTT with Auto-Record enabled.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        } else {
            items(audioState.recordings, key = { it.filePath }) { rec ->
                val isPlayingThis = audioState.playingFilePath == rec.filePath && audioState.isPlayingAudio
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = H8Colors.SurfaceCard,
                    border = BorderStroke(1.dp, if (isPlayingThis) H8Colors.RxGreen else H8Colors.BorderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalIconButton(
                                onClick = { onPlayRecording(rec) },
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = if (isPlayingThis) H8Colors.RxGreen else H8Colors.SurfaceElevated,
                                    contentColor = if (isPlayingThis) Color.Black else H8Colors.CyanTelemetry
                                )
                            ) {
                                Icon(
                                    if (isPlayingThis) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = "Play"
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(rec.freqTag, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sec = (rec.durationMs / 1000L).coerceAtLeast(1L)
                                val kb = (rec.sizeBytes / 1024L).coerceAtLeast(1L)
                                Text(
                                    "${rec.timestampLabel} • ${sec}s • ${kb} KB",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            IconButton(onClick = { onShareRecording(rec) }) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share", tint = H8Colors.CyanTelemetry)
                            }
                            IconButton(onClick = { onDeleteRecording(rec) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete", tint = H8Colors.TxRed)
                            }
                        }
                        if (isPlayingThis) {
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { audioState.playbackProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = H8Colors.RxGreen
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}
