package com.kribot.companion.hardware

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import com.kribot.companion.domain.ArmingState
import com.kribot.companion.domain.BleDeviceSummary
import com.kribot.companion.domain.BleEnvelope
import com.kribot.companion.domain.BleUuids
import com.kribot.companion.domain.CapabilitySnapshot
import com.kribot.companion.domain.ConnectionState
import com.kribot.companion.domain.Expression
import com.kribot.companion.domain.MovementAction
import com.kribot.companion.domain.ProtocolConstants
import com.kribot.companion.domain.ProtocolErrorCode
import com.kribot.companion.domain.SensorSnapshot
import com.kribot.companion.domain.SoundPreset
import com.kribot.companion.domain.TimeProvider
import com.kribot.companion.domain.TransportMode
import com.kribot.companion.domain.ValidatedBehaviorPlan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import java.util.UUID

@SuppressLint("MissingPermission")
class BleRobotTransport(
    private val context: Context,
    private val clock: TimeProvider
) : RobotTransport {

    override val mode: TransportMode = TransportMode.BLE_REAL

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val writeMutex = Mutex()
    private val reassembler = BleFrameReassembler(clock)

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _armingState = MutableStateFlow(ArmingState.DISARMED)
    override val armingState: StateFlow<ArmingState> = _armingState.asStateFlow()

    private val _capabilities = MutableStateFlow(CapabilitySnapshot.realDefault())
    override val capabilities: StateFlow<CapabilitySnapshot> = _capabilities.asStateFlow()

    private val _sensors = MutableStateFlow(
        SensorSnapshot(distanceCm = -1, cliffDetected = false, sensorValid = false, timestampMs = 0L)
    )
    override val sensors: StateFlow<SensorSnapshot> = _sensors.asStateFlow()

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val _discoveredDevices = MutableStateFlow<List<BleDeviceSummary>>(emptyList())
    val discoveredDevices: StateFlow<List<BleDeviceSummary>> = _discoveredDevices.asStateFlow()

    private var sessionCounter = 0
    override var currentSessionId: String = "ble-s0"
        private set

    private var selectedDeviceAddress: String? = null
    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var txChar: BluetoothGattCharacteristic? = null
    private var urgentStopChar: BluetoothGattCharacteristic? = null
    private var negotiatedAttPayload = 20
    private var pendingWriteAck: CompletableDeferred<Boolean>? = null
    private var heartbeatJob: Job? = null
    private var activePlan: ValidatedBehaviorPlan? = null
    private var activePlanId: String? = null
    private var scanCallback: ScanCallback? = null

    fun selectDevice(address: String) {
        selectedDeviceAddress = address
    }

    fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hasPerm(android.Manifest.permission.BLUETOOTH_SCAN) &&
                hasPerm(android.Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            hasPerm(android.Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    fun startScan() {
        if (!hasBlePermissions()) {
            scope.launch {
                _events.emit(TransportEvent.TransportError(ProtocolErrorCode.BLE_DISCONNECTED, "BLE permissions not granted"))
            }
            return
        }
        val adapter = getBluetoothAdapter()
        val scanner = adapter?.bluetoothLeScanner
        if (adapter == null || !adapter.isEnabled || scanner == null) {
            scope.launch {
                _events.emit(TransportEvent.TransportError(ProtocolErrorCode.BLE_DISCONNECTED, "Bluetooth adapter disabled or unavailable"))
            }
            return
        }
        stopScan()
        _discoveredDevices.value = emptyList()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val entry = BleDeviceSummary(
                    name = device.name ?: "Kribot-ESP32",
                    address = device.address,
                    rssi = result.rssi
                )
                val current = _discoveredDevices.value.toMutableList()
                val idx = current.indexOfFirst { it.address == entry.address }
                if (idx >= 0) current[idx] = entry else current.add(entry)
                _discoveredDevices.value = current
            }
        }
        scanCallback = callback
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(BleUuids.SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(listOf(filter), settings, callback)
    }

    fun stopScan() {
        val cb = scanCallback ?: return
        scanCallback = null
        try {
            getBluetoothAdapter()?.bluetoothLeScanner?.stopScan(cb)
        } catch (_: Exception) {
        }
    }

    override suspend fun connect() {
        if (!hasBlePermissions()) {
            _events.emit(TransportEvent.TransportError(ProtocolErrorCode.BLE_DISCONNECTED, "Grant Bluetooth permissions before connecting"))
            return
        }
        val address = selectedDeviceAddress ?: _discoveredDevices.value.firstOrNull()?.address
        if (address == null) {
            _events.emit(
                TransportEvent.TransportError(
                    ProtocolErrorCode.BLE_DISCONNECTED,
                    "No ESP32 device selected. Scan and pick Kribot-ESP32 first."
                )
            )
            return
        }
        val adapter = getBluetoothAdapter()
        val device: BluetoothDevice? = try {
            adapter?.getRemoteDevice(address)
        } catch (_: Exception) {
            null
        }
        if (device == null) {
            _events.emit(TransportEvent.TransportError(ProtocolErrorCode.BLE_DISCONNECTED, "Bluetooth device $address unavailable"))
            return
        }

        stopScan()
        sessionCounter++
        currentSessionId = "ble-s$sessionCounter"
        _connectionState.value = ConnectionState.CONNECTING
        _armingState.value = ArmingState.DISARMED
        reassembler.reset()

        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    override suspend fun disconnect(reason: String) {
        heartbeatJob?.cancel()
        heartbeatJob = null
        activePlan = null
        activePlanId = null
        reassembler.reset()
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        rxChar = null
        txChar = null
        urgentStopChar = null
        _armingState.value = ArmingState.DISARMED
        _connectionState.value = ConnectionState.DISCONNECTED
        _events.emit(TransportEvent.Disconnected(reason))
    }

    override suspend fun arm(): Boolean {
        if (_connectionState.value != ConnectionState.CONNECTED) return false
        return sendEnvelope(BleEnvelope(type = "ARM", session = currentSessionId))
    }

    override suspend fun disarm(reason: String) {
        activePlan = null
        activePlanId = null
        _armingState.value = ArmingState.DISARMED
        sendEnvelope(BleEnvelope(type = "DISARM", session = currentSessionId, reason = reason))
        _events.emit(TransportEvent.ArmingChanged(ArmingState.DISARMED, reason))
    }

    override suspend fun submitPlan(planId: String, plan: ValidatedBehaviorPlan): Boolean {
        if (_connectionState.value != ConnectionState.CONNECTED) {
            _events.emit(TransportEvent.PlanAborted(currentSessionId, planId, ProtocolErrorCode.BLE_DISCONNECTED, "BLE not connected"))
            return false
        }
        activePlan = plan
        activePlanId = planId
        val envelope = BleEnvelope(
            type = "PLAN",
            session = currentSessionId,
            id = planId,
            steps = plan.sequence.map { it.toWire() }
        )
        return sendEnvelope(envelope)
    }

    override suspend fun notifyStepReady(sessionId: String, planId: String, stepIndex: Int) {
        if (_connectionState.value != ConnectionState.CONNECTED) return
        sendEnvelope(
            BleEnvelope(
                type = "STEP_READY",
                session = sessionId,
                id = planId,
                index = stepIndex
            )
        )
    }

    override suspend fun sendUrgentStop(reason: String) {
        activePlan = null
        activePlanId = null
        _armingState.value = ArmingState.DISARMED
        val char = urgentStopChar
        val currentGatt = gatt
        if (char != null && currentGatt != null) {
            val payload = "STOP\n".toByteArray(Charsets.UTF_8)
            writeCharacteristicCompat(currentGatt, char, payload, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        } else if (_connectionState.value == ConnectionState.CONNECTED) {
            sendEnvelope(BleEnvelope(type = "STOP", session = currentSessionId, reason = reason))
        }
        _events.emit(TransportEvent.ArmingChanged(ArmingState.DISARMED, "Urgent stop: $reason"))
    }

    private suspend fun sendEnvelope(envelope: BleEnvelope): Boolean {
        val currentGatt = gatt ?: return false
        val rx = rxChar ?: return false
        val encoded = json.encodeToString(BleEnvelope.serializer(), envelope)
        val chunks = BleFrameCodec.chunkMessage(encoded, negotiatedAttPayload)
        return writeMutex.withLock {
            for (chunk in chunks) {
                val deferred = CompletableDeferred<Boolean>()
                pendingWriteAck = deferred
                val started = writeCharacteristicCompat(
                    currentGatt,
                    rx,
                    chunk,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                )
                if (!started) {
                    pendingWriteAck = null
                    return@withLock false
                }
                val ok = deferred.await()
                if (!ok) return@withLock false
            }
            true
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _connectionState.value == ConnectionState.CONNECTED) {
                delay(ProtocolConstants.HEARTBEAT_INTERVAL_MS)
                sendEnvelope(BleEnvelope(type = "HEARTBEAT", session = currentSessionId))
            }
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray) {
        val results = reassembler.feed(bytes)
        scope.launch {
            for (item in results) {
                when (item) {
                    is FrameReassemblyResult.Error -> {
                        _events.emit(TransportEvent.TransportError(item.code, item.detail))
                    }
                    is FrameReassemblyResult.Message -> {
                        processEnvelope(item.jsonLine)
                    }
                }
            }
        }
    }

    private suspend fun processEnvelope(jsonLine: String) {
        val env = try {
            json.decodeFromString(BleEnvelope.serializer(), jsonLine)
        } catch (e: Exception) {
            _events.emit(TransportEvent.TransportError(ProtocolErrorCode.MALFORMED_JSON, "Invalid ESP32 JSON: ${e.message}"))
            return
        }
        if (env.session.isNotBlank() && env.session != currentSessionId && env.type != "CAPABILITIES") {
            return
        }
        when (env.type) {
            "CAPABILITIES" -> {
                val actions = env.enabledActions
                    ?.mapNotNull { MovementAction.fromWireName(it) }
                    ?.toSet()
                    ?: CapabilitySnapshot.realDefault().enabledActions
                val caps = CapabilitySnapshot(
                    protocolVersion = env.v,
                    firmwareVersion = env.firmwareVersion ?: "esp32-unknown",
                    isMock = false,
                    enabledActions = actions
                )
                _capabilities.value = caps
                _connectionState.value = ConnectionState.CONNECTED
                _armingState.value = ArmingState.DISARMED
                _events.emit(TransportEvent.Connected(currentSessionId, caps))
                startHeartbeatLoop()
            }
            "ARM" -> {
                val armed = env.armed == true
                val next = if (armed) ArmingState.ARMED else ArmingState.DISARMED
                _armingState.value = next
                _events.emit(TransportEvent.ArmingChanged(next, env.reason ?: next.name))
            }
            "DISARM" -> {
                _armingState.value = ArmingState.DISARMED
                _events.emit(TransportEvent.ArmingChanged(ArmingState.DISARMED, env.reason ?: "Disarmed"))
            }
            "SENSORS" -> {
                _sensors.value = SensorSnapshot(
                    distanceCm = env.distanceCm ?: -1,
                    cliffDetected = env.cliff ?: false,
                    sensorValid = env.sensorValid ?: false,
                    timestampMs = clock.monotonicMillis()
                )
            }
            "PLAN_ACCEPTED" -> {
                env.id?.let { _events.emit(TransportEvent.PlanAccepted(currentSessionId, it)) }
            }
            "STEP_PREPARE" -> {
                val planId = env.id ?: return
                val idx = env.index ?: return
                val sound = SoundPreset.fromWireName(env.sound ?: "NONE") ?: SoundPreset.NONE
                val dur = env.durationMs ?: 0
                _events.emit(TransportEvent.StepPrepare(currentSessionId, planId, idx, sound, dur))
            }
            "STEP_STARTED" -> {
                val planId = env.id ?: return
                val idx = env.index ?: return
                val step = activePlan?.sequence?.getOrNull(idx) ?: return
                _events.emit(
                    TransportEvent.StepStarted(
                        currentSessionId,
                        planId,
                        idx,
                        step.action,
                        step.expression,
                        step.sound,
                        step.durationMs
                    )
                )
            }
            "STEP_DONE" -> {
                val planId = env.id ?: return
                val idx = env.index ?: return
                _events.emit(TransportEvent.StepDone(currentSessionId, planId, idx))
            }
            "PLAN_DONE" -> {
                val planId = env.id ?: return
                activePlan = null
                activePlanId = null
                _events.emit(TransportEvent.PlanDone(currentSessionId, planId))
            }
            "PLAN_ABORTED" -> {
                activePlan = null
                activePlanId = null
                val code = ProtocolErrorCode.fromWireName(env.reason ?: env.code) ?: ProtocolErrorCode.PLAN_REJECTED
                if (code == ProtocolErrorCode.OBSTACLE || code == ProtocolErrorCode.CLIFF ||
                    code == ProtocolErrorCode.SENSOR_INVALID || code == ProtocolErrorCode.SENSOR_STALE
                ) {
                    _armingState.value = ArmingState.FAULT_LATCHED
                }
                _events.emit(TransportEvent.PlanAborted(currentSessionId, env.id, code, env.reason ?: code.name))
            }
            "ERROR" -> {
                val code = ProtocolErrorCode.fromWireName(env.code ?: env.reason) ?: ProtocolErrorCode.MALFORMED_JSON
                _events.emit(TransportEvent.TransportError(code, env.reason ?: code.name))
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                g.requestMtu(185)
            } else {
                scope.launch {
                    disconnect("BLE_DISCONNECTED(status=$status)")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            negotiatedAttPayload = if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) mtu - 3 else 20
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                scope.launch { disconnect("Service discovery failed ($status)") }
                return
            }
            val service = g.getService(BleUuids.SERVICE_UUID)
            if (service == null) {
                scope.launch { disconnect("Kribot GATT service not found") }
                return
            }
            rxChar = service.getCharacteristic(BleUuids.RX_UUID)
            txChar = service.getCharacteristic(BleUuids.TX_UUID)
            urgentStopChar = service.getCharacteristic(BleUuids.URGENT_STOP_UUID)
            val tx = txChar
            if (tx == null || rxChar == null) {
                scope.launch { disconnect("Required RX/TX characteristics missing") }
                return
            }
            g.setCharacteristicNotification(tx, true)
            val cccd = tx.getDescriptor(BleUuids.CCCD_UUID)
            if (cccd != null) {
                writeDescriptorCompat(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                scope.launch {
                    sendEnvelope(BleEnvelope(type = "HELLO", session = currentSessionId))
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == BleUuids.CCCD_UUID) {
                scope.launch {
                    sendEnvelope(BleEnvelope(type = "HELLO", session = currentSessionId))
                }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            pendingWriteAck?.complete(status == BluetoothGatt.GATT_SUCCESS)
            pendingWriteAck = null
        }

        @Deprecated("Required for API < 33 compatibility")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid == BleUuids.TX_UUID) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                handleIncomingBytes(value)
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == BleUuids.TX_UUID) {
                handleIncomingBytes(value)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeCharacteristicCompat(
        g: BluetoothGatt,
        char: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(char, value, writeType) == BluetoothGatt.GATT_SUCCESS
        } else {
            char.writeType = writeType
            char.value = value
            g.writeCharacteristic(char)
        }
    }

    @Suppress("DEPRECATION")
    private fun writeDescriptorCompat(
        g: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(descriptor, value)
        } else {
            descriptor.value = value
            g.writeDescriptor(descriptor)
        }
    }

    private fun getBluetoothAdapter(): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    private fun hasPerm(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
