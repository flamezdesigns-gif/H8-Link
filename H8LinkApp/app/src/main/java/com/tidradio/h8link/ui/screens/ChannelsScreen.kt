package com.tidradio.h8link.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChannelsScreen(
    liveState: LiveRadioState,
    channels: List<ChannelMemory>,
    onReadRadio: () -> Unit,
    onWriteRadio: () -> Unit,
    onImportChirpCsv: () -> Unit,
    onExportChirpCsv: () -> Unit,
    onLoadGmrsPack: () -> Unit,
    onLoadNoaaPack: () -> Unit,
    onLoadCbPack: () -> Unit,
    onTuneChannel: (Int) -> Unit,
    onSaveChannel: (ChannelMemory) -> Unit,
    onClearChannel: (Int) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf("Active") }
    var editingChannel by remember { mutableStateOf<ChannelMemory?>(null) }

    val filters = listOf("Active", "All 200", "CB", "VHF", "UHF", "GMRS", "NOAA", "Air-Band", "Empty")
    val activeCount = remember(channels) { channels.count { !it.isEmpty } }

    val filtered = remember(channels, searchQuery, selectedFilter) {
        channels.filter { ch ->
            val filterOk = when (selectedFilter) {
                "Active" -> !ch.isEmpty
                "All 200" -> true
                "Empty" -> ch.isEmpty
                else -> ch.bandCategory() == selectedFilter
            }
            val q = searchQuery.trim().lowercase(Locale.US)
            val queryOk = q.isEmpty() ||
                ch.name.lowercase(Locale.US).contains(q) ||
                ch.rxMhzFormatted().contains(q) ||
                ch.index.toString() == q
            filterOk && queryOk
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Sync & Import/Export Header
        Surface(
            color = H8Colors.SurfaceCard,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onReadRadio,
                        enabled = !liveState.syncInProgress,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Read Radio", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Button(
                        onClick = onWriteRadio,
                        enabled = !liveState.syncInProgress,
                        colors = ButtonDefaults.buttonColors(containerColor = H8Colors.CyanTelemetry, contentColor = Color.Black),
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Write Radio", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }

                if (liveState.syncInProgress || liveState.syncStatusText.isNotEmpty()) {
                    Column {
                        if (liveState.syncInProgress) {
                            LinearProgressIndicator(
                                progress = { liveState.syncProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = H8Colors.AmberPrimary
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        Text(
                            text = liveState.syncStatusText,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = H8Colors.CyanTelemetry
                        )
                    }
                }

                // CHIRP CSV & Preset Pack Strip
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AssistChip(
                        onClick = onImportChirpCsv,
                        label = { Text("Import CHIRP CSV", fontSize = 11.sp) },
                        leadingIcon = { Icon(Icons.Rounded.FileOpen, contentDescription = null, modifier = Modifier.size(15.dp)) }
                    )
                    AssistChip(
                        onClick = onExportChirpCsv,
                        label = { Text("Export CHIRP CSV", fontSize = 11.sp) },
                        leadingIcon = { Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(15.dp)) }
                    )
                    AssistChip(
                        onClick = onLoadGmrsPack,
                        label = { Text("+30 GMRS", fontSize = 11.sp) }
                    )
                    AssistChip(
                        onClick = onLoadNoaaPack,
                        label = { Text("+11 NOAA", fontSize = 11.sp) }
                    )
                    AssistChip(
                        onClick = onLoadCbPack,
                        label = { Text("+40 CB (AM)", fontSize = 11.sp) }
                    )
                }

                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search $activeCount/200 channels by name, freq, or #...") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    filters.forEach { f ->
                        FilterChip(
                            selected = selectedFilter == f,
                            onClick = { selectedFilter = f },
                            label = { Text(f, fontSize = 12.sp) }
                        )
                    }
                }
            }
        }

        // Channel List
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(filtered, key = { it.index }) { ch ->
                val isTuned = (liveState.channelAIndex == ch.index || liveState.channelBIndex == ch.index)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = H8Colors.SurfaceCard,
                    border = BorderStroke(
                        1.dp,
                        if (isTuned) H8Colors.AmberPrimary.copy(alpha = 0.7f) else H8Colors.BorderSubtle
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingChannel = ch }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(44.dp)
                        ) {
                            Text(
                                String.format(Locale.US, "%03d", ch.index),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = if (ch.isEmpty) H8Colors.TextMuted else H8Colors.CyanTelemetry
                            )
                            if (isTuned) {
                                StatusPill(
                                    if (liveState.channelAIndex == ch.index) "VFO A" else "VFO B",
                                    H8Colors.AmberPrimary,
                                    H8Colors.AmberDim
                                )
                            }
                        }

                        Spacer(Modifier.width(10.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (ch.isEmpty) "(Empty Slot — Tap to Program)" else ch.name.ifBlank { "CH ${ch.index}" },
                                    fontWeight = FontWeight.Bold,
                                    color = if (ch.isEmpty) H8Colors.TextMuted else H8Colors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!ch.isEmpty) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "${ch.rxMhzFormatted()} MHz",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 14.sp,
                                        color = H8Colors.AmberPrimary,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = ch.offsetLabel(),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = H8Colors.TextSecondary
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    StatusPill(ch.modulation.label, H8Colors.CyanTelemetry, H8Colors.CyanDim)
                                    StatusPill(ch.power.wattsLabel, H8Colors.AmberPrimary, H8Colors.AmberDim)
                                    val tone = ch.txSubAudio.shortTag().ifEmpty { ch.rxSubAudio.shortTag() }
                                    if (tone.isNotEmpty()) StatusPill(tone, H8Colors.RxGreen, H8Colors.RxGreenDim)
                                    if (ch.scramble) StatusPill("SCR", H8Colors.PurpleAccent, Color(0xFF281D40))
                                    if (ch.hopping) StatusPill("HOP", H8Colors.PurpleAccent, Color(0xFF281D40))
                                }
                            }
                        }

                        if (!ch.isEmpty) {
                            IconButton(onClick = { onTuneChannel(ch.index) }) {
                                Icon(Icons.Rounded.PlayCircleOutline, contentDescription = "Tune", tint = H8Colors.AmberPrimary)
                            }
                        } else {
                            Icon(Icons.Rounded.AddCircleOutline, contentDescription = "Add", tint = H8Colors.TextMuted)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    editingChannel?.let { ch ->
        ChannelEditorSheet(
            initial = ch,
            onDismiss = { editingChannel = null },
            onSave = { updated ->
                onSaveChannel(updated)
                editingChannel = null
            },
            onDelete = {
                onClearChannel(ch.index)
                editingChannel = null
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChannelEditorSheet(
    initial: ChannelMemory,
    onDismiss: () -> Unit,
    onSave: (ChannelMemory) -> Unit,
    onDelete: () -> Unit
) {
    var name by remember { mutableStateOf(initial.name) }
    var rxText by remember {
        mutableStateOf(if (initial.isEmpty) "146.52000" else String.format(Locale.US, "%.5f", initial.rxFreqHz / 1_000_000.0))
    }
    var txText by remember {
        mutableStateOf(
            if (initial.isEmpty) "146.52000"
            else if (initial.txFreqHz <= 0L) ""
            else String.format(Locale.US, "%.5f", initial.txFreqHz / 1_000_000.0)
        )
    }
    var power by remember { mutableStateOf(initial.power) }
    var bandwidth by remember { mutableStateOf(initial.bandwidth) }
    var modulation by remember { mutableStateOf(initial.modulation) }
    var txSubType by remember { mutableStateOf(initial.txSubAudio.type) }
    var txCtcssIdx by remember {
        mutableIntStateOf(RadioTables.CTCSS_TONES.indexOf(initial.txSubAudio.ctcssHz).coerceAtLeast(12))
    }
    var txDcsIdx by remember {
        mutableIntStateOf(RadioTables.DCS_CODES.indexOf(initial.txSubAudio.dcsCode).coerceAtLeast(0))
    }
    var busyLock by remember { mutableStateOf(initial.busyLock) }
    var scanAdd by remember { mutableStateOf(initial.scanAdd) }
    var scramble by remember { mutableStateOf(initial.scramble) }
    var hopping by remember { mutableStateOf(initial.hopping) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = H8Colors.SurfaceCard
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Edit Channel ${String.format(Locale.US, "%03d", initial.index)}", style = MaterialTheme.typography.headlineMedium)
                if (!initial.isEmpty) {
                    TextButton(onClick = onDelete) { Text("Clear Slot", color = H8Colors.TxRed) }
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { if (it.length <= 12) name = it },
                label = { Text("Channel Name (max 12 chars)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = rxText,
                    onValueChange = { rxText = it },
                    label = { Text("RX Freq (MHz)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = txText,
                    onValueChange = { txText = it },
                    label = { Text("TX Freq (blank=RX only)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            // Quick Offset Helper Buttons
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Simplex" to 0.0, "-0.6M" to -0.6, "+0.6M" to 0.6, "+5.0M" to 5.0, "-5.0M" to -5.0).forEach { (lbl, diff) ->
                    AssistChip(
                        onClick = {
                            val rx = rxText.toDoubleOrNull() ?: return@AssistChip
                            txText = String.format(Locale.US, "%.5f", (rx + diff).coerceAtLeast(18.0))
                        },
                        label = { Text(lbl, fontSize = 11.sp) }
                    )
                }
            }

            // TX Power
            Text("TX Power", fontSize = 12.sp, color = H8Colors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TxPower.entries.forEach { p ->
                    FilterChip(
                        selected = power == p,
                        onClick = { power = p },
                        label = { Text("${p.label} (${p.wattsLabel})") }
                    )
                }
            }

            // Modulation & Bandwidth
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Modulation.entries.forEach { m ->
                    FilterChip(selected = modulation == m, onClick = { modulation = m }, label = { Text(m.label) })
                }
                Bandwidth.entries.forEach { b ->
                    FilterChip(selected = bandwidth == b, onClick = { bandwidth = b }, label = { Text(b.label) })
                }
            }

            // TX Sub-Audio Tone / DCS Picker
            Text("TX Sub-Audio (CTCSS / DCS)", fontSize = 12.sp, color = H8Colors.TextSecondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    SubAudioType.NONE to "None",
                    SubAudioType.CTCSS to "CTCSS",
                    SubAudioType.DCS_N to "DCS-N",
                    SubAudioType.DCS_I to "DCS-I"
                ).forEach { (t, lbl) ->
                    FilterChip(selected = txSubType == t, onClick = { txSubType = t }, label = { Text(lbl, fontSize = 12.sp) })
                }
            }

            if (txSubType == SubAudioType.CTCSS) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("CTCSS: ${RadioTables.CTCSS_TONES[txCtcssIdx]} Hz", fontFamily = FontFamily.Monospace, color = H8Colors.AmberPrimary)
                    Row {
                        IconButton(onClick = { txCtcssIdx = (txCtcssIdx - 1 + RadioTables.CTCSS_TONES.size) % RadioTables.CTCSS_TONES.size }) {
                            Icon(Icons.Rounded.Remove, contentDescription = null)
                        }
                        IconButton(onClick = { txCtcssIdx = (txCtcssIdx + 1) % RadioTables.CTCSS_TONES.size }) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                        }
                    }
                }
            } else if (txSubType == SubAudioType.DCS_N || txSubType == SubAudioType.DCS_I) {
                val suffix = if (txSubType == SubAudioType.DCS_I) "I" else "N"
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("DCS: D${String.format(Locale.US, "%03d", RadioTables.DCS_CODES[txDcsIdx])}$suffix", fontFamily = FontFamily.Monospace, color = H8Colors.CyanTelemetry)
                    Row {
                        IconButton(onClick = { txDcsIdx = (txDcsIdx - 1 + RadioTables.DCS_CODES.size) % RadioTables.DCS_CODES.size }) {
                            Icon(Icons.Rounded.Remove, contentDescription = null)
                        }
                        IconButton(onClick = { txDcsIdx = (txDcsIdx + 1) % RadioTables.DCS_CODES.size }) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                        }
                    }
                }
            }

            // Feature Switches
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = scanAdd, onClick = { scanAdd = !scanAdd }, label = { Text("Scan Add") })
                FilterChip(selected = busyLock, onClick = { busyLock = !busyLock }, label = { Text("Busy Lock") })
                FilterChip(selected = scramble, onClick = { scramble = !scramble }, label = { Text("Scramble") })
                FilterChip(selected = hopping, onClick = { hopping = !hopping }, label = { Text("Hopping") })
            }

            Spacer(Modifier.height(4.dp))

            Button(
                onClick = {
                    val rxHz = ((rxText.toDoubleOrNull() ?: 146.52) * 1_000_000.0).roundToLong()
                    val txHz = if (txText.isBlank()) 0L else ((txText.toDoubleOrNull() ?: (rxHz / 1_000_000.0)) * 1_000_000.0).roundToLong()
                    val sub = when (txSubType) {
                        SubAudioType.NONE -> SubAudio()
                        SubAudioType.CTCSS -> SubAudio(SubAudioType.CTCSS, ctcssHz = RadioTables.CTCSS_TONES[txCtcssIdx])
                        SubAudioType.DCS_N -> SubAudio(SubAudioType.DCS_N, dcsCode = RadioTables.DCS_CODES[txDcsIdx])
                        SubAudioType.DCS_I -> SubAudio(SubAudioType.DCS_I, dcsCode = RadioTables.DCS_CODES[txDcsIdx])
                    }
                    onSave(
                        initial.copy(
                            name = name.trim(),
                            rxFreqHz = rxHz,
                            txFreqHz = txHz,
                            txSubAudio = sub,
                            power = power,
                            bandwidth = bandwidth,
                            modulation = modulation,
                            busyLock = busyLock,
                            scanAdd = scanAdd,
                            scramble = scramble,
                            hopping = hopping
                        )
                    )
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Text("Save Channel ${String.format(Locale.US, "%03d", initial.index)}", fontWeight = FontWeight.Bold)
            }
        }
    }
}
