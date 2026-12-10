package com.tidradio.h8link.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import com.tidradio.h8link.model.BleDeviceInfo
import com.tidradio.h8link.model.BleServiceTarget
import com.tidradio.h8link.model.ConnectionState
import com.tidradio.h8link.protocol.H8Protocol
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Dual-Link Bluetooth Transport for TIDRADIO TD-H8 Gen 4:
 *  - BLE GATT (0xFF00 / 0xAE30 / 0xAF00 / 0xAE00): AT+MPTT, AT+BGMODE, AT+GMR, CPS EEPROM Read/Write
 *  - Classic SPP (0x1101 JL_SPP): CH_KEY=+, CH_KEY=-, +SPP=P/R, AT+MPTT, +POWER=0
 *
 * Both links can be active simultaneously so BLE and Classic SPP commands route to the exact
 * firmware handler that supports them.
 */
@SuppressLint("MissingPermission")
class RadioBleManager(
    private val context: Context,
    private val scope: CoroutineScope
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _isBleConnected = MutableStateFlow(false)
    val isBleConnected: StateFlow<Boolean> = _isBleConnected.asStateFlow()

    private val _isSppConnected = MutableStateFlow(false)
    val isSppConnected: StateFlow<Boolean> = _isSppConnected.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<BleDeviceInfo>>(emptyList())
    val scannedDevices: StateFlow<List<BleDeviceInfo>> = _scannedDevices.asStateFlow()

    private val _discoveredServices = MutableStateFlow<List<String>>(emptyList())
    val discoveredServices: StateFlow<List<String>> = _discoveredServices.asStateFlow()

    private val _connectedName = MutableStateFlow("Not Connected")
    val connectedName: StateFlow<String> = _connectedName.asStateFlow()

    private val _connectedAddress = MutableStateFlow("")
    val connectedAddress: StateFlow<String> = _connectedAddress.asStateFlow()

    data class IncomingPacket(val source: String, val bytes: ByteArray)

    private val _incomingPackets = MutableSharedFlow<IncomingPacket>(extraBufferCapacity = 128)
    val incomingPackets = _incomingPackets.asSharedFlow()

    private val _statusLog = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val statusLog = _statusLog.asSharedFlow()

    private val prefs = context.getSharedPreferences("h8_link_prefs", Context.MODE_PRIVATE)
    private var gatt: BluetoothGatt? = null
    private var sppSocket: BluetoothSocket? = null
    private var sppReaderJob: Job? = null
    private var scanJob: Job? = null
    private var reconnectJob: Job? = null
    private var isSimulated = false
    @Volatile
    private var userInitiatedDisconnect = false
    private var lastAttemptedAddress: String = ""
    private var lastAttemptedName: String = ""

    private val charMap = mutableMapOf<Pair<UUID, UUID>, BluetoothGattCharacteristic>()
    private val descriptorQueue = ConcurrentLinkedQueue<BluetoothGattDescriptor>()
    private var writingDescriptor = false

    private val rxQueue = Channel<ByteArray>(capacity = 64)
    private val bleWriteMutex = Mutex()
    @Volatile
    private var pendingWriteDeferred: CompletableDeferred<Int>? = null

    fun isBluetoothAvailable(): Boolean = adapter != null
    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    private fun updateAggregateConnectionState() {
        _connectionState.value = when {
            isSimulated -> ConnectionState.SIMULATED
            _isBleConnected.value -> ConnectionState.CONNECTED_BLE
            _isSppConnected.value -> ConnectionState.CONNECTED_SPP
            scanJob?.isActive == true -> ConnectionState.SCANNING
            else -> ConnectionState.DISCONNECTED
        }
    }

    fun refreshPairedClassicDevices(): List<BleDeviceInfo> {
        val bonded = try {
            adapter?.bondedDevices?.mapNotNull { dev ->
                val name = dev.name ?: "Paired BT Device"
                // Exclude BLE-only bonds (e.g. TD-H8-4rd-0465(BLE)) so Classic SPP/HFP always targets the BR/EDR radio!
                val isLeOnly = dev.type == BluetoothDevice.DEVICE_TYPE_LE ||
                    name.contains("(BLE)", ignoreCase = true) ||
                    name.endsWith("-BLE", ignoreCase = true)
                if (isLeOnly) return@mapNotNull null
                BleDeviceInfo(
                    name = name,
                    address = dev.address,
                    rssi = -55,
                    isTidRadio = isTidRadioName(name),
                    isPairedClassic = true
                )
            } ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
        return bonded.sortedByDescending { it.isTidRadio }
    }

    /**
     * Finds the bonded Classic BR/EDR TD-H8 radio (e.g. TD-H8-4rd-8282) for HFP/SCO audio & SPP auto-connect.
     */
    fun findPairedClassicTidRadio(): BleDeviceInfo? =
        refreshPairedClassicDevices().firstOrNull { it.isTidRadio }

    private fun isTidRadioName(name: String): Boolean {
        val up = name.uppercase(Locale.US)
        return up.contains("TD-H8") || up.contains("TD-H3") || up.contains("TID") ||
            up.contains("H8") || up.contains("ODMASTER") || up.contains("JL_")
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = result.scanRecord?.deviceName ?: dev.name ?: return
            if (name.isBlank()) return
            val info = BleDeviceInfo(
                name = name,
                address = dev.address,
                rssi = result.rssi,
                isTidRadio = isTidRadioName(name),
                isPairedClassic = false
            )
            val current = _scannedDevices.value.toMutableList()
            val existingIdx = current.indexOfFirst { it.address == info.address && !it.isPairedClassic }
            if (existingIdx >= 0) current[existingIdx] = info else current.add(info)
            _scannedDevices.value = current.sortedWith(
                compareByDescending<BleDeviceInfo> { it.isTidRadio }
                    .thenByDescending { it.rssi }
            )
        }

        override fun onScanFailed(errorCode: Int) {
            scope.launch { _statusLog.emit("BLE scan failed (code $errorCode)") }
            updateAggregateConnectionState()
        }
    }

    fun startScan(timeoutMs: Long = 12_000L) {
        val bleScanner = adapter?.bluetoothLeScanner
        if (bleScanner == null || !isBluetoothEnabled()) {
            scope.launch { _statusLog.emit("Bluetooth is turned off or unavailable") }
            return
        }
        stopScan()
        _scannedDevices.value = emptyList()
        if (!_isBleConnected.value && !_isSppConnected.value && !isSimulated) {
            _connectionState.value = ConnectionState.SCANNING
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        try {
            bleScanner.startScan(null, settings, scanCallback)
            scope.launch { _statusLog.emit("Scanning for TD-H8-4rd BLE & Classic devices...") }
            scanJob = scope.launch {
                delay(timeoutMs)
                stopScan()
            }
        } catch (e: SecurityException) {
            scope.launch { _statusLog.emit("Missing Bluetooth Scan permission: ${e.message}") }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        updateAggregateConnectionState()
    }

    /**
     * Connects BLE GATT and optionally auto-bridges Classic SPP if a matching paired TD-H8/TIDRADIO device exists.
     */
    fun connectBle(address: String, displayName: String, autoLinkClassicSpp: Boolean = false) {
        stopScan()
        reconnectJob?.cancel()
        reconnectJob = null
        userInitiatedDisconnect = false
        isSimulated = false
        lastAttemptedAddress = address
        lastAttemptedName = displayName
        disconnectBleOnly()
        val device = try {
            adapter?.getRemoteDevice(address)
        } catch (_: Exception) {
            null
        } ?: return

        _connectionState.value = ConnectionState.CONNECTING
        _connectedName.value = displayName
        _connectedAddress.value = address
        scope.launch { _statusLog.emit("Connecting BLE GATT to $displayName ($address)...") }

        try {
            gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            } else {
                device.connectGatt(context, false, gattCallback)
            }
        } catch (e: SecurityException) {
            updateAggregateConnectionState()
            scope.launch { _statusLog.emit("BLE connect permission denied: ${e.message}") }
        }

        // Auto-link Classic SPP simultaneously for CH_KEY=+ / CH_KEY=- support
        if (autoLinkClassicSpp && !_isSppConnected.value) {
            tryAutoConnectMatchingSpp(displayName, address)
        }
    }

    fun getLastSavedBleDevice(): Pair<String, String>? {
        val addr = prefs.getString("last_ble_addr", null)?.takeIf { it.isNotBlank() } ?: return null
        val name = prefs.getString("last_ble_name", "TD-H8-4rd(BLE)") ?: "TD-H8-4rd(BLE)"
        return addr to name
    }

    fun tryAutoReconnectLastRadio(): Boolean {
        if (isSimulated || _isBleConnected.value || _connectionState.value == ConnectionState.CONNECTING) return false
        if (!isBluetoothEnabled()) return false
        val (addr, name) = getLastSavedBleDevice() ?: return false
        scope.launch { _statusLog.emit("Auto-reconnecting to last radio $name ($addr)...") }
        connectBle(addr, name, autoLinkClassicSpp = false)
        return true
    }

    fun tryAutoConnectMatchingSpp(bleName: String = "", bleAddress: String = ""): Boolean {
        val paired = refreshPairedClassicDevices()
        val basePrefix = bleName.removeSuffix("(BLE)").removeSuffix("-ble").removeSuffix("-BLE").trim()
        val match = paired.firstOrNull { basePrefix.isNotEmpty() && it.name.equals(basePrefix, ignoreCase = true) }
            ?: paired.firstOrNull { it.isTidRadio }

        if (match != null) {
            if (_isSppConnected.value) return true
            scope.launch {
                _statusLog.emit("Auto-linking Classic BT (Audio + SPP) to ${match.name} (${match.address})...")
                connectClassicSpp(match.address, match.name, keepBle = true)
            }
            return true
        }
        return false
    }

    fun connectClassicSpp(address: String, displayName: String, keepBle: Boolean = true) {
        stopScan()
        isSimulated = false
        if (!keepBle) disconnectBleOnly()
        disconnectSppOnly()

        val device = try {
            adapter?.getRemoteDevice(address)
        } catch (_: Exception) {
            null
        } ?: return

        if (!_isBleConnected.value) {
            _connectionState.value = ConnectionState.CONNECTING
            _connectedName.value = displayName
            _connectedAddress.value = address
        }
        scope.launch { _statusLog.emit("Opening Classic SPP (JL_SPP) to $displayName...") }

        sppReaderJob = scope.launch(Dispatchers.IO) {
            try {
                // Try standard secure SPP first, then insecure RFCOMM fallback (common on JieLi AC695N)
                val socket = try {
                    val s = device.createRfcommSocketToServiceRecord(H8Protocol.SPP_UUID)
                    adapter?.cancelDiscovery()
                    s.connect()
                    s
                } catch (_: IOException) {
                    val s2 = device.createInsecureRfcommSocketToServiceRecord(H8Protocol.SPP_UUID)
                    adapter?.cancelDiscovery()
                    s2.connect()
                    s2
                }
                sppSocket = socket
                _isSppConnected.value = true
                if (!_isBleConnected.value) {
                    _connectedName.value = displayName
                    _connectedAddress.value = address
                }
                val curSvcs = _discoveredServices.value.toMutableList()
                if (curSvcs.none { it.contains("SPP") }) {
                    curSvcs.add("Classic SPP 0x1101 (JL_SPP)")
                    _discoveredServices.value = curSvcs
                }
                updateAggregateConnectionState()
                _statusLog.emit("Classic SPP connected to $displayName (CH_KEY=+/- ready!)")

                val input = socket.inputStream
                val buf = ByteArray(1024)
                while (isActive) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    val data = buf.copyOf(read)
                    rxQueue.trySend(data)
                    _incomingPackets.emit(IncomingPacket("SPP", data))
                }
            } catch (e: Exception) {
                _statusLog.emit("Classic SPP closed: ${e.message ?: "not paired or radio out of range"}")
            } finally {
                _isSppConnected.value = false
                updateAggregateConnectionState()
            }
        }
    }

    fun enableSimulator() {
        stopScan()
        disconnect()
        isSimulated = true
        _isBleConnected.value = true
        _isSppConnected.value = true
        _connectionState.value = ConnectionState.SIMULATED
        _connectedName.value = "TD-H8-4rd-SIM (Virtual)"
        _connectedAddress.value = "JL:AC:69:5N:04:12"
        _discoveredServices.value = listOf(
            "0x1800 GAP",
            "0xFF00 Odmaster (FF01/FF02/FF21/FF22)",
            "0xAE30 JieLi UART (AE01/AE02)",
            "0xAF00 Custom (AF01/AF02)",
            "0xAE00 RCSP OTA (AE01/AE02)",
            "Classic SPP 0x1101 (JL_SPP)"
        )
        scope.launch { _statusLog.emit("Virtual TD-H8 Gen 4 Simulator active (Dual BLE + SPP)") }
    }

    private fun disconnectBleOnly() {
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {}
        gatt = null
        charMap.clear()
        descriptorQueue.clear()
        writingDescriptor = false
        pendingWriteDeferred?.cancel()
        pendingWriteDeferred = null
        _isBleConnected.value = false
    }

    private fun disconnectSppOnly() {
        sppReaderJob?.cancel()
        sppReaderJob = null
        try { sppSocket?.close() } catch (_: IOException) {}
        sppSocket = null
        _isSppConnected.value = false
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null
        stopScan()
        isSimulated = false
        disconnectBleOnly()
        disconnectSppOnly()
        _discoveredServices.value = emptyList()
        _connectionState.value = ConnectionState.DISCONNECTED
        _connectedName.value = "Not Connected"
        _connectedAddress.value = ""
    }

    private fun scheduleAutoReconnectIfUnexpected() {
        if (userInitiatedDisconnect || isSimulated || !isBluetoothEnabled()) return
        val addr = lastAttemptedAddress.ifBlank { getLastSavedBleDevice()?.first ?: "" }
        if (addr.isBlank()) return
        val name = lastAttemptedName.ifBlank { getLastSavedBleDevice()?.second ?: "TD-H8-4rd(BLE)" }
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val delaysMs = longArrayOf(2000L, 4000L, 8000L, 12000L)
            for ((attempt, waitMs) in delaysMs.withIndex()) {
                delay(waitMs)
                if (userInitiatedDisconnect || _isBleConnected.value || isSimulated || !isBluetoothEnabled()) break
                _statusLog.emit("Reconnecting to $name (attempt ${attempt + 1}/${delaysMs.size})...")
                val dev = try { adapter?.getRemoteDevice(addr) } catch (_: Exception) { null } ?: break
                try {
                    disconnectBleOnly()
                    _connectionState.value = ConnectionState.CONNECTING
                    gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        dev.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                    } else {
                        dev.connectGatt(context, false, gattCallback)
                    }
                } catch (_: Exception) {
                    break
                }
                delay(3500L)
                if (_isBleConnected.value) break
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                reconnectJob?.cancel()
                reconnectJob = null
                val addr = g.device?.address ?: lastAttemptedAddress
                val name = _connectedName.value.takeIf { it.isNotBlank() && it != "Not Connected" }
                    ?: g.device?.name ?: "TD-H8-4rd(BLE)"
                if (addr.isNotBlank()) {
                    prefs.edit().putString("last_ble_addr", addr).putString("last_ble_name", name).apply()
                }
                scope.launch { _statusLog.emit("BLE link up — negotiating MTU 247 & discovering services...") }
                try {
                    g.requestMtu(247)
                } catch (_: Exception) {
                    g.discoverServices()
                }
            } else {
                scope.launch { _statusLog.emit("BLE disconnected (status=$status)") }
                _isBleConnected.value = false
                charMap.clear()
                pendingWriteDeferred?.cancel()
                pendingWriteDeferred = null
                updateAggregateConnectionState()
                scheduleAutoReconnectIfUnexpected()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            scope.launch { _statusLog.emit("BLE MTU negotiated: $mtu bytes") }
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                scope.launch { _statusLog.emit("GATT service discovery failed ($status)") }
                return
            }
            charMap.clear()
            descriptorQueue.clear()
            val summary = mutableListOf<String>()

            val priorityDescs = mutableListOf<BluetoothGattDescriptor>()
            val otherDescs = mutableListOf<BluetoothGattDescriptor>()
            for (svc in g.services) {
                val shortSvc = svc.uuid.toString().substring(4, 8).uppercase(Locale.US)
                val charNames = svc.characteristics.map { c ->
                    charMap[svc.uuid to c.uuid] = c
                    c.uuid.toString().substring(4, 8).uppercase(Locale.US)
                }
                summary.add("0x$shortSvc (${charNames.joinToString("/")})")

                for (c in svc.characteristics) {
                    val props = c.properties
                    val canNotify = (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                    val canIndicate = (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                    // Subscribe only to Service 0xFF00 notify channels (0xFF01 CPS + 0xFF21 AT/RSSI)
                    // to avoid unnecessary CCCD writes on unused JieLi services that trigger firmware busy mode.
                    if ((canNotify || canIndicate) && svc.uuid == H8Protocol.SERVICE_FF00) {
                        g.setCharacteristicNotification(c, true)
                        c.getDescriptor(H8Protocol.CCCD_UUID)?.let { desc ->
                            priorityDescs.add(desc)
                        }
                    }
                }
            }
            priorityDescs.forEach { descriptorQueue.add(it) }
            otherDescs.forEach { descriptorQueue.add(it) }
            if (_isSppConnected.value) summary.add("Classic SPP 0x1101 (JL_SPP)")
            _discoveredServices.value = summary
            scope.launch { _statusLog.emit("Discovered ${summary.size} services. Enabling ${descriptorQueue.size} notify channels...") }
            if (descriptorQueue.isEmpty()) {
                _isBleConnected.value = true
                updateAggregateConnectionState()
            } else {
                processNextDescriptor(g)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            writingDescriptor = false
            processNextDescriptor(g)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            pendingWriteDeferred?.complete(status)
        }

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                val data = characteristic.value ?: return
                handleBleNotification(characteristic.uuid, data)
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleBleNotification(characteristic.uuid, value)
        }
    }

    private fun handleBleNotification(uuid: UUID, data: ByteArray) {
        val tag = "BLE:${uuid.toString().substring(4, 8).uppercase(Locale.US)}"
        // Isolate CPS rxQueue strictly to 0xFF01 so AT+RSSI? / AT+GMR / AT+NAME? replies on 0xFF21
        // can NEVER pollute a CPS handshake or leave the radio stuck in Clone Mode.
        if (uuid == H8Protocol.CHAR_FF01_NOTIFY) {
            rxQueue.trySend(data)
        }
        scope.launch { _incomingPackets.emit(IncomingPacket(tag, data)) }
    }

    private fun processNextDescriptor(g: BluetoothGatt) {
        if (writingDescriptor) return
        val next = descriptorQueue.poll()
        if (next == null) {
            if (!_isBleConnected.value) {
                _isBleConnected.value = true
                updateAggregateConnectionState()
                scope.launch { _statusLog.emit("BLE ready — all notify channels active (0xFF01 / 0xFF21)") }
            }
            return
        }
        writingDescriptor = true
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val rc = g.writeDescriptor(next, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                if (rc != BluetoothStatusCodes.SUCCESS) {
                    writingDescriptor = false
                    processNextDescriptor(g)
                }
            } else {
                @Suppress("DEPRECATION")
                next.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                val ok = g.writeDescriptor(next)
                if (!ok) {
                    writingDescriptor = false
                    processNextDescriptor(g)
                }
            }
        } catch (_: Exception) {
            writingDescriptor = false
            processNextDescriptor(g)
        }
    }

    private fun resolveWriteCharacteristic(target: BleServiceTarget): BluetoothGattCharacteristic? {
        val desired = when (target) {
            BleServiceTarget.ODMASTER_PRIMARY -> H8Protocol.SERVICE_FF00 to H8Protocol.CHAR_FF02_WRITE
            BleServiceTarget.ODMASTER_SECONDARY -> H8Protocol.SERVICE_FF00 to H8Protocol.CHAR_FF22_WRITE
            BleServiceTarget.JIELI_TRANSPARENT -> H8Protocol.SERVICE_AE30 to H8Protocol.CHAR_AE01_WRITE
            BleServiceTarget.CUSTOM_AF00 -> H8Protocol.SERVICE_AF00 to H8Protocol.CHAR_AF01_WRITE
            BleServiceTarget.JIELI_RCSP -> H8Protocol.SERVICE_AE00 to H8Protocol.CHAR_AE01_WRITE
        }
        return charMap[desired]
            ?: charMap[H8Protocol.SERVICE_FF00 to H8Protocol.CHAR_FF02_WRITE]
            ?: charMap[H8Protocol.SERVICE_AE30 to H8Protocol.CHAR_AE01_WRITE]
            ?: charMap.values.firstOrNull {
                (it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)) != 0
            }
    }

    fun sendOverSpp(bytes: ByteArray): Boolean {
        if (isSimulated) return true
        val sock = sppSocket ?: return false
        if (!_isSppConnected.value) return false
        scope.launch(Dispatchers.IO) {
            try {
                sock.outputStream.write(bytes)
                sock.outputStream.flush()
            } catch (_: IOException) {
                _isSppConnected.value = false
                updateAggregateConnectionState()
            }
        }
        return true
    }

    suspend fun sendOverBleAsync(bytes: ByteArray, target: BleServiceTarget, timeoutMs: Long = 800L): Boolean {
        if (isSimulated) return true
        return bleWriteMutex.withLock {
            val g = gatt ?: return@withLock false
            if (!_isBleConnected.value) return@withLock false
            val ch = resolveWriteCharacteristic(target) ?: return@withLock false
            val writeType = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            val deferred = CompletableDeferred<Int>()
            pendingWriteDeferred = deferred
            var started = false
            var lastRc = -1
            for (attempt in 0..4) {
                started = try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        lastRc = g.writeCharacteristic(ch, bytes, writeType)
                        lastRc == BluetoothStatusCodes.SUCCESS
                    } else {
                        @Suppress("DEPRECATION")
                        ch.writeType = writeType
                        @Suppress("DEPRECATION")
                        ch.value = bytes
                        @Suppress("DEPRECATION")
                        g.writeCharacteristic(ch)
                    }
                } catch (_: Exception) {
                    false
                }
                if (started || attempt == 4) break
                delay(40L)
            }
            if (!started) {
                android.util.Log.w("H8Ble", "writeCharacteristic failed after retries (rc=$lastRc, writeType=$writeType)")
                pendingWriteDeferred = null
                return@withLock false
            }
            val status = withTimeoutOrNull(timeoutMs) { deferred.await() }
            pendingWriteDeferred = null
            status == BluetoothGatt.GATT_SUCCESS || status == null
        }
    }

    fun sendOverBle(bytes: ByteArray, target: BleServiceTarget): Boolean {
        if (isSimulated) return true
        if (gatt == null || !_isBleConnected.value) return false
        scope.launch { sendOverBleAsync(bytes, target) }
        return true
    }

    /**
     * Smart router: prefers Classic SPP when preferSpp=true (required for CH_KEY=+/- and +POWER=0),
     * otherwise prefers BLE GATT and falls back to SPP.
     */
    fun sendBytes(bytes: ByteArray, target: BleServiceTarget, preferSpp: Boolean = false): String {
        if (isSimulated) return "SIM"
        if (preferSpp) {
            if (_isSppConnected.value && sendOverSpp(bytes)) return "SPP"
            if (_isBleConnected.value && sendOverBle(bytes, target)) return "BLE:${target.serviceShort}"
            return "OFFLINE"
        } else {
            if (_isBleConnected.value && sendOverBle(bytes, target)) return "BLE:${target.serviceShort}"
            if (_isSppConnected.value && sendOverSpp(bytes)) return "SPP"
            return "OFFLINE"
        }
    }

    fun drainRxQueue() {
        while (rxQueue.tryReceive().isSuccess) {
            // discard stale frames
        }
    }

    suspend fun awaitResponse(timeoutMs: Long = 1500L): ByteArray? =
        awaitPacket(minBytes = 1, timeoutMs = timeoutMs, interChunkMs = 50L)

    /**
     * Reassembles fragmented BLE notifications (e.g., 36-byte CPS read replies split across 20B packets)
     * until [minBytes] are received or [timeoutMs] expires.
     */
    suspend fun awaitPacket(
        minBytes: Int = 1,
        timeoutMs: Long = 1500L,
        interChunkMs: Long = 65L
    ): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) break
            val wait = if (out.size() >= minBytes) minOf(remaining, interChunkMs) else minOf(remaining, 300L)
            val chunk = withTimeoutOrNull(wait) { rxQueue.receive() }
            if (chunk != null) {
                out.write(chunk)
                if (out.size() >= minBytes) {
                    // Drain one brief trailing window in case a multi-part notification is in flight
                    val extra = withTimeoutOrNull(interChunkMs) { rxQueue.receive() }
                    if (extra != null) out.write(extra)
                    break
                }
            } else if (out.size() > 0) {
                break
            }
        }
        return if (out.size() > 0) out.toByteArray() else null
    }
}
