package com.ucom.smartlink.car.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import com.ucom.smartlink.car.log.OnDemandLogger
import com.ucom.smartlink.car.service.LinkPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicInteger

data class ScannedBleDevice(
    val address: String,
    val name: String,
    val rssi: Int
)

/**
 * Stabilized Android BLE GATT controller:
 * - Enforces `onCharacteristicWrite()` serialization (never overlaps GATT writes).
 * - Separates high-priority remote control commands from status polling queries.
 * - Handles `status == 133`, link loss, and Bluetooth adapter off/on cleanly with backoff.
 */
@SuppressLint("MissingPermission")
class BleEasyCarController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val logger: OnDemandLogger,
    private val onStateChanged: (LinkPhase, String, String) -> Unit,
    private val onStatusUpdated: (CarStatus) -> Unit,
    private val onModuleEvent: (BleProtocolCodec.RxFrame.Event) -> Unit
) {
    enum class BleResultError(val code: Int, val message: String) {
        DISCONNECTED(21, "차량 BT 미연결"),
        TIMEOUT(5, "차량 모듈 응답 시간 초과"),
        BUSY(31, "차량 제어 처리 중")
    }

    sealed class BleCommandResult {
        data class StatusOk(val status: CarStatus) : BleCommandResult()
        data class OptionOk(val options: CarOptions) : BleCommandResult()
        data class ControlOk(val ack: BleProtocolCodec.RxFrame.ControlAck) : BleCommandResult()
        data class ControlFailed(val ack: BleProtocolCodec.RxFrame.ControlAck) : BleCommandResult()
        data class TransportError(val err: BleResultError) : BleCommandResult()
    }

    private data class QueuedTx(
        val id: Int,
        val priority: Int, // 0 = ACK/Control, 1 = Option/Charger, 2 = Status poll
        val payload: ByteArray,
        val expectKind: ExpectKind,
        val timeoutMs: Long,
        val completion: CompletableDeferred<BleCommandResult>
    ) : Comparable<QueuedTx> {
        override fun compareTo(other: QueuedTx): Int =
            if (priority != other.priority) priority.compareTo(other.priority) else id.compareTo(other.id)
    }

    private enum class ExpectKind { NONE, STATUS, OPTION, CONTROL }

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager.adapter

    private val queueLock = Any()
    private val txQueue = PriorityQueue<QueuedTx>()
    private val seqGen = AtomicInteger(0)
    private val gattWriteMutex = Mutex()
    private val commandSlotMutex = Mutex()

    @Volatile
    private var gatt: BluetoothGatt? = null

    @Volatile
    private var txChar: BluetoothGattCharacteristic? = null

    @Volatile
    private var activeWriteDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var activeDescDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var pendingCommand: QueuedTx? = null

    @Volatile
    var isAuthenticated: Boolean = false
        private set

    @Volatile
    var cachedStatus: CarStatus = CarStatus()
        private set

    @Volatile
    var cachedOptions: CarOptions = CarOptions()
        private set

    @Volatile
    private var targetAddress: String? = null

    @Volatile
    private var targetAuthId: String = ""

    @Volatile
    private var shouldMaintainConnection: Boolean = false

    @Volatile
    private var backoffMs: Long = 2_000L

    private var connectionLoopJob: Job? = null
    private var workerJob: Job? = null
    private var authDeferred: CompletableDeferred<Boolean>? = null

    private val _scannedDevices = MutableStateFlow<List<ScannedBleDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedBleDevice>> = _scannedDevices.asStateFlow()

    @Volatile
    private var activeScanner: BluetoothLeScanner? = null

    @Volatile
    private var activeScanCallback: ScanCallback? = null

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF -> {
                    logger.w(TAG, "Bluetooth adapter OFF")
                    disconnectInternal("블루투스 꺼짐")
                }
                BluetoothAdapter.STATE_ON -> {
                    logger.i(TAG, "Bluetooth adapter ON")
                    if (shouldMaintainConnection) {
                        scheduleImmediateReconnect()
                    }
                }
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            context,
            btStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun shutdown() {
        stopConnectionLoop()
        stopScan()
        runCatching { context.unregisterReceiver(btStateReceiver) }
    }

    fun startConnectionLoop(address: String?, bleAuthId: String) {
        targetAddress = address
        targetAuthId = bleAuthId
        shouldMaintainConnection = !address.isNullOrBlank()
        if (!shouldMaintainConnection) {
            disconnectInternal("등록된 차량 BT 기기 없음")
            onStateChanged(LinkPhase.IDLE, "등록된 기기 없음", "-")
            return
        }
        if (connectionLoopJob?.isActive == true) {
            return
        }
        workerJob?.cancel()
        workerJob = scope.launch(Dispatchers.IO) { runQueueWorker() }
        connectionLoopJob = scope.launch(Dispatchers.IO) {
            while (isActive && shouldMaintainConnection) {
                if (!isAuthenticated) {
                    val connected = attemptConnectAndAuth()
                    if (!connected && shouldMaintainConnection) {
                        onStateChanged(
                            LinkPhase.RECONNECTING,
                            "재연결 대기 (${backoffMs / 1000}초)",
                            targetAddress ?: "-"
                        )
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
                        continue
                    }
                }
                delay(2_000L)
            }
        }
    }

    fun stopConnectionLoop() {
        shouldMaintainConnection = false
        connectionLoopJob?.cancel()
        connectionLoopJob = null
        workerJob?.cancel()
        workerJob = null
        disconnectInternal("연결 중지")
    }

    fun scheduleImmediateReconnect() {
        backoffMs = 2_000L
        if (shouldMaintainConnection && !isAuthenticated) {
            val addr = targetAddress
            val auth = targetAuthId
            connectionLoopJob?.cancel()
            connectionLoopJob = null
            startConnectionLoop(addr, auth)
        }
    }

    fun startScan(durationMs: Long = 10_000L, onFinished: () -> Unit = {}) {
        stopScan()
        val btAdapter = adapter ?: run { onFinished(); return }
        val scanner = btAdapter.bluetoothLeScanner ?: run { onFinished(); return }
        val discovered = linkedMapOf<String, ScannedBleDevice>()
        _scannedDevices.value = emptyList()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val name = dev.name ?: result.scanRecord?.deviceName ?: return
                if (!BleProtocolCodec.SCAN_DEVICE_NAMES.any { name.equals(it, ignoreCase = true) }) {
                    return
                }
                discovered[dev.address] = ScannedBleDevice(dev.address, name, result.rssi)
                _scannedDevices.value = discovered.values.sortedByDescending { it.rssi }
            }

            override fun onScanFailed(errorCode: Int) {
                logger.e(TAG, "BLE scan failed code=$errorCode")
                stopScan()
                onFinished()
            }
        }

        activeScanner = scanner
        activeScanCallback = callback
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val filters = BleProtocolCodec.SCAN_DEVICE_NAMES.map {
            ScanFilter.Builder().setDeviceName(it).build()
        }
        runCatching {
            scanner.startScan(filters, settings, callback)
            logger.i(TAG, "BLE scan started (${durationMs}ms)")
        }.onFailure {
            logger.e(TAG, "startScan error: ${it.message}")
            stopScan()
            onFinished()
            return
        }

        scope.launch {
            delay(durationMs)
            stopScan()
            onFinished()
        }
    }

    fun stopScan() {
        val cb = activeScanCallback ?: return
        runCatching { activeScanner?.stopScan(cb) }
        activeScanCallback = null
        activeScanner = null
    }

    suspend fun requestControl(controlName: String, value: String): BleCommandResult {
        if (!isAuthenticated) return BleCommandResult.TransportError(BleResultError.DISCONNECTED)
        val payload = BleProtocolCodec.encodeControlCommand(controlName, value)
        return enqueueCommand(
            priority = 0,
            payload = payload,
            expectKind = ExpectKind.CONTROL,
            timeoutMs = 8_000L
        )
    }

    suspend fun requestStatus(tabOnly: Boolean): BleCommandResult {
        if (!isAuthenticated) return BleCommandResult.TransportError(BleResultError.DISCONNECTED)
        // Return fresh cached status immediately if tabOnly and we recently polled, else query module
        val cmd = if (tabOnly) "CAR_TAB_STATUS" else "CAR_STATUS"
        return enqueueCommand(
            priority = 2,
            payload = BleProtocolCodec.encodeControlCommand(cmd, "O"),
            expectKind = ExpectKind.STATUS,
            timeoutMs = 6_000L
        )
    }

    suspend fun requestOptionChange(newOptions: CarOptions): BleCommandResult {
        if (!isAuthenticated) return BleCommandResult.TransportError(BleResultError.DISCONNECTED)
        cachedOptions = newOptions
        return enqueueCommand(
            priority = 1,
            payload = BleProtocolCodec.encodeOptionCommand(true, newOptions.toByte()),
            expectKind = ExpectKind.OPTION,
            timeoutMs = 6_000L
        )
    }

    suspend fun sendChargerCommand(enable: Boolean): Boolean {
        if (!isAuthenticated) return false
        val payload = BleProtocolCodec.buildChargerCommand(enable)
        val result = enqueueCommand(
            priority = 1,
            payload = payload,
            expectKind = ExpectKind.NONE,
            timeoutMs = 2_000L
        )
        return result !is BleCommandResult.TransportError
    }

    private suspend fun enqueueCommand(
        priority: Int,
        payload: ByteArray,
        expectKind: ExpectKind,
        timeoutMs: Long
    ): BleCommandResult {
        val deferred = CompletableDeferred<BleCommandResult>()
        val item = QueuedTx(
            id = seqGen.incrementAndGet(),
            priority = priority,
            payload = payload,
            expectKind = expectKind,
            timeoutMs = timeoutMs,
            completion = deferred
        )
        synchronized(queueLock) {
            if (txQueue.size > 12) {
                logger.w(TAG, "BLE command queue busy (${txQueue.size})")
                return BleCommandResult.TransportError(BleResultError.BUSY)
            }
            txQueue.add(item)
        }
        return deferred.await()
    }

    private suspend fun runQueueWorker() {
        while (scope.isActive && shouldMaintainConnection) {
            val next = synchronized(queueLock) { txQueue.poll() }
            if (next == null) {
                delay(40L)
                continue
            }
            if (!isAuthenticated) {
                next.completion.complete(BleCommandResult.TransportError(BleResultError.DISCONNECTED))
                continue
            }
            commandSlotMutex.withLock {
                if (next.expectKind != ExpectKind.NONE) {
                    pendingCommand = next
                }
                val wrote = writeCharacteristicSerialized(next.payload)
                if (!wrote) {
                    pendingCommand = null
                    next.completion.complete(BleCommandResult.TransportError(BleResultError.DISCONNECTED))
                    return@withLock
                }
                if (next.expectKind == ExpectKind.NONE) {
                    next.completion.complete(BleCommandResult.StatusOk(cachedStatus))
                    return@withLock
                }
                val res = withTimeoutOrNull(next.timeoutMs) { next.completion.await() }
                if (res == null) {
                    pendingCommand = null
                    logger.w(TAG, "BLE command timeout (${next.timeoutMs}ms)")
                    next.completion.complete(BleCommandResult.TransportError(BleResultError.TIMEOUT))
                }
            }
        }
    }

    private suspend fun attemptConnectAndAuth(): Boolean {
        val btAdapter = adapter ?: run {
            onStateChanged(LinkPhase.ERROR, "블루투스 어댑터 없음", targetAddress ?: "-")
            return false
        }
        if (!btAdapter.isEnabled) {
            onStateChanged(LinkPhase.ERROR, "블루투스 꺼짐", targetAddress ?: "-")
            return false
        }
        val address = targetAddress ?: return false
        val device = runCatching { btAdapter.getRemoteDevice(address) }.getOrNull() ?: return false
        val deviceLabel = device.name ?: address

        disconnectInternal("새 연결 시도")
        onStateChanged(LinkPhase.CONNECTING, "차량 모듈 GATT 연결 중", deviceLabel)
        logger.i(TAG, "Connecting GATT to $deviceLabel ($address)")

        val authResult = CompletableDeferred<Boolean>()
        authDeferred = authResult

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    logger.w(TAG, "GATT error status=$status newState=$newState")
                    failPendingCommand(BleResultError.DISCONNECTED)
                    authDeferred?.complete(false)
                    disconnectInternal("GATT 오류 ($status)")
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    logger.i(TAG, "GATT connected, discovering services...")
                    onStateChanged(LinkPhase.CONNECTING, "서비스 검색 중", deviceLabel)
                    gatt.discoverServices()
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    logger.w(TAG, "GATT disconnected")
                    failPendingCommand(BleResultError.DISCONNECTED)
                    authDeferred?.complete(false)
                    disconnectInternal("차량 BT 연결 끊김")
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    logger.e(TAG, "Service discovery failed: $status")
                    authDeferred?.complete(false)
                    return
                }
                val service = gatt.getService(BleProtocolCodec.SERVICE_UUID)
                val characteristic = service?.getCharacteristic(BleProtocolCodec.CHAR_TX_RX_UUID)
                if (characteristic == null) {
                    logger.e(TAG, "EasyCar FFE0/FFE1 characteristic not found")
                    authDeferred?.complete(false)
                    return
                }
                txChar = characteristic
                gatt.setCharacteristicNotification(characteristic, true)
                val cccd = characteristic.getDescriptor(BleProtocolCodec.CCCD_UUID)
                if (cccd == null) {
                    logger.e(TAG, "CCCD descriptor missing")
                    authDeferred?.complete(false)
                    return
                }
                scope.launch(Dispatchers.IO) {
                    val descOk = writeDescriptorSerialized(gatt, cccd)
                    if (!descOk) {
                        authDeferred?.complete(false)
                        return@launch
                    }
                    onStateChanged(LinkPhase.AUTHENTICATING, "차량 모듈 인증 중", deviceLabel)
                    val authCmd = BleProtocolCodec.buildAuthCommand(targetAuthId)
                    logger.d(TAG, "TX Auth ${authCmd.decodeToString()}")
                    val wrote = writeCharacteristicSerialized(authCmd)
                    if (!wrote) {
                        authDeferred?.complete(false)
                    }
                }
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                activeDescDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                activeWriteDeferred?.complete(status == BluetoothGatt.GATT_SUCCESS)
            }

            @Deprecated("Used on API < 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                @Suppress("DEPRECATION")
                val bytes = characteristic.value ?: return
                handleIncomingBleBytes(bytes, deviceLabel)
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                handleIncomingBleBytes(value, deviceLabel)
            }
        }

        val g = runCatching {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull()
        if (g == null) {
            onStateChanged(LinkPhase.ERROR, "connectGatt 실패", deviceLabel)
            return false
        }
        gatt = g

        val authenticated = withTimeoutOrNull(12_000L) { authResult.await() } == true
        if (!authenticated) {
            disconnectInternal("BT 인증 시간 초과 또는 실패")
            return false
        }

        backoffMs = 2_000L
        onStateChanged(LinkPhase.CONNECTED, "차량 BT 연결 및 인증 완료", deviceLabel)
        // Warm initial full status (`0x53`) once connected so temp/voltage cache is populated
        scope.launch(Dispatchers.IO) {
            delay(250L)
            requestStatus(tabOnly = false)
        }
        return true
    }

    private fun handleIncomingBleBytes(data: ByteArray, deviceLabel: String) {
        logger.d(TAG, "RX ${data.joinToString(" ") { "%02X".format(it) }}")
        val at = BleProtocolCodec.parseAtResponse(data)
        if (at != null) {
            when (at) {
                is BleProtocolCodec.AtResponse.RegReq -> logger.d(TAG, "AT REGREQ=${at.success}")
                is BleProtocolCodec.AtResponse.Auth -> {
                    logger.i(TAG, "AT AUTH=${at.success}")
                    if (at.success) {
                        isAuthenticated = true
                        authDeferred?.complete(true)
                    } else {
                        authDeferred?.complete(false)
                    }
                }
                is BleProtocolCodec.AtResponse.Pwd -> {
                    if (at.success) {
                        isAuthenticated = true
                        authDeferred?.complete(true)
                    }
                }
                is BleProtocolCodec.AtResponse.Charger -> logger.d(TAG, "AT CHARGER ACK")
                else -> Unit
            }
            return
        }

        val frame = runCatching { BleProtocolCodec.decodeRxFrame(data) }.getOrElse {
            logger.w(TAG, "Unparsed BLE RX: ${it.message}")
            return
        }

        when (frame) {
            is BleProtocolCodec.RxFrame.Event -> {
                cachedStatus = cachedStatus.mergeWith(frame.status)
                onStatusUpdated(cachedStatus)
                scope.launch(Dispatchers.IO) {
                    writeCharacteristicSerialized(frame.ackFrame)
                }
                onModuleEvent(frame)
            }
            is BleProtocolCodec.RxFrame.OptionAck -> {
                cachedOptions = frame.options
                val pending = pendingCommand
                if (pending != null && pending.expectKind == ExpectKind.OPTION) {
                    pendingCommand = null
                    pending.completion.complete(BleCommandResult.OptionOk(frame.options))
                }
            }
            is BleProtocolCodec.RxFrame.StatusAck -> {
                cachedStatus = cachedStatus.mergeWith(frame.status)
                onStatusUpdated(cachedStatus)
                val pending = pendingCommand
                if (pending != null && pending.expectKind == ExpectKind.STATUS) {
                    pendingCommand = null
                    pending.completion.complete(BleCommandResult.StatusOk(cachedStatus))
                }
            }
            is BleProtocolCodec.RxFrame.ControlAck -> {
                cachedStatus = cachedStatus.mergeWith(frame.status)
                onStatusUpdated(cachedStatus)
                val pending = pendingCommand
                if (pending != null && pending.expectKind == ExpectKind.CONTROL) {
                    pendingCommand = null
                    pending.completion.complete(
                        if (frame.ok) BleCommandResult.ControlOk(frame)
                        else BleCommandResult.ControlFailed(frame)
                    )
                }
            }
        }
        if (!isAuthenticated) {
            isAuthenticated = true
            onStateChanged(LinkPhase.CONNECTED, "차량 BT 연결됨", deviceLabel)
        }
    }

    private suspend fun writeDescriptorSerialized(
        gatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor
    ): Boolean = gattWriteMutex.withLock {
        val d = CompletableDeferred<Boolean>()
        activeDescDeferred = d
        val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        if (!initiated) {
            activeDescDeferred = null
            return@withLock false
        }
        return@withLock (withTimeoutOrNull(3_000L) { d.await() } == true).also {
            activeDescDeferred = null
        }
    }

    private suspend fun writeCharacteristicSerialized(bytes: ByteArray): Boolean =
        gattWriteMutex.withLock {
            val g = gatt ?: return@withLock false
            val ch = txChar ?: return@withLock false
            val d = CompletableDeferred<Boolean>()
            activeWriteDeferred = d
            logger.d(TAG, "TX ${bytes.joinToString(" ") { "%02X".format(it) }}")
            val initiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(
                    ch,
                    bytes,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ) == BluetoothGatt.GATT_SUCCESS
            } else {
                @Suppress("DEPRECATION")
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                @Suppress("DEPRECATION")
                ch.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(ch)
            }
            if (!initiated) {
                activeWriteDeferred = null
                return@withLock false
            }
            return@withLock (withTimeoutOrNull(3_000L) { d.await() } == true).also {
                activeWriteDeferred = null
            }
        }

    private fun failPendingCommand(err: BleResultError) {
        pendingCommand?.let {
            pendingCommand = null
            it.completion.complete(BleCommandResult.TransportError(err))
        }
    }

    private fun disconnectInternal(reason: String) {
        isAuthenticated = false
        failPendingCommand(BleResultError.DISCONNECTED)
        runCatching {
            gatt?.disconnect()
            gatt?.close()
        }
        gatt = null
        txChar = null
        onStateChanged(LinkPhase.DISCONNECTED, reason, targetAddress ?: "-")
    }

    companion object {
        private const val TAG = "BLE"
    }
}
