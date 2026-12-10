package com.tidradio.h8link.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tidradio.h8link.model.*
import com.tidradio.h8link.ui.theme.H8Colors
import com.tidradio.h8link.ui.theme.MonoFrequencyStyle
import java.util.Locale

@Composable
fun RadioTopStatusBar(
    liveState: LiveRadioState,
    btAudioActive: Boolean,
    isRecording: Boolean,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit
) {
    val isConnected = liveState.connectionState in setOf(
        ConnectionState.CONNECTED_BLE,
        ConnectionState.CONNECTED_SPP,
        ConnectionState.SIMULATED
    )
    val badgeColor by animateColorAsState(
        targetValue = when (liveState.connectionState) {
            ConnectionState.CONNECTED_BLE -> H8Colors.CyanTelemetry
            ConnectionState.CONNECTED_SPP -> H8Colors.RxGreen
            ConnectionState.SIMULATED -> H8Colors.AmberPrimary
            ConnectionState.CONNECTING, ConnectionState.SCANNING -> H8Colors.PurpleAccent
            ConnectionState.DISCONNECTED -> H8Colors.TextMuted
        },
        label = "connColor"
    )

    Surface(
        color = H8Colors.SurfaceCard,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clickable { onConnectClick() }
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            text = if (isConnected) liveState.connectedDeviceName else "H8 Link",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (liveState.isBleConnected) {
                            StatusPill("BLE", H8Colors.CyanTelemetry, H8Colors.CyanDim)
                        }
                        if (liveState.hasFastTuneFirmware) {
                            StatusPill("RAM ⚡", H8Colors.RxGreen, H8Colors.RxGreenDim)
                        }
                        if (liveState.isSppConnected) {
                            StatusPill("SPP", H8Colors.RxGreen, H8Colors.RxGreenDim)
                        }
                        if (isRecording) {
                            StatusPill("REC", H8Colors.TxRed, H8Colors.TxRedDim)
                        }
                    }
                    Text(
                        text = when {
                            liveState.connectionState == ConnectionState.SIMULATED -> "Virtual H8 Gen 4 • ${liveState.firmwareVersion} • ${liveState.batteryPercent}%"
                            liveState.isBleConnected && liveState.isSppConnected -> "Dual-Link BLE+SPP • ${liveState.firmwareVersion} • ${String.format(Locale.US, "%.2fV", liveState.batteryVoltage)}"
                            liveState.isBleConnected -> "BLE Only (Pair Classic BT for CH+/-) • ${liveState.firmwareVersion}"
                            liveState.isSppConnected -> "Classic SPP (CH+/- & PTT Ready) • ${liveState.firmwareVersion}"
                            liveState.connectionState == ConnectionState.SCANNING -> "Scanning nearby BLE radios..."
                            liveState.connectionState == ConnectionState.CONNECTING -> "Establishing link..."
                            else -> "Tap to connect TD-H8 Gen 4 or Simulator"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = H8Colors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (btAudioActive) {
                    Icon(
                        imageVector = Icons.Rounded.HeadsetMic,
                        contentDescription = "BT Audio",
                        tint = H8Colors.CyanTelemetry,
                        modifier = Modifier.size(20.dp)
                    )
                }
                if (isConnected) {
                    FilledTonalIconButton(
                        onClick = onDisconnectClick,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = H8Colors.SurfaceElevated,
                            contentColor = H8Colors.TxRed
                        ),
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Rounded.BluetoothDisabled, contentDescription = "Disconnect", modifier = Modifier.size(18.dp))
                    }
                } else {
                    Button(
                        onClick = onConnectClick,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Icon(Icons.Rounded.BluetoothSearching, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Connect", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
fun StatusPill(text: String, textColor: Color, bgColor: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .border(1.dp, textColor.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
fun DualVfoFaceplate(
    liveState: LiveRadioState,
    settings: RadioSettings,
    channelA: ChannelMemory,
    channelB: ChannelMemory,
    onSelectVfo: (Int) -> Unit,
    onToggleDualWatch: () -> Unit = {},
    onToggleSquelch: () -> Unit = {}
) {
    val borderColor by animateColorAsState(
        targetValue = when {
            liveState.isTransmitting -> H8Colors.TxRed
            liveState.isReceiving -> H8Colors.RxGreen
            else -> H8Colors.BorderSubtle
        },
        label = "lcdBorder"
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = H8Colors.LcdBackground,
        border = BorderStroke(1.5.dp, borderColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // LCD Top Telemetry Strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusPill(settings.workMode.label, H8Colors.AmberPrimary, H8Colors.AmberDim)
                    Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onToggleDualWatch() }) {
                        StatusPill(
                            text = if (settings.dualWatch) "TDR ON" else "TDR OFF",
                            textColor = if (settings.dualWatch) H8Colors.CyanTelemetry else H8Colors.TextMuted,
                            bgColor = if (settings.dualWatch) H8Colors.CyanDim else H8Colors.SurfaceElevated
                        )
                    }
                    Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onToggleSquelch() }) {
                        val sqlSynced = liveState.hasV3DigitalSubsystem || liveState.settingsLoadedFromRadio || liveState.connectionState == ConnectionState.SIMULATED
                        val sqlOff = sqlSynced && settings.squelchLevel == 0
                        StatusPill(
                            text = when {
                                !sqlSynced -> "SQL"
                                sqlOff -> "SQL OFF"
                                else -> "SQL ${settings.squelchLevel}"
                            },
                            textColor = if (sqlOff) H8Colors.BgObsidian else H8Colors.TextSecondary,
                            bgColor = if (sqlOff) H8Colors.AmberPrimary else H8Colors.SurfaceElevated
                        )
                    }
                    if (liveState.hasV3DigitalSubsystem) {
                        StatusPill("v3 DIG", H8Colors.BgObsidian, H8Colors.CyanTelemetry)
                    }
                    if (liveState.radioSpeakerMuted) {
                        StatusPill("SPK MUTE", H8Colors.AmberPrimary, H8Colors.AmberDim)
                    }
                    if (liveState.backgroundMode) StatusPill("OD-BG", H8Colors.PurpleAccent, Color(0xFF281D40))
                    if (liveState.isTransmitting) {
                        StatusPill("TX ${liveState.txElapsedSec}s", Color.White, H8Colors.TxRed)
                    } else if (liveState.isReceiving) {
                        StatusPill("RX OPEN", H8Colors.BgObsidian, H8Colors.RxGreen)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (liveState.hasLiveHardwareRssi) {
                        StatusPill(formatSUnit(liveState.rssiDbm), H8Colors.RxGreen, H8Colors.RxGreenDim)
                    }
                    Text(
                        text = if (liveState.hasLiveHardwareRssi || liveState.connectionState == ConnectionState.SIMULATED) {
                            "${liveState.rssiDbm} dBm"
                        } else {
                            "--- dBm"
                        },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = if (liveState.isReceiving || liveState.hasLiveHardwareRssi) H8Colors.RxGreen else H8Colors.TextSecondary
                    )
                    Text(
                        text = "${String.format(Locale.US, "%.2f", liveState.batteryVoltage)}V",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = if (liveState.hasLiveBatteryVoltage) FontWeight.Bold else FontWeight.Normal,
                        color = when {
                            liveState.hasLiveBatteryVoltage && liveState.batteryVoltage < 6.90f -> H8Colors.TxRed
                            liveState.hasLiveBatteryVoltage -> H8Colors.RxGreen
                            else -> H8Colors.AmberPrimary
                        }
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // VFO A Row
            VfoRow(
                tag = "A",
                channel = channelA,
                isActive = liveState.activeVfo == 0,
                isTransmitting = liveState.isTransmitting && liveState.activeVfo == 0,
                isReceiving = liveState.isReceiving && liveState.activeVfo == 0,
                onClick = { onSelectVfo(0) }
            )

            Spacer(Modifier.height(8.dp))

            // VFO B Row
            VfoRow(
                tag = "B",
                channel = channelB,
                isActive = liveState.activeVfo == 1,
                isTransmitting = liveState.isTransmitting && liveState.activeVfo == 1,
                isReceiving = liveState.isReceiving && liveState.activeVfo == 1,
                onClick = { onSelectVfo(1) }
            )

            Spacer(Modifier.height(12.dp))

            // Segmented S-Meter / RF Power Bar
            SMeterBar(
                rssiDbm = liveState.rssiDbm,
                rssiPeakDbm = liveState.rssiPeakDbm,
                hasLiveHardwareRssi = liveState.hasLiveHardwareRssi,
                isTransmitting = liveState.isTransmitting,
                txPower = (if (liveState.activeVfo == 0) channelA else channelB).power
            )
        }
    }
}

@Composable
private fun VfoRow(
    tag: String,
    channel: ChannelMemory,
    isActive: Boolean,
    isTransmitting: Boolean,
    isReceiving: Boolean,
    onClick: () -> Unit
) {
    val bg = when {
        isTransmitting -> H8Colors.TxRedDim.copy(alpha = 0.65f)
        isReceiving -> H8Colors.RxGreenDim.copy(alpha = 0.65f)
        isActive -> H8Colors.LcdActiveGlow
        else -> Color(0xFF0A1620)
    }
    val freqColor = when {
        isTransmitting -> H8Colors.TxRed
        isReceiving -> H8Colors.RxGreen
        isActive -> H8Colors.TextPrimary
        else -> H8Colors.TextSecondary
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .border(
                width = if (isActive) 1.dp else 0.5.dp,
                color = if (isActive) H8Colors.AmberPrimary.copy(alpha = 0.7f) else H8Colors.BorderSubtle.copy(alpha = 0.5f),
                shape = RoundedCornerShape(12.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // VFO Indicator badge
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(if (isActive) H8Colors.AmberPrimary else H8Colors.SurfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = tag,
                color = if (isActive) Color.Black else H8Colors.TextSecondary,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 13.sp
            )
        }

        Spacer(Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (channel.index == 0) "VFO $tag" else String.format(Locale.US, "CH%03d", channel.index),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = H8Colors.CyanTelemetry,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = channel.name.ifBlank { "EMPTY" },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = H8Colors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = channel.rxMhzFormatted(),
                style = MonoFrequencyStyle.copy(fontSize = if (isActive) 28.sp else 22.sp),
                color = freqColor
            )
        }

        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusPill(channel.modulation.label, H8Colors.CyanTelemetry, H8Colors.CyanDim)
                StatusPill(channel.power.wattsLabel, H8Colors.AmberPrimary, H8Colors.AmberDim)
            }
            val sub = channel.txSubAudio.shortTag().ifEmpty { channel.rxSubAudio.shortTag() }
            Text(
                text = sub.ifEmpty { if (channel.bandwidth == Bandwidth.NARROW) "NFM" else "WFM" },
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = H8Colors.TextSecondary
            )
        }
    }
}

fun formatSUnit(rssiDbm: Int): String {
    return when {
        rssiDbm < -121 -> "S0"
        rssiDbm < -73 -> {
            val s = (((rssiDbm + 127) / 6).coerceIn(1, 9))
            "S$s"
        }
        else -> {
            val over = (rssiDbm + 73).coerceIn(0, 60)
            if (over < 5) "S9" else "S9+${over}"
        }
    }
}

@Composable
fun SMeterBar(
    rssiDbm: Int,
    rssiPeakDbm: Int = rssiDbm,
    hasLiveHardwareRssi: Boolean = false,
    isTransmitting: Boolean,
    txPower: TxPower
) {
    val targetFraction = if (isTransmitting) {
        when (txPower) {
            TxPower.LOW -> 0.40f
            TxPower.MID -> 0.70f
            TxPower.HIGH -> 1.0f
        }
    } else if (!hasLiveHardwareRssi && rssiDbm <= -125) {
        0.04f
    } else {
        ((rssiDbm + 127f) / 94f).coerceIn(0.04f, 1f)
    }
    val peakFraction = ((rssiPeakDbm + 127f) / 94f).coerceIn(0f, 1f)
    val animatedFill by animateFloatAsState(targetValue = targetFraction, label = "smeter")
    val segments = 20

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = when {
                    isTransmitting -> "RF OUT"
                    hasLiveHardwareRssi -> "S1  3  5  7  9  [LIVE BK4819]"
                    else -> "S1  3  5  7  9"
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = if (hasLiveHardwareRssi && !isTransmitting) H8Colors.RxGreen else H8Colors.TextMuted
            )
            Text(
                text = if (isTransmitting) txPower.wattsLabel else "+20  +40dB",
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = if (isTransmitting) H8Colors.TxRed else H8Colors.AmberPrimary
            )
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
        ) {
            val gap = 3.dp.toPx()
            val segW = (size.width - gap * (segments - 1)) / segments
            val activeCount = (animatedFill * segments).toInt()
            val peakIdx = if (hasLiveHardwareRssi && !isTransmitting) ((peakFraction * segments).toInt() - 1).coerceIn(0, segments - 1) else -1
            for (i in 0 until segments) {
                val isPeakMarker = i == peakIdx && i >= activeCount && peakIdx > 0
                val color = when {
                    isPeakMarker -> H8Colors.AmberPrimary.copy(alpha = 0.85f)
                    i >= activeCount -> Color(0xFF1A2633)
                    isTransmitting -> if (i >= 14) H8Colors.TxRed else H8Colors.AmberPrimary
                    i < 11 -> H8Colors.RxGreen
                    i < 15 -> H8Colors.AmberPrimary
                    else -> H8Colors.TxRed
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(i * (segW + gap), 0f),
                    size = Size(segW, size.height),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                )
            }
        }
    }
}

