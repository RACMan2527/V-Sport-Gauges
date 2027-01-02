package com.aatorque.stats

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.UUID

/** Independent foreground BLE transport. Never accesses the OBD adapter or
 * vehicle PID scheduler. All lifecycle/GATT operations run on the main looper. */
@SuppressLint("MissingPermission")
internal object TireLincForeground {
    private val main = Handler(Looper.getMainLooper())
    private val SERVICE = UUID.fromString("00000000-00b7-4807-beee-e0b0879cf3dd")
    private val RX = UUID.fromString("00000002-00b7-4807-beee-e0b0879cf3dd")
    private val TX = UUID.fromString("00000001-00b7-4807-beee-e0b0879cf3dd")
    private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private val owners = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    private var context: Context? = null
    private var scanner: BluetoothLeScanner? = null
    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var epoch = 0L
    private val data = TireLincData()
    @Volatile var connected = false
        private set

    fun permitted(ctx: Context): Boolean = if (Build.VERSION.SDK_INT >= 31) {
        ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun enter(owner: Any, ctx: Context) {
        if (!owners.add(owner) || owners.size != 1) return
        context = ctx.applicationContext
        startScan()
    }
    fun leave(owner: Any) {
        if (!owners.remove(owner) || owners.isNotEmpty()) return
        main.removeCallbacksAndMessages(null)
        epoch++
        stopScan()
        closeLink()
        context = null
    }
    fun samples(now: Long) = if (connected) data.snapshot(now) else emptyMap()
    private fun stopScan() {
        val old = scan
        scan = null
        if (old != null) runCatching { scanner?.stopScan(old) }
        scanner = null
    }
    private fun closeLink() {
        connected = false
        AccessoryDistribution.stop(AccessoryDistribution.Source.TIRE)
        data.clear()
        val old = gatt
        gatt = null
        if (old != null) {
            runCatching { old.disconnect() }
            runCatching { old.close() }
        }
    }
    private fun retry() {
        if (owners.isEmpty()) return
        val current = epoch
        main.postDelayed({ if (current == epoch && owners.isNotEmpty() && gatt == null && scan == null) startScan() },60_000L)
    }
    private fun startScan() {
        val ctx = context ?: return
        if (owners.isEmpty() || gatt != null || scan != null || QueenUpdateShutdown.isPreparing()) return
        if (!permitted(ctx)) { retry(); return }
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        val candidates = linkedMapOf<String, BluetoothDevice>()
        val pref = ctx.getSharedPreferences("tirelinc",Context.MODE_PRIVATE)
        val remembered = pref.getString("repeater",null)
        val current = ++epoch
        try {
            if (adapter?.isEnabled != true) { retry(); return }
            scanner = adapter.bluetoothLeScanner
            val s = scanner ?: run { retry(); return }
            val cb = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    main.post {
                        if (scan !== this || current != epoch || owners.isEmpty()) return@post
                        runCatching {
                            val name = result.scanRecord?.deviceName ?: result.device.name.orEmpty()
                            if (name.lowercase(java.util.Locale.US).replace(" ","").startsWith("tirelinc") &&
                                (remembered == null || remembered == result.device.address)) {
                                candidates[result.device.address] = result.device
                            }
                        }
                    }
                }
                override fun onScanFailed(code: Int) {
                    main.post { if (scan === this && current == epoch) { stopScan(); retry() } }
                }
            }
            scan = cb
            s.startScan(null,ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(),cb)
            main.postDelayed({
                if (scan === cb && current == epoch && owners.isNotEmpty()) {
                    stopScan()
                    // No arbitrary "strongest device" selection at a campground.
                    val device = candidates.values.singleOrNull()
                    if (device == null) retry() else connect(ctx,device,current)
                }
            },12_000L)
        } catch (_: RuntimeException) { stopScan(); retry() }
    }
    private fun connect(ctx: Context, device: BluetoothDevice, current: Long) {
        try {
            data.clear()
            DiagnosticLog.event("TIRELINC","connecting to repeater")
            val cb = object : BluetoothGattCallback() {
                private fun active(link: BluetoothGatt) = gatt === link && current == epoch && owners.isNotEmpty()
                private fun fail(link: BluetoothGatt, reason: String) {
                    if (!active(link)) return
                    DiagnosticLog.event("TIRELINC","disconnected reason=$reason")
                    closeLink(); retry()
                }
                override fun onConnectionStateChange(link: BluetoothGatt, status: Int, state: Int) {
                    main.post {
                        if (!active(link)) return@post
                        if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) fail(link,"gatt $status")
                        else if (state == BluetoothProfile.STATE_CONNECTED) {
                            if (!runCatching { link.discoverServices() }.getOrDefault(false)) fail(link,"discovery")
                        }
                    }
                }
                override fun onServicesDiscovered(link: BluetoothGatt, status: Int) {
                    main.post {
                        if (!active(link)) return@post
                        try {
                            val rx = link.getService(SERVICE)?.getCharacteristic(RX)
                            val descriptor = rx?.getDescriptor(CCCD)
                            if (status != BluetoothGatt.GATT_SUCCESS || rx == null || descriptor == null ||
                                rx.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY == 0 ||
                                !link.setCharacteristicNotification(rx,true)) { fail(link,"service"); return@post }
                            val accepted = if (Build.VERSION.SDK_INT >= 33)
                                link.writeDescriptor(descriptor,BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
                            else {
                                @Suppress("DEPRECATION")
                                descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                @Suppress("DEPRECATION")
                                link.writeDescriptor(descriptor)
                            }
                            if (!accepted) fail(link,"subscribe")
                        } catch (_: RuntimeException) { fail(link,"service exception") }
                    }
                }
                override fun onDescriptorWrite(link: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                    main.post {
                        if (!active(link) || descriptor.uuid != CCCD || descriptor.characteristic.uuid != RX) return@post
                        if (status != BluetoothGatt.GATT_SUCCESS) { fail(link,"descriptor $status"); return@post }
                        connected = true
                        AccessoryDistribution.start(AccessoryDistribution.Source.TIRE) {
                            AccessoryDistribution.Snapshot.tires(samples(SystemClock.elapsedRealtime()))
                        }
                        ctx.getSharedPreferences("tirelinc",Context.MODE_PRIVATE).edit()
                            .putString("repeater",device.address).apply()
                        DiagnosticLog.event("TIRELINC","connected; subscribed")
                        // Published read request only. No configuration writes.
                        try {
                            val tx = link.getService(SERVICE)?.getCharacteristic(TX)
                            if (tx != null && tx.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
                                if (Build.VERSION.SDK_INT >= 33)
                                    link.writeCharacteristic(tx,byteArrayOf(1),BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                                else {
                                    @Suppress("DEPRECATION")
                                    tx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                                    @Suppress("DEPRECATION")
                                    tx.value = byteArrayOf(1)
                                    @Suppress("DEPRECATION")
                                    link.writeCharacteristic(tx)
                                }
                            }
                        } catch (_: RuntimeException) { /* Passive notifications remain active. */ }
                    }
                }
                private fun packet(link: BluetoothGatt,c: BluetoothGattCharacteristic,b: ByteArray?) {
                    if (c.uuid != RX || b == null) return
                    val bytes=b.copyOf()
                    val at=SystemClock.elapsedRealtime()
                    main.post {
                        if (active(link)) {
                            data.accept(bytes,at)
                            DiagnosticLog.event("TIRELINC_PACKET","elapsed=$at " + bytes.joinToString(" ") { "%02X".format(it.toInt() and 255) })
                        }
                    }
                }
                override fun onCharacteristicChanged(link: BluetoothGatt,c: BluetoothGattCharacteristic,value: ByteArray) = packet(link,c,value)
                @Suppress("DEPRECATION")
                override fun onCharacteristicChanged(link: BluetoothGatt,c: BluetoothGattCharacteristic) {
                    if (Build.VERSION.SDK_INT < 33) packet(link,c,c.value)
                }
            }
            val link = device.connectGatt(ctx,false,cb,BluetoothDevice.TRANSPORT_LE)
            gatt = link
            if (link == null) { retry(); return }
            main.postDelayed({
                if (gatt === link && current == epoch && !connected) {
                    DiagnosticLog.event("TIRELINC","connection timeout")
                    closeLink(); retry()
                }
            },25_000L)
        } catch (_: RuntimeException) { closeLink(); retry() }
    }
}
