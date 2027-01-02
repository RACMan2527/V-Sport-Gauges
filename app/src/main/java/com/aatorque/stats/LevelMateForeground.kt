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
import android.os.ParcelUuid
import android.os.SystemClock
import java.util.Locale
import java.util.UUID

/** Independent, opt-in, foreground-only LevelMate BLE owner.
 * All transport operations run on its own main-loop queue; no ECU access,
 * characteristic writes, calibration or device configuration changes. */
@SuppressLint("MissingPermission")
internal object LevelMateForeground {
    private val main = Handler(Looper.getMainLooper())
    private fun uuid(short: String) = UUID.fromString("0000$short-0000-1000-8000-00805f9b34fb")
    private val SERVICE = uuid("aa10")
    private val SIDE = uuid("aa13")
    private val FRONT = uuid("aa14")
    private val TEMP = uuid("aa20")
    private val CCCD = uuid("2902")
    private val channelIds = mapOf(SIDE to LevelMateData.Channel.SIDE, FRONT to LevelMateData.Channel.FRONT,
        TEMP to LevelMateData.Channel.TEMPERATURE)
    private val owners = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
    private val data = LevelMateData()
    private var context: Context? = null
    private var scanner: BluetoothLeScanner? = null
    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var epoch = 0L
    @Volatile var connected = false
        private set
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("levelmate", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", false)
    fun permissions() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                       else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    fun permitted(ctx: Context) = permissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun status(ctx: Context): String = when {
        !enabled(ctx) -> "Off"
        !permitted(ctx) -> "Bluetooth permission required"
        connected -> "Connected"
        gatt != null -> "Connecting"
        scan != null -> "Scanning"
        else -> "Waiting for LevelMate"
    }

    fun setEnabled(ctx: Context, value: Boolean) {
        prefs(ctx).edit().putBoolean("enabled",value).apply()
        if (!value) stopAll("disabled")
        else if (owners.isNotEmpty()) startScan()
    }
    fun forget(ctx: Context) {
        prefs(ctx).edit().remove("device").apply()
        stopAll("device forgotten")
        if (owners.isNotEmpty()) startScan()
    }
    fun enter(owner: Any, ctx: Context) {
        if (!owners.add(owner) || owners.size != 1) return
        context = ctx.applicationContext
        startScan()
    }
    fun leave(owner: Any) {
        if (!owners.remove(owner) || owners.isNotEmpty()) return
        stopAll("background")
        context = null
    }
    fun resumeIfEnabled() {
        if (owners.isNotEmpty()) {
            main.removeCallbacks(retryAction)
            startScan()
        }
    }
    fun samples(now: Long) = if (connected) data.snapshot(now) else LevelMateData.EMPTY
    private fun wanted() = owners.isNotEmpty() && context?.let { enabled(it) } == true && !QueenUpdateShutdown.isPreparing()
    private fun stopScan() {
        val old = scan
        scan = null
        if (old != null) runCatching { scanner?.stopScan(old) }
        scanner = null
    }
    private fun closeLink() {
        connected = false
        AccessoryDistribution.stop(AccessoryDistribution.Source.LEVEL)
        data.clear()
        val old = gatt
        gatt = null
        if (old != null) {
            runCatching { old.disconnect() }
            runCatching { old.close() }
        }
    }
    private fun stopAll(reason: String) {
        val active = gatt != null || scan != null
        main.removeCallbacksAndMessages(null)
        epoch++
        stopScan()
        closeLink()
        if (active) DiagnosticLog.event("LEVELMATE","released reason=$reason")
    }
    private val retryAction = Runnable { startScan() }
    private fun retry() {
        main.removeCallbacks(retryAction)
        if (wanted()) main.postDelayed(retryAction,60_000L)
    }
    private fun startScan() {
        val ctx = context ?: return
        if (!wanted() || gatt != null || scan != null) return
        main.removeCallbacks(retryAction)
        if (!permitted(ctx)) { retry(); return }
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
        val candidates = linkedMapOf<String, BluetoothDevice>()
        val remembered = prefs(ctx).getString("device",null)
        val current = ++epoch
        try {
            if (adapter?.isEnabled != true) { retry(); return }
            scanner = adapter.bluetoothLeScanner
            val scannerNow = scanner ?: run { retry(); return }
            val cb = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    main.post {
                        if (scan !== this || current != epoch || !wanted()) return@post
                        runCatching {
                            val name = (result.scanRecord?.deviceName ?: result.device.name.orEmpty())
                                .lowercase(Locale.US).replace(" ","").replace("-","")
                            val service = result.scanRecord?.serviceUuids?.contains(ParcelUuid(SERVICE)) == true
                            val address = result.device.address
                            if ((service || name.contains("levelmate") || name.contains("lvlmate")) &&
                                (remembered == null || remembered == address))
                                candidates[address] = result.device
                        }
                    }
                }
                override fun onScanFailed(code: Int) {
                    main.post {
                        if (scan === this && current == epoch) {
                            DiagnosticLog.event("LEVELMATE","scan failed code=$code")
                            stopScan(); retry()
                        }
                    }
                }
            }
            scan = cb
            scannerNow.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(), cb)
            main.postDelayed({
                if (scan === cb && current == epoch) {
                    stopScan()
                    if (!wanted()) return@postDelayed
                    val device = candidates.values.singleOrNull()
                    if (device == null) {
                        if (candidates.size > 1) DiagnosticLog.event("LEVELMATE","multiple devices; no automatic selection")
                        retry()
                    } else connect(ctx,device,current)
                }
            },12_000L)
        } catch (_: RuntimeException) { stopScan(); retry() }
    }

    private fun connect(ctx: Context, device: BluetoothDevice, current: Long) {
        try {
            data.clear()
            DiagnosticLog.event("LEVELMATE","connecting")
            val cb = object : BluetoothGattCallback() {
                private val channels = mutableListOf<BluetoothGattCharacteristic>()
                private var index = 0
                private var reading = false
                private var expected: UUID? = null
                private var operation = 0L
                private var readCycleStarted = 0L
                private fun startReadCycle(link: BluetoothGatt) {
                    readCycleStarted = SystemClock.elapsedRealtime()
                    reading = true; index = 0; advance(link)
                }
                private fun active(link: BluetoothGatt) = gatt === link && current == epoch && wanted()
                private fun fail(link: BluetoothGatt, reason: String) {
                    if (gatt !== link || current != epoch) return
                    DiagnosticLog.event("LEVELMATE","disconnected reason=$reason")
                    closeLink()
                    retry()
                }
                override fun onConnectionStateChange(link: BluetoothGatt, status: Int, state: Int) {
                    main.post {
                        if (!active(link)) return@post
                        if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) fail(link,"gatt $status")
                        else if (state == BluetoothProfile.STATE_CONNECTED &&
                            !runCatching { link.discoverServices() }.getOrDefault(false)) fail(link,"discovery")
                    }
                }
                override fun onServicesDiscovered(link: BluetoothGatt, status: Int) {
                    main.post {
                        if (!active(link)) return@post
                        try {
                            val service = link.getService(SERVICE)
                            val side = service?.getCharacteristic(SIDE)
                            val front = service?.getCharacteristic(FRONT)
                            if (status != BluetoothGatt.GATT_SUCCESS || side == null || front == null) {
                                fail(link,"required AA10/AA13/AA14 missing"); return@post
                            }
                            channels.clear()
                            channels.add(side)
                            channels.add(front)
                            service?.getCharacteristic(TEMP)?.let { channels.add(it) }
                            index=0; reading=false; advance(link)
                        } catch (_: RuntimeException) { fail(link,"service exception") }
                    }
                }

                // Android GATT supports one queued operation at a time:
                // subscription descriptors first, initial/read-only snapshots next.
                private fun advance(link: BluetoothGatt) {
                    if (!active(link)) return
                    if (index >= channels.size) {
                        expected = null
                        if (!reading) {
                            connected = true
                            AccessoryDistribution.start(AccessoryDistribution.Source.LEVEL) {
                                AccessoryDistribution.Snapshot.level(samples(SystemClock.elapsedRealtime()))
                            }
                            prefs(ctx).edit().putString("device",device.address).apply()
                            DiagnosticLog.event("LEVELMATE","connected; read-only subscriptions active")
                            startReadCycle(link)
                        } else {
                            reading=false
                            main.postDelayed({
                                if (active(link) && connected && expected == null) {
                                    startReadCycle(link)
                                }
                            },(readCycleStarted + AccessoryDistribution.PERIOD_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                        }
                        return
                    }
                    val ch=channels[index]
                    val id=ch.uuid
                    try {
                        val accepted = if (reading) {
                            if (ch.properties and BluetoothGattCharacteristic.PROPERTY_READ == 0) false
                            else { expected=id; link.readCharacteristic(ch) }
                        } else {
                            val value=when {
                                ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                                else -> null
                            }
                            val desc=ch.getDescriptor(CCCD)
                            if (value == null || desc == null || !link.setCharacteristicNotification(ch,true)) false
                            else {
                                expected=id
                                if (Build.VERSION.SDK_INT >= 33) link.writeDescriptor(desc,value)==BluetoothStatusCodes.SUCCESS
                                else {
                                    @Suppress("DEPRECATION")
                                    desc.value=value
                                    @Suppress("DEPRECATION")
                                    link.writeDescriptor(desc)
                                }
                            }
                        }
                        if (!accepted) {
                            expected=null
                            if (!reading && id!=TEMP) { fail(link,"subscription $id rejected"); return }
                            index++; advance(link); return
                        }
                        val token=++operation
                        main.postDelayed({
                            if (active(link) && expected==id && token==operation) fail(link,"operation timeout $id")
                        },5_000L)
                    } catch (_: RuntimeException) { fail(link,"operation exception $id") }
                }
                override fun onDescriptorWrite(link: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                    val id=descriptor.characteristic.uuid
                    main.post {
                        if (!active(link) || reading || descriptor.uuid!=CCCD || expected!=id) return@post
                        expected=null
                        if (status != BluetoothGatt.GATT_SUCCESS && id != TEMP) { fail(link,"descriptor $status"); return@post }
                        index++; advance(link)
                    }
                }
                private fun accept(id: UUID, value: ByteArray, at: Long, origin: String) {
                    val channel = channelIds[id] ?: return
                    val accepted = data.accept(channel,value,at)
                    DiagnosticLog.event("LEVELMATE_PACKET",
                        "$origin channel=$channel elapsed=$at accepted=$accepted bytes="+value.joinToString(" ") { "%02X".format(it.toInt() and 255) })
                }
                private fun readResult(link: BluetoothGatt, id: UUID, bytes: ByteArray?, status: Int) {
                    val at=SystemClock.elapsedRealtime()
                    val value=bytes?.copyOf()
                    main.post {
                        if (!active(link) || !reading || expected!=id) return@post
                        expected=null
                        if (status==BluetoothGatt.GATT_SUCCESS && value!=null) accept(id,value,at,"READ")
                        else DiagnosticLog.event("LEVELMATE","read $id status=$status")
                        index++; advance(link)
                    }
                }
                override fun onCharacteristicRead(link: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
                    readResult(link,ch.uuid,value,status)
                @Suppress("DEPRECATION")
                override fun onCharacteristicRead(link: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
                    if (Build.VERSION.SDK_INT < 33) readResult(link,ch.uuid,ch.value,status)
                }
                private fun packet(link: BluetoothGatt, id: UUID, bytes: ByteArray?) {
                    if (id !in channelIds || bytes==null) return
                    val at=SystemClock.elapsedRealtime()
                    val value=bytes.copyOf()
                    main.post { if (active(link)) accept(id,value,at,"NOTIFY") }
                }
                override fun onCharacteristicChanged(link: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) =
                    packet(link,ch.uuid,value)
                @Suppress("DEPRECATION")
                override fun onCharacteristicChanged(link: BluetoothGatt, ch: BluetoothGattCharacteristic) {
                    if (Build.VERSION.SDK_INT < 33) packet(link,ch.uuid,ch.value)
                }
            }
            val link=device.connectGatt(ctx,false,cb,BluetoothDevice.TRANSPORT_LE)
            gatt=link
            if (link==null) { retry(); return }
            main.postDelayed({
                if (gatt===link && current==epoch && !connected) {
                    DiagnosticLog.event("LEVELMATE","connection timeout"); closeLink(); retry()
                }
            },25_000L)
        } catch (_: RuntimeException) { closeLink(); retry() }
    }
}