@Composable
fun TactilePttButton(
    isTransmitting: Boolean,
    isLatched: Boolean,
    txElapsedSec: Int,
    totSeconds: Int,
    onPttPress: () -> Unit,
    onPttRelease: () -> Unit,
    onToggleLatch: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val outerGlow by animateColorAsState(
        targetValue = if (isTransmitting) H8Colors.TxRed else H8Colors.AmberPrimary,
        label = "pttGlow"
    )
    val innerBg by animateColorAsState(
        targetValue = if (isTransmitting) Color(0xFFD9261C) else H8Colors.SurfaceElevated,
        label = "pttBg"
    )

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .size(164.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(outerGlow.copy(alpha = if (isTransmitting) 0.42f else 0.16f), Color.Transparent)
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(134.dp)
                    .clip(CircleShape)
                    .background(innerBg)
                    .border(3.dp, outerGlow, CircleShape)
                    .pointerInput(isLatched) {
                        detectTapGestures(
                            onPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (!isLatched) {
                                    onPttPress()
                                    tryAwaitRelease()
                                    onPttRelease()
                                } else {
                                    onToggleLatch()
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = if (isTransmitting) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                        contentDescription = "PTT",
                        tint = if (isTransmitting) Color.White else H8Colors.AmberPrimary,
                        modifier = Modifier.size(38.dp)
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (isTransmitting) "ON AIR" else "HOLD PTT",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp,
                        letterSpacing = 1.2.sp,
                        color = if (isTransmitting) Color.White else H8Colors.TextPrimary
                    )
                    if (isTransmitting) {
                        Text(
                            text = if (totSeconds > 0) "${txElapsedSec}s / ${totSeconds}s" else "${txElapsedSec}s",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                    } else {
                        Text(
                            text = "AT+MPTT",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = H8Colors.TextSecondary
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        FilterChip(
            selected = isLatched,
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleLatch()
            },
            label = {
                Text(
                    text = if (isLatched) "PTT Latched (Tap to Release)" else "Latch TX Hands-Free",
                    fontSize = 12.sp
                )
            },
            leadingIcon = {
                Icon(
                    imageVector = if (isLatched) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        )
    }
}

@Composable
fun AudioWaveformView(
    samples: List<Float>,
    isActive: Boolean,
    accentColor: Color = H8Colors.CyanTelemetry,
    thresholdLine: Float? = null,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(H8Colors.LcdBackground)
            .border(1.dp, H8Colors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        val count = samples.size.coerceAtLeast(1)
        val gap = 3.dp.toPx()
        val barW = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
        val midY = size.height / 2f

        samples.forEachIndexed { idx, v ->
            val h = (v.coerceIn(0.05f, 1f) * size.height)
            val color = if (isActive) {
                if (thresholdLine != null && v >= thresholdLine) H8Colors.TxRed else accentColor
            } else {
                H8Colors.BorderSubtle
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(idx * (barW + gap), midY - h / 2f),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f)
            )
        }

        if (thresholdLine != null) {
            val y = size.height * (1f - thresholdLine.coerceIn(0.05f, 0.95f))
            drawLine(
                color = H8Colors.AmberPrimary.copy(alpha = 0.7f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1.5.dp.toPx()
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionSheet(
    liveState: LiveRadioState,
    devices: List<BleDeviceInfo>,
    onDismiss: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectBle: (BleDeviceInfo) -> Unit,
    onConnectSpp: (BleDeviceInfo) -> Unit,
    onEnableSimulator: () -> Unit,
    onOpenBtSettings: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = H8Colors.SurfaceCard,
        contentColor = H8Colors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Connect TD-H8 Gen 4", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "BLE GATT (0xFF00) • Live VFO, 199-ch & PTT",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (liveState.connectionState == ConnectionState.SCANNING) {
                    TextButton(onClick = onStopScan) { Text("Stop") }
                } else {
                    Button(onClick = onStartScan) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scan")
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // Virtual H8 Simulator Banner
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = H8Colors.AmberDim.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, H8Colors.AmberPrimary.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        onEnableSimulator()
                        onDismiss()
                    }
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, tint = H8Colors.AmberPrimary)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("Launch Virtual H8 Gen 4 Simulator", fontWeight = FontWeight.Bold)
                            Text(
                                "Test live PTT, 200-ch sync, audio recorder & protocol lab offline",
                                style = MaterialTheme.typography.bodySmall,
                                color = H8Colors.TextPrimary.copy(alpha = 0.8f)
                            )
                        }
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = H8Colors.AmberPrimary)
                }
            }

            Spacer(Modifier.height(12.dp))

            if (liveState.connectionState == ConnectionState.SCANNING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(10.dp))
            }

            if (devices.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "Turn on Bluetooth on your TD-H8 Gen 4 (Menu → Bluetooth → BT On) and tap Scan.",
                        style = MaterialTheme.typography.bodySmall,
                        color = H8Colors.TextSecondary
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.heightIn(max = 320.dp)
                ) {
                    items(devices, key = { "${it.address}_${it.isPairedClassic}" }) { dev ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = H8Colors.SurfaceElevated,
                            border = BorderStroke(
                                1.dp,
                                if (dev.isTidRadio) H8Colors.CyanTelemetry.copy(alpha = 0.7f) else H8Colors.BorderSubtle
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onConnectBle(dev)
                                    onDismiss()
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(dev.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (dev.isTidRadio) {
                                            Spacer(Modifier.width(6.dp))
                                            StatusPill("TIDRADIO", H8Colors.CyanTelemetry, H8Colors.CyanDim)
                                        }
                                    }
                                    Text(
                                        "${dev.address} • ${if (dev.isPairedClassic) "Paired Classic" else "${dev.rssi} dBm BLE"}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (dev.isPairedClassic) {
                                        OutlinedButton(
                                            onClick = { onConnectSpp(dev); onDismiss() },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                        ) { Text("SPP", fontSize = 12.sp) }
                                    }
                                    Button(
                                        onClick = { onConnectBle(dev); onDismiss() },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) { Text("BLE", fontSize = 12.sp) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
