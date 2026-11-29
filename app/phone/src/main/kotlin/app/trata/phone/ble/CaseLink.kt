package app.trata.phone.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import app.trata.core.ble.CaseGatt
import app.trata.core.ble.CaseStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class LinkState { NO_CASE, NO_PERMISSION, BLUETOOTH_OFF, CONNECTING, READY, DISCONNECTED }

/**
 * The phone ↔ case BLE link (spec §4): connect to the stored MAC, subscribe to STATUS, read STATUS on every
 * (re)connect to resync, PING every 10 s, reconnect forever. All GATT operations are serialised (Android allows
 * one in flight). Never throws to callers.
 */
@SuppressLint("MissingPermission")
class CaseLink(
    private val context: Context,
    private val scope: CoroutineScope,
    /** STATUS value; [notify] = false for the resync read (button events in a read are not presses). */
    private val onStatus: (CaseStatus, notify: Boolean) -> Unit,
) {
    val state = MutableStateFlow(LinkState.NO_CASE)
    @Volatile var mac: String? = null
        private set

    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var status: BluetoothGattCharacteristic? = null
    private var control: BluetoothGattCharacteristic? = null
    private val ops = Mutex()
    @Volatile private var pending: CompletableDeferred<Pair<Int, ByteArray?>>? = null
    private var pingJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile private var wanted = false

    /** Packets that could not be written yet: re-sent as soon as the link is READY (latest victim + profile). */
    @Volatile var pendingVictim: ByteArray? = null
    @Volatile var pendingProfile: ByteArray? = null

    fun hasPermission(): Boolean = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun start(address: String) {
        if (wanted && mac == address && state.value in setOf(LinkState.READY, LinkState.CONNECTING)) return
        stop()
        mac = address
        wanted = true
        connect()
    }

    fun stop() {
        wanted = false
        pingJob?.cancel(); reconnectJob?.cancel()
        runCatching { gatt?.disconnect(); gatt?.close() }
        gatt = null
        state.value = if (mac == null) LinkState.NO_CASE else LinkState.DISCONNECTED
    }

    private fun connect() {
        val address = mac ?: run { state.value = LinkState.NO_CASE; return }
        if (!hasPermission()) { state.value = LinkState.NO_PERMISSION; scheduleReconnect(); return }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null || !adapter.isEnabled) { state.value = LinkState.BLUETOOTH_OFF; scheduleReconnect(); return }
        state.value = LinkState.CONNECTING
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull() ?: run { state.value = LinkState.NO_CASE; return }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun scheduleReconnect() {
        if (!wanted || reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            delay(2_000)
            if (wanted && state.value != LinkState.READY) {
                runCatching { gatt?.close() }
                gatt = null
                connect()
            }
        }
    }

    /** Wait until READY (or timeout). */
    suspend fun awaitReady(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { state.first { it == LinkState.READY } } != null

    /** Write a 16-byte packet to TX (write with response). Returns the GATT status (0 = accepted, 0x80 = rejected). */
    suspend fun writeTx(bytes: ByteArray): Int = write(tx, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)

    suspend fun control(op: Byte, vararg args: Byte): Int =
        write(control, byteArrayOf(op, *args), BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)

    private suspend fun write(ch: BluetoothGattCharacteristic?, value: ByteArray, type: Int): Int = op {
        val g = gatt ?: return@op false
        val c = ch ?: return@op false
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run { c.writeType = type; c.value = value; g.writeCharacteristic(c) }
        }
    }.first

    private suspend fun readStatus(): ByteArray? = op {
        val g = gatt ?: return@op false
        val c = status ?: return@op false
        g.readCharacteristic(c)
    }.second

    private suspend fun enableNotify(): Int = op {
        val g = gatt ?: return@op false
        val c = status ?: return@op false
        g.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(CaseGatt.CCCD) ?: return@op false
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION") run { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
        }
    }.first

    /** Run one GATT op: [start] issues it; the callback completes [pending]. 5 s timeout. */
    private suspend fun op(start: () -> Boolean): Pair<Int, ByteArray?> = ops.withLock {
        val d = CompletableDeferred<Pair<Int, ByteArray?>>()
        pending = d
        val ok = runCatching(start).getOrDefault(false)
        if (!ok) { pending = null; return@withLock -2 to null }
        val r = withTimeoutOrNull(5_000) { d.await() } ?: (-3 to null)
        pending = null
        r
    }

    private fun complete(status: Int, value: ByteArray? = null) { pending?.complete(status to value) }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                Log.i(TAG, "connected to ${g.device.address}")
                g.discoverServices()
            } else {
                Log.i(TAG, "disconnected status=$status state=$newState")
                complete(-4)
                pingJob?.cancel()
                runCatching { g.close() }
                if (gatt === g) gatt = null
                state.value = LinkState.DISCONNECTED
                scheduleReconnect()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(CaseGatt.SERVICE)
            if (status != BluetoothGatt.GATT_SUCCESS || svc == null) {
                Log.w(TAG, "Trata service not found (status=$status)")
                g.disconnect()
                return
            }
            tx = svc.getCharacteristic(CaseGatt.TX)
            this@CaseLink.status = svc.getCharacteristic(CaseGatt.STATUS)
            control = svc.getCharacteristic(CaseGatt.CONTROL)
            scope.launch { onReady() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = complete(status)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = complete(status)

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            complete(status, value)

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            complete(status, c.value)

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = changed(c, value)

        @Deprecated("API < 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) = changed(c, c.value ?: ByteArray(0))
    }

    private fun changed(c: BluetoothGattCharacteristic, value: ByteArray) {
        if (c.uuid != CaseGatt.STATUS) return
        CaseStatus.parse(value)?.let { onStatus(it, true) }
    }

    private suspend fun onReady() {
        enableNotify()
        readStatus()?.let { CaseStatus.parse(it) }?.let { onStatus(it, false) } // resync after (re)connect
        state.value = LinkState.READY
        // Flush packets that were queued while the link was down.
        pendingVictim?.let { if (writeTx(it) == 0) pendingVictim = null }
        pendingProfile?.let { if (writeTx(it) == 0) pendingProfile = null }
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive && state.value == LinkState.READY) {
                control(CaseGatt.OP_PING)
                delay(CaseGatt.PING_INTERVAL_MS)
            }
        }
    }

    companion object { private const val TAG = "Trata/BLE" }
}

/** android.bluetooth.BluetoothStatusCodes.SUCCESS without an API-33 class reference on older phones. */
private object BluetoothStatusCodes { const val SUCCESS = 0 }
