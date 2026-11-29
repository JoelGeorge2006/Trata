package app.trata.phone.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.util.Log
import app.trata.core.alert.AlertSender
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.SendKind
import app.trata.core.alert.SendResult
import app.trata.core.alert.TrataAlert
import app.trata.core.ble.CaseGatt
import app.trata.core.wire.WireMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Writes the phone packet (device 0, seq 0; the case stamps both) to the case's TX characteristic (spec §4).
 * Up to 3 attempts. If the case is unreachable, the packet is queued on the link and written on reconnect.
 * Packet bytes come only from packet/ via [WireMapper].
 */
class BleSender(private val link: CaseLink) : AlertSender {
    override suspend fun send(alert: TrataAlert, kind: SendKind, profile: MedicalProfile?): SendResult {
        val bytes = try {
            if (kind == SendKind.PROFILE) WireMapper.encodeProfile(profile ?: MedicalProfile()) else WireMapper.encodeAlert(alert, kind)
        } catch (e: Exception) {
            return SendResult.Failed(null, "encode: ${e.message}")
        }
        val hex = WireMapper.hex(bytes)
        var last = "not connected"
        repeat(3) { attempt ->
            if (link.awaitReady(if (attempt == 0) 3_000 else 2_000)) {
                when (val st = link.writeTx(bytes)) {
                    0 -> {
                        if (kind == SendKind.PROFILE) link.pendingProfile = null else link.pendingVictim = null
                        return SendResult.Accepted(hex, "ble")
                    }
                    CaseGatt.ATT_INVALID_PACKET -> return SendResult.Failed(hex, "case rejected the packet (ATT 0x80)")
                    else -> last = "GATT status $st"
                }
            }
            delay(300)
        }
        // Never drop it: the link writes the latest victim packet / profile as soon as it reconnects.
        if (kind == SendKind.PROFILE) link.pendingProfile = bytes else link.pendingVictim = bytes
        Log.w("Trata/BLE", "send $kind deferred: $last")
        return SendResult.Failed(hex, "case not reachable ($last); queued for reconnect")
    }
}

/** Log every send, then deliver over BLE when a case is paired. The result is the BLE result if one is paired. */
class RoutingSender(
    private val log: AlertSender,
    private val ble: () -> AlertSender?,
) : AlertSender {
    override suspend fun send(alert: TrataAlert, kind: SendKind, profile: MedicalProfile?): SendResult {
        val logged = log.send(alert, kind, profile)
        val b = ble() ?: return logged
        return b.send(alert, kind, profile)
    }
}

data class FoundCase(val name: String, val address: String, val rssi: Int)

/** Setup-time scan for cases advertising "TRATA-XXXX" or the Trata service. */
@SuppressLint("MissingPermission")
class CaseScanner(private val context: Context) {
    val found = MutableStateFlow<List<FoundCase>>(emptyList())
    val scanning = MutableStateFlow(false)
    private val cb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val name = r.scanRecord?.deviceName ?: runCatching { r.device.name }.getOrNull() ?: return
            val hasService = r.scanRecord?.serviceUuids?.any { it.uuid == CaseGatt.SERVICE } == true
            if (!name.startsWith(CaseGatt.NAME_PREFIX) && !hasService) return
            val f = FoundCase(name, r.device.address, r.rssi)
            found.value = (found.value.filter { it.address != f.address } + f).sortedByDescending { it.rssi }
        }
    }

    suspend fun scan(ms: Long = 10_000): String? {
        val scanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
            ?: return "Bluetooth is off"
        found.value = emptyList()
        scanning.value = true
        return try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
            delay(ms)
            null
        } catch (e: SecurityException) {
            "Bluetooth permission missing"
        } finally {
            runCatching { scanner.stopScan(cb) }
            scanning.value = false
        }
    }

    fun bond(address: String) {
        val d = context.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address) ?: return
        runCatching { if (d.bondState == android.bluetooth.BluetoothDevice.BOND_NONE) d.createBond() }
    }
}
