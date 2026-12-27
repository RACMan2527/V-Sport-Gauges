package com.aatorque.stats

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.os.DeadObjectException
import org.prowl.torque.remote.ITorqueService

/** Fail closed before Application.onCreate. A client cannot outlive its provider selection. */
internal object TorqueAccess {
    @Volatile private var lease: Any? = null
    val allowed get() = lease != null
    private fun prefs(c: Context) = c.getSharedPreferences("runtime_settings",0)

    fun initialize(c: Context) {
        // The previous trial setting was written by test controls, not an opt-in to legacy IPC.
        select(prefs(c).getBoolean("useTorquePro",false))
    }

    @Synchronized fun select(torque: Boolean) {
        lease = if (torque) Any() else null
        NativeFeed.frame = null
        NativeFeed.ignition = null
        NativeFeed.active = !torque
    }

    fun persist(c: Context, torque: Boolean) {
        select(torque)
        prefs(c).edit().putBoolean("useTorquePro",torque)
            .putString("obdSource",if (torque) "torque" else "native").apply()
    }

    @Synchronized fun bind(action: () -> Boolean): Boolean = allowed && action()
    @Synchronized fun send(action: () -> Unit) { if (allowed) action() }

    private var calls = 0
    @Synchronized fun revoke(c: Context) {
        lease = null
        prefs(c).edit().putBoolean("useTorquePro",false).apply()
    }
    @Synchronized fun drained() = calls == 0
    @Synchronized private fun enter(owner: Any): Boolean {
        if (owner !== lease) return false
        calls++
        return true
    }
    @Synchronized private fun leave() { calls-- }

    fun client(remote: IBinder): ITorqueService? {
        val owner = lease ?: return null
        val guarded = object : IBinder by remote {
            override fun queryLocalInterface(descriptor: String) = null
            override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (!enter(owner)) throw DeadObjectException()
                return try { remote.transact(code,data,reply,flags) } finally { leave() }
            }
        }
        return ITorqueService.Stub.asInterface(guarded)
    }
}
