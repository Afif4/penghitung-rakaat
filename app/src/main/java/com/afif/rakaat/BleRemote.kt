package com.afif.rakaat

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.UUID

/**
 * Remote BLE generik (cincin tasbih / smartwatch): setiap notifikasi GATT dari perangkat dianggap satu "klik".
 * Karakteristik baterai dan service-changed diabaikan agar tidak terhitung sebagai klik.
 * Semua callback ke luar dikirim di main thread. Izin Bluetooth harus sudah diberikan sebelum dipanggil.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class BleRemote(
    private val context: Context,
    private val onClick: () -> Unit,
    private val onStatus: (String) -> Unit,
    private val onDebugEvent: ((String) -> Unit)? = null
) {
    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private var gatt: BluetoothGatt? = null
    private var scanCallback: ScanCallback? = null
    private var wantConnected = false
    private val pending = ArrayDeque<BluetoothGattDescriptor>()

    private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val ignored = setOf(
        UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb"), // battery level
        UUID.fromString("00002a05-0000-1000-8000-00805f9b34fb")  // service changed
    )

    val isEnabled: Boolean get() = adapter?.isEnabled == true

    fun scan(durationMs: Long, onDone: (List<Pair<String, String>>) -> Unit) {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            onDone(emptyList())
            return
        }
        val found = LinkedHashMap<String, String>()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                found[d.address] = d.name ?: result.scanRecord?.deviceName ?: "(tanpa nama)"
            }

            override fun onScanFailed(errorCode: Int) {
                onStatus("Pemindaian gagal (kode $errorCode)")
            }
        }
        scanCallback = cb
        try {
            scanner.startScan(cb)
        } catch (e: Exception) {
            onStatus("Pemindaian gagal dimulai")
            onDone(emptyList())
            return
        }
        main.postDelayed({
            stopScan()
            onDone(found.entries.map { it.key to it.value }
                .sortedByDescending { it.second.contains("qibla", ignoreCase = true) })
        }, durationMs)
    }

    private fun stopScan() {
        val cb = scanCallback ?: return
        scanCallback = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(cb)
        } catch (_: Exception) {
        }
    }

    fun connect(address: String) {
        release()
        val device = try {
            adapter?.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            null
        }
        if (device == null) {
            onStatus("Alamat perangkat tidak valid")
            return
        }
        wantConnected = true
        gatt = device.connectGatt(context, false, callback)
    }

    fun disconnect() {
        wantConnected = false
        stopScan()
        release()
    }

    private fun release() {
        try {
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        pending.clear()
    }

    private fun writeNext(g: BluetoothGatt) {
        val d = pending.removeFirstOrNull() ?: return
        g.writeDescriptor(d)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                main.post { onStatus("Perangkat terhubung, menyiapkan…") }
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                if (wantConnected) {
                    main.post { onStatus("Perangkat terputus, mencoba menyambung lagi…") }
                    main.postDelayed({ if (wantConnected && gatt === g) g.connect() }, 2000L)
                } else {
                    g.close()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            pending.clear()
            var count = 0
            val report = StringBuilder()
            for (service in g.services) {
                report.append("\\nSERVICE ${service.uuid}")
                for (c in service.characteristics) {
                    report.append("\\n  CHAR ${c.uuid} [props=${c.properties}]")
                    if (c.uuid in ignored) continue
                    val notify = c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
                    val indicate = c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
                    if (!notify && !indicate) continue
                    val desc = c.getDescriptor(cccd) ?: continue
                    g.setCharacteristicNotification(c, true)
                    desc.value = if (notify) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    pending.add(desc)
                    count++
                }
            }
            main.post {
                onStatus("Kandidat notifikasi: $count" + if (report.isEmpty()) "\\nTidak ada karakteristik GATT." else report.toString())
            }
            writeNext(g)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            writeNext(g)
        }

        // Callback kompatibilitas untuk Android 8–12.
        @Deprecated("Deprecated in Android 13")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (characteristic.uuid !in ignored) {
                val bytes = characteristic.value ?: byteArrayOf()
                val detail = "UUID ${characteristic.uuid}\\nDATA " + bytes.joinToString(" ") { "%02X".format(it) }
                main.post { onDebugEvent?.invoke(detail); onClick() }
            }
        }

        // Android 13+ menggunakan overload yang membawa snapshot nilai karakteristik.
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid !in ignored) {
                val detail = "UUID ${characteristic.uuid}\\nDATA " + value.joinToString(" ") { "%02X".format(it) }
                main.post { onDebugEvent?.invoke(detail); if (value.isNotEmpty()) onClick() }
            }
        }
    }
}
