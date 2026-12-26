// Adapted from zakwakian/obd2-reader (MIT). See assets/licenses/obd2-reader.txt.
package com.aatorque.stats.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID

/**
 * Bluetooth Classic (SPP / RFCOMM) link to an ELM327 adapter.
 * Permission checks are done by the caller before this class is used.
 */
@SuppressLint("MissingPermission")
class BluetoothTransport(
    private val device: BluetoothDevice,
    private val adapter: BluetoothAdapter?,
) : StreamTransport() {

    @Volatile
    private var socket: BluetoothSocket? = null

    override val name: String = try {
        device.name ?: device.address
    } catch (e: SecurityException) {
        device.address
    }

    override fun open() {
        // The socket is stored before connecting so close() (Disconnect) can abort a slow connect.
        val s = try {
            device.createRfcommSocketToServiceRecord(SPP_UUID).also { socket = it; if (closed) throw IOException("Cancelled"); it.connect() }
        } catch (first: IOException) {
            // Close the failed socket first: some Bluetooth stacks refuse a second link while it's open.
            closeQuietly(socket)
            throw first
        }
        if (closed) { closeQuietly(s); throw IOException("Disconnected") }
        socket = s
        input = s.inputStream
        output = s.outputStream
    }

    @Volatile
    private var closed = false

    private fun closeQuietly(s: BluetoothSocket?) {
        try {
            s?.close()
        } catch (ignored: IOException) {
        }
    }

    override fun close() {
        closed = true
        val s = socket
        socket = null
        input = null
        output = null
        try {
            s?.close()
        } catch (ignored: IOException) {
        }
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
