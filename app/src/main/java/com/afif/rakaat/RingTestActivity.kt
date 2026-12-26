package com.afif.rakaat

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class RingTestActivity : AppCompatActivity() {
    private var remote: BleRemote? = null
    private lateinit var status: TextView
    private lateinit var events: TextView
    private var count = 0
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.isNotEmpty() && r.values.all { it }) scan()
        else status.text = "Izin Bluetooth ditolak."
    }
    private fun permissions() = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun allowed() = permissions().all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply { text="Belum terhubung."; textSize=14f; setTextColor(-1); setPadding(0,20,0,20) }
        events = TextView(this).apply { text="SINYAL DITERIMA: 0\nBelum ada sinyal."; textSize=16f; setTextColor(-1); setPadding(0,24,0,24) }
        remote = BleRemote(this, {}, { s -> runOnUiThread { status.text=s } }, { d ->
            runOnUiThread { count++; events.text="SINYAL DITERIMA: $count\n\nTerakhir:\n$d" }
        })
        val root=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL; gravity=Gravity.CENTER_HORIZONTAL
            setPadding(28,28,28,28); setBackgroundColor(android.graphics.Color.rgb(6,34,24))
        }
        root.addView(TextView(this).apply {
            text="TES CINCIN BLE"; textSize=24f; gravity=Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(244,201,93))
        })
        root.addView(status)
        root.addView(Button(this).apply { text="Cari Cincin"; setOnClickListener { if(allowed()) scan() else permissionLauncher.launch(permissions()) } })
        root.addView(Button(this).apply { text="Putuskan"; setOnClickListener { remote?.disconnect() } })
        root.addView(Button(this).apply { text="Reset Hasil"; setOnClickListener { count=0; events.text="SINYAL DITERIMA: 0\nBelum ada sinyal." } })
        root.addView(events)
        setContentView(ScrollView(this).apply { addView(root) })
        if ((getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter?.isEnabled != true)
            status.text="Bluetooth HP belum aktif."
    }
    private fun scan() {
        val r=remote ?: return
        if(!r.isEnabled) { status.text="Nyalakan Bluetooth HP."; return }
        status.text="Memindai 10 detik…"
        r.scan(10000L) { list ->
            if(list.isEmpty()) status.text="Perangkat tidak ditemukan."
            else androidx.appcompat.app.AlertDialog.Builder(this).setTitle("Pilih cincin")
                .setItems(list.map { "${it.second}\n${it.first}" }.toTypedArray()) { _, i ->
                    count=0; events.text="SINYAL DITERIMA: 0\nTekan tombol cincin beberapa kali."
                    r.connect(list[i].first)
                }.setNegativeButton("Batal",null).show()
        }
    }
    override fun onDestroy() { remote?.disconnect(); super.onDestroy() }
}
