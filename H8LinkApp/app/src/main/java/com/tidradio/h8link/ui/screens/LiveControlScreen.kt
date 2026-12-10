package com.tidradio.h8link.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tidradio.h8link.model.*
import com.tidradio.h8link.ui.components.DualVfoFaceplate
import com.tidradio.h8link.ui.components.StatusPill
import com.tidradio.h8link.ui.components.TactilePttButton
import com.tidradio.h8link.ui.theme.H8Colors
import java.util.Locale
import kotlin.math.roundToInt

private val FINE_TUNE_STEPS: List<Pair<String, Long>> = listOf(
    "0.5k" to 500L,
    "2.5k" to 2_500L,
    "5k" to 5_000L,
    "6.25k" to 6_250L,
    "8.33k" to 8_330L,
    "10k" to 10_000L,
    "12.5k" to 12_500L,
    "25k" to 25_000L,
    "50k" to 50_000L,
    "100k" to 100_000L,
    "1M" to 1_000_000L
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveControlScreen(
    liveState: LiveRadioState,
    settings: RadioSettings,
    audioState: AudioEngineState,
    channels: List<ChannelMemory>,
    channelA: ChannelMemory,
    channelB: ChannelMemory,
    onSelectVfo: (Int) -> Unit,
    onPttPress: () -> Unit,
    onPttRelease: () -> Unit,
    onToggleLatch: () -> Unit,
    onStepChannel: (Int) -> Unit,
    onSetFineTuneMode: (Boolean) -> Unit,
    onSetFineTuneStepHz: (Long) -> Unit,
    onNudgeFrequency: (Int) -> Unit,
    onSetFrequencyDirect: (Double) -> Unit,
    onTuneChannel: (Int) -> Unit,
    onCyclePower: () -> Unit,
    onToggleModulation: () -> Unit,
    onToggleBandwidth: () -> Unit,
    onApplyOffset: (Double?) -> Unit,
    onSetSubAudio: (SubAudio) -> Unit,
    onWriteRadio: () -> Unit,
    onLinkClassicSpp: () -> Unit,
    onOpenBtSettings: () -> Unit,
    onToggleBgMode: () -> Unit,
    onQueryRadio: () -> Unit,
    onToggleRemoteMic: () -> Unit,
    onToggleRecord: () -> Unit,
    onDtmfKey: (Char, Boolean) -> Unit,
    onToneBurst1750: () -> Unit,
    onPowerOff: () -> Unit,
    onToggleDualWatch: () -> Unit = {},
    onToggleSquelch: () -> Unit = {}
) {
    var showDtmfSheet by remember { mutableStateOf(false) }
    var showPowerOffDialog by remember { mutableStateOf(false) }
    var showDirectFreqDialog by remember { mutableStateOf(false) }
    var showQuickToneSheet by remember { mutableStateOf(false) }
    var showQuickOffsetSheet by remember { mutableStateOf(false) }

    val scroll = rememberScrollState()
    val haptic = LocalHapticFeedback.current
    val activeCh = if (liveState.activeVfo == 0) channelA else channelB
    val activeChannels = remember(channels) { channels.filter { !it.isEmpty } }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Dual-VFO Faceplate
        DualVfoFaceplate(
            liveState = liveState,
            settings = settings,
            channelA = channelA,
            channelB = channelB,
            onSelectVfo = onSelectVfo,
            onToggleDualWatch = onToggleDualWatch,
            onToggleSquelch = onToggleSquelch
        )

        // FINE-TUNE & DIRECT FREQUENCY CONTROL DECK
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = H8Colors.SurfaceCard,
            border = BorderStroke(1.dp, H8Colors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Header: Mode Switch (VFO Fine-Tune vs CH Step) + Direct Frequency Entry Button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        FilterChip(
                            selected = liveState.vfoFineTuneMode,
                            onClick = { onSetFineTuneMode(true) },
                            label = { Text("VFO Fine-Tune", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        )
                        FilterChip(
                            selected = !liveState.vfoFineTuneMode,
                            onClick = { onSetFineTuneMode(false) },
                            label = { Text("CH Step", fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        )
                    }
                    FilledTonalButton(
                        onClick = { showDirectFreqDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Enter Freq", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }

                // Step Size Selector Strip (only in VFO Fine-Tune Mode)
                if (liveState.vfoFineTuneMode) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("STEP:", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.TextMuted)
                        FINE_TUNE_STEPS.forEach { (label, hz) ->
                            val selected = liveState.fineTuneStepHz == hz
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSetFineTuneStepHz(hz)
                                },
                                label = { Text(label, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                            )
                        }
                    }
                }

                // 5-Button Precision Stepper Row: -10 | -1 | Active Readout (tap to edit) | +1 | +10
                val stepLabel = FINE_TUNE_STEPS.firstOrNull { it.second == liveState.fineTuneStepHz }?.first ?: "12.5k"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FineStepButton(
                        text = if (liveState.vfoFineTuneMode) "-10" else "-5",
                        modifier = Modifier.weight(0.9f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (liveState.vfoFineTuneMode) onNudgeFrequency(-10) else onStepChannel(-5)
                        }
                    )
                    FineStepButton(
                        text = "-1",
                        accent = H8Colors.CyanTelemetry,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (liveState.vfoFineTuneMode) onNudgeFrequency(-1) else onStepChannel(-1)
                        }
                    )
                    Surface(
                        onClick = { showDirectFreqDialog = true },
                        shape = RoundedCornerShape(10.dp),
                        color = H8Colors.LcdBackground,
                        border = BorderStroke(1.dp, H8Colors.AmberPrimary.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .weight(1.7f)
                            .height(44.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = if (liveState.vfoFineTuneMode) activeCh.rxMhzFormatted() else String.format(Locale.US, "CH %03d", activeCh.index),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = H8Colors.AmberPrimary
                            )
                            Text(
                                text = if (liveState.vfoFineTuneMode) "±$stepLabel • tap" else activeCh.name.ifBlank { "Tap freq" },
                                fontFamily = FontFamily.Monospace,
                                fontSize = 9.sp,
                                color = H8Colors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    FineStepButton(
                        text = "+1",
                        accent = H8Colors.CyanTelemetry,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (liveState.vfoFineTuneMode) onNudgeFrequency(1) else onStepChannel(1)
                        }
                    )
                    FineStepButton(
                        text = if (liveState.vfoFineTuneMode) "+10" else "+5",
                        modifier = Modifier.weight(0.9f),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (liveState.vfoFineTuneMode) onNudgeFrequency(10) else onStepChannel(5)
                        }
                    )
                }

                // Spring-Centered Rotary Jog Fine-Tune Scrubber
                var jogOffset by remember { mutableFloatStateOf(0f) }
                var lastJogTick by remember { mutableIntStateOf(0) }
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (liveState.liveVfoSyncStatus.isNotEmpty()) liveState.liveVfoSyncStatus else "FINE JOG DIAL (${if (liveState.vfoFineTuneMode) "±10 × $stepLabel" else "CH SWEEP"})",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = if (liveState.liveVfoSyncStatus.isNotEmpty()) H8Colors.RxGreen else H8Colors.TextMuted
                        )
                        val tickLabel = if (lastJogTick == 0) "CENTER" else String.format(Locale.US, "%+d steps", lastJogTick)
                        Text(tickLabel, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = H8Colors.CyanTelemetry)
                    }
                    Slider(
                        value = jogOffset,
                        onValueChange = { newVal ->
                            jogOffset = newVal
                            val newTick = newVal.roundToInt()
                            val diff = newTick - lastJogTick
                            if (diff != 0) {
                                lastJogTick = newTick
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (liveState.vfoFineTuneMode) onNudgeFrequency(diff) else onStepChannel(diff)
                            }
                        },
                        onValueChangeFinished = {
                            jogOffset = 0f
                            lastJogTick = 0
                        },
                        valueRange = -10f..10f,
                        colors = SliderDefaults.colors(
                            thumbColor = H8Colors.AmberPrimary,
                            activeTrackColor = H8Colors.CyanTelemetry,
                            inactiveTrackColor = H8Colors.SurfaceElevated
                        )
                    )
                }

                // Inline Active Channel Quick-Tweaks (Power / FM-AM / BW / Offset / Tone / Push)
                HorizontalDivider(color = H8Colors.BorderSubtle.copy(alpha = 0.6f))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AssistChip(
                        onClick = onCyclePower,
                        label = { Text("PWR: ${activeCh.power.wattsLabel}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = H8Colors.AmberPrimary) }
                    )
                    AssistChip(
                        onClick = onToggleModulation,
                        label = { Text("MOD: ${activeCh.modulation.label}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = H8Colors.CyanTelemetry) }
                    )
                    AssistChip(
                        onClick = onToggleBandwidth,
                        label = { Text(if (activeCh.bandwidth == Bandwidth.NARROW) "BW: 12.5k" else "BW: 25k", fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                    )
                    AssistChip(
                        onClick = { showQuickOffsetSheet = true },
                        label = { Text("OFF: ${activeCh.offsetLabel()}", fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                    )
                    AssistChip(
                        onClick = { showQuickToneSheet = true },
                        label = { Text("TONE: ${activeCh.txSubAudio.displayString()}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = H8Colors.RxGreen) }
                    )
                    AssistChip(
                        onClick = onWriteRadio,
                        label = { Text("Push VFO Now", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.CyanTelemetry) },
                        leadingIcon = { Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(14.dp), tint = H8Colors.CyanTelemetry) }
                    )
                }
            }
        }

        // Quick Memory Channel Jump Carousel
        if (activeChannels.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                activeChannels.take(30).forEach { ch ->
                    val isCurrent = ch.index == activeCh.index
                    Surface(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onTuneChannel(ch.index)
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isCurrent) H8Colors.AmberDim else H8Colors.SurfaceCard,
                        border = BorderStroke(1.dp, if (isCurrent) H8Colors.AmberPrimary else H8Colors.BorderSubtle)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                String.format(Locale.US, "CH%02d", ch.index),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                color = if (isCurrent) H8Colors.AmberPrimary else H8Colors.CyanTelemetry,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                ch.name.ifBlank { ch.rxMhzFormatted() },
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = H8Colors.TextPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }

        // Tactile PTT + Side Controls Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.width(84.dp)
            ) {
                ControlSquareButton(
                    icon = Icons.Rounded.KeyboardArrowDown,
                    label = "CH -",
                    accent = H8Colors.CyanTelemetry,
                    onClick = { onStepChannel(-1) }
                )
                ControlSquareButton(
                    icon = if (audioState.isRecording) Icons.Rounded.StopCircle else Icons.Rounded.FiberManualRecord,
                    label = if (audioState.isRecording) "STOP ${audioState.recordingElapsedSec}s" else "REC",
                    accent = if (audioState.isRecording) H8Colors.TxRed else H8Colors.TextSecondary,
                    highlighted = audioState.isRecording,
                    onClick = onToggleRecord
                )
            }

            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                TactilePttButton(
                    isTransmitting = liveState.isTransmitting,
                    isLatched = liveState.isPttLatched,
                    txElapsedSec = liveState.txElapsedSec,
                    totSeconds = settings.totSeconds,
                    onPttPress = onPttPress,
                    onPttRelease = onPttRelease,
                    onToggleLatch = onToggleLatch
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.width(84.dp)
            ) {
                ControlSquareButton(
                    icon = Icons.Rounded.KeyboardArrowUp,
                    label = "CH +",
                    accent = H8Colors.CyanTelemetry,
                    onClick = { onStepChannel(1) }
                )
                ControlSquareButton(
                    icon = Icons.Rounded.HeadsetMic,
                    label = if (audioState.remoteMicEnabled) "BT MIC ON" else "BT MIC",
                    accent = if (audioState.remoteMicEnabled) H8Colors.RxGreen else H8Colors.TextSecondary,
                    highlighted = audioState.remoteMicEnabled,
                    onClick = onToggleRemoteMic
                )
            }
        }

        // Quick Action Grid
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = H8Colors.SurfaceCard,
            border = BorderStroke(1.dp, H8Colors.BorderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("QUICK COMMANDS", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextSecondary, letterSpacing = 1.sp)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickActionTile(
                        icon = Icons.Rounded.Dialpad,
                        label = "DTMF Pad",
                        active = false,
                        modifier = Modifier.weight(1f),
                        onClick = { showDtmfSheet = true }
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.Waves,
                        label = "1750 Hz",
                        active = false,
                        modifier = Modifier.weight(1f),
                        onClick = onToneBurst1750
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.Radio,
                        label = if (liveState.backgroundMode) "OD BG: ON" else "OD BG",
                        active = liveState.backgroundMode,
                        modifier = Modifier.weight(1f),
                        onClick = onToggleBgMode
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickActionTile(
                        icon = Icons.Rounded.Info,
                        label = "Query ID",
                        active = false,
                        modifier = Modifier.weight(1f),
                        onClick = onQueryRadio
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.SwapVert,
                        label = "Swap A/B",
                        active = false,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectVfo(if (liveState.activeVfo == 0) 1 else 0) }
                    )
                    QuickActionTile(
                        icon = Icons.Rounded.PowerSettingsNew,
                        label = "Power Off",
                        active = false,
                        tintOverride = H8Colors.TxRed,
                        modifier = Modifier.weight(1f),
                        onClick = { showPowerOffDialog = true }
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    // Direct Frequency Input Dialog
    if (showDirectFreqDialog) {
        var freqText by remember {
            mutableStateOf(if (activeCh.isEmpty) "146.52000" else String.format(Locale.US, "%.5f", activeCh.rxFreqHz / 1_000_000.0))
        }
        AlertDialog(
            onDismissRequest = { showDirectFreqDialog = false },
            containerColor = H8Colors.SurfaceCard,
            title = { Text("Direct Frequency Entry (VFO ${if (liveState.activeVfo == 0) "A" else "B"})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = freqText,
                        onValueChange = { freqText = it },
                        label = { Text("Frequency (MHz, 18.000 – 660.000)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf("146.52000", "446.00000", "462.56250", "162.55000", "121.50000").forEach { preset ->
                            AssistChip(onClick = { freqText = preset }, label = { Text(preset, fontFamily = FontFamily.Monospace, fontSize = 11.sp) })
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    freqText.toDoubleOrNull()?.let { onSetFrequencyDirect(it) }
                    showDirectFreqDialog = false
                }) { Text("Set Freq") }
            },
            dismissButton = {
                TextButton(onClick = { showDirectFreqDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Quick Offset Picker Sheet
    if (showQuickOffsetSheet) {
        ModalBottomSheet(onDismissRequest = { showQuickOffsetSheet = false }, containerColor = H8Colors.SurfaceCard) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Repeater TX Offset (CH ${activeCh.index})", style = MaterialTheme.typography.titleMedium)
                listOf(
                    "Simplex (TX = RX)" to 0.0,
                    "2m Standard (-0.600 MHz)" to -0.6,
                    "2m Standard (+0.600 MHz)" to 0.6,
                    "70cm / GMRS (+5.000 MHz)" to 5.0,
                    "70cm Standard (-5.000 MHz)" to -5.0,
                    "1.25m Standard (-1.600 MHz)" to -1.6,
                    "Receive Only (TX Disabled)" to null
                ).forEach { (label, off) ->
                    Surface(
                        onClick = {
                            onApplyOffset(off)
                            showQuickOffsetSheet = false
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = H8Colors.SurfaceElevated,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(label, modifier = Modifier.padding(14.dp), fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }

    // Quick CTCSS / DCS Picker Sheet
    if (showQuickToneSheet) {
        var toneTab by remember { mutableIntStateOf(if (activeCh.txSubAudio.type == SubAudioType.DCS_N || activeCh.txSubAudio.type == SubAudioType.DCS_I) 1 else 0) }
        var dcsInv by remember { mutableStateOf(activeCh.txSubAudio.type == SubAudioType.DCS_I) }
        ModalBottomSheet(onDismissRequest = { showQuickToneSheet = false }, containerColor = H8Colors.SurfaceCard) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("TX Sub-Audio (CH ${activeCh.index})", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { onSetSubAudio(SubAudio()); showQuickToneSheet = false }) { Text("Turn OFF", color = H8Colors.TxRed) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = toneTab == 0, onClick = { toneTab = 0 }, label = { Text("CTCSS (50)") })
                    FilterChip(selected = toneTab == 1, onClick = { toneTab = 1 }, label = { Text("DCS (104)") })
                    if (toneTab == 1) {
                        FilterChip(selected = dcsInv, onClick = { dcsInv = !dcsInv }, label = { Text(if (dcsInv) "Inverted (I)" else "Normal (N)") })
                    }
                }
                Column(modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (toneTab == 0) {
                        RadioTables.CTCSS_TONES.chunked(4).forEach { row ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { hz ->
                                    val sel = activeCh.txSubAudio.type == SubAudioType.CTCSS && activeCh.txSubAudio.ctcssHz == hz
                                    FilledTonalButton(
                                        onClick = {
                                            onSetSubAudio(SubAudio(SubAudioType.CTCSS, ctcssHz = hz))
                                            showQuickToneSheet = false
                                        },
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = if (sel) H8Colors.AmberPrimary else H8Colors.SurfaceElevated,
                                            contentColor = if (sel) Color.Black else H8Colors.TextPrimary
                                        ),
                                        contentPadding = PaddingValues(4.dp),
                                        modifier = Modifier.weight(1f).height(38.dp)
                                    ) { Text(String.format(Locale.US, "%.1f", hz), fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                                }
                            }
                        }
                    } else {
                        val suffix = if (dcsInv) "I" else "N"
                        RadioTables.DCS_CODES.chunked(4).forEach { row ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                row.forEach { code ->
                                    val sel = (activeCh.txSubAudio.type == if (dcsInv) SubAudioType.DCS_I else SubAudioType.DCS_N) && activeCh.txSubAudio.dcsCode == code
                                    FilledTonalButton(
                                        onClick = {
                                            onSetSubAudio(SubAudio(if (dcsInv) SubAudioType.DCS_I else SubAudioType.DCS_N, dcsCode = code))
                                            showQuickToneSheet = false
                                        },
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = if (sel) H8Colors.CyanTelemetry else H8Colors.SurfaceElevated,
                                            contentColor = if (sel) Color.Black else H8Colors.TextPrimary
                                        ),
                                        contentPadding = PaddingValues(4.dp),
                                        modifier = Modifier.weight(1f).height(38.dp)
                                    ) { Text(String.format(Locale.US, "D%03d%s", code, suffix), fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDtmfSheet) {
        DtmfKeypadSheet(
            aniCode = settings.aniCode,
            onDismiss = { showDtmfSheet = false },
            onKeyPress = onDtmfKey
        )
    }

    if (showPowerOffDialog) {
        AlertDialog(
            onDismissRequest = { showPowerOffDialog = false },
            containerColor = H8Colors.SurfaceCard,
            title = { Text("Power Off TD-H8 Gen 4?") },
            text = { Text("Sends +POWER=0 over Classic SPP to turn off the transceiver.") },
            confirmButton = {
                Button(
                    onClick = { showPowerOffDialog = false; onPowerOff() },
                    colors = ButtonDefaults.buttonColors(containerColor = H8Colors.TxRed)
                ) { Text("Power Off", color = Color.White) }
            },
            dismissButton = {
                TextButton(onClick = { showPowerOffDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun FineStepButton(
    text: String,
    accent: Color = H8Colors.TextPrimary,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = H8Colors.SurfaceElevated,
        border = BorderStroke(1.dp, H8Colors.BorderSubtle),
        modifier = modifier.height(44.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = accent)
        }
    }
}

@Composable
private fun ControlSquareButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    accent: Color,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        shape = RoundedCornerShape(16.dp),
        color = if (highlighted) accent.copy(alpha = 0.22f) else H8Colors.SurfaceCard,
        border = BorderStroke(1.dp, if (highlighted) accent else H8Colors.BorderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .height(74.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, contentDescription = label, tint = accent, modifier = Modifier.size(26.dp))
            Spacer(Modifier.height(4.dp))
            Text(label, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = H8Colors.TextPrimary, maxLines = 1)
        }
    }
}

@Composable
private fun QuickActionTile(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    tintOverride: Color? = null,
    onClick: () -> Unit
) {
    val tint = tintOverride ?: if (active) H8Colors.AmberPrimary else H8Colors.CyanTelemetry
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (active) H8Colors.AmberDim.copy(alpha = 0.45f) else H8Colors.SurfaceElevated,
        border = BorderStroke(1.dp, if (active) H8Colors.AmberPrimary else H8Colors.BorderSubtle),
        modifier = modifier.height(62.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(6.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(20.dp))
            Spacer(Modifier.height(4.dp))
            Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DtmfKeypadSheet(
    aniCode: String,
    onDismiss: () -> Unit,
    onKeyPress: (Char, Boolean) -> Unit
) {
    var autoKeyPtt by remember { mutableStateOf(false) }
    var dialed by remember { mutableStateOf("") }
    val rows = listOf(
        listOf('1', '2', '3', 'A'),
        listOf('4', '5', '6', 'B'),
        listOf('7', '8', '9', 'C'),
        listOf('*', '0', '#', 'D')
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = H8Colors.SurfaceCard
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("16-Key DTMF Tone Generator", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Auto-PTT", fontSize = 12.sp, color = H8Colors.TextSecondary)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = autoKeyPtt, onCheckedChange = { autoKeyPtt = it })
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = H8Colors.LcdBackground,
                border = BorderStroke(1.dp, H8Colors.BorderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = dialed.ifEmpty { "Tap keys below (ANI: $aniCode)" },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 16.sp,
                        color = if (dialed.isEmpty()) H8Colors.TextMuted else H8Colors.CyanTelemetry
                    )
                    if (dialed.isNotEmpty()) {
                        TextButton(onClick = { dialed = "" }) { Text("Clear") }
                    }
                }
            }

            rows.forEach { row ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { k ->
                        val isLetter = k in listOf('A', 'B', 'C', 'D')
                        FilledTonalButton(
                            onClick = {
                                dialed = (dialed + k).takeLast(18)
                                onKeyPress(k, autoKeyPtt)
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (isLetter) H8Colors.AmberDim else H8Colors.SurfaceElevated,
                                contentColor = if (isLetter) H8Colors.AmberPrimary else H8Colors.TextPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(54.dp)
                        ) {
                            Text(k.toString(), fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
    }
}
