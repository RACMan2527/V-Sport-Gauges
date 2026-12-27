package com.aatorque.stats

import android.app.Application
import android.os.Binder
import android.os.Parcel
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],manifest=Config.NONE,application=Application::class)
class TorqueAccessTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @After fun reset() {
        TorqueAccess.select(false)
        NativeFeed.active = false
    }

    @Test fun nativeBlocksStartupBroadcastsBindsAndRetainedClients() {
        app.getSharedPreferences("runtime_settings",0).edit().clear()
            .putString("obdSource","torque").commit()
        TorqueAccess.initialize(app)
        assertTrue(NativeFeed.active)
        var calls = 0
        val remote = object : Binder() {
            override fun onTransact(code: Int,data: Parcel,reply: Parcel?,flags: Int): Boolean {
                calls++
                assertFalse(TorqueAccess.drained())
                requireNotNull(reply).writeNoException()
                reply.writeInt(1)
                return true
            }
        }
        assertNull(TorqueAccess.client(remote))
        assertFalse(TorqueAccess.bind { calls++; true })
        TorqueAccess.send { calls++ }
        assertEquals(0,calls)
        TorqueAccess.persist(app,true)
        TorqueAccess.initialize(app)
        val old = requireNotNull(TorqueAccess.client(remote))
        assertTrue(old.isConnectedToECU)
        TorqueAccess.revoke(app)
        assertTrue(TorqueAccess.drained())
        TorqueAccess.persist(app,false)
        TorqueAccess.initialize(app)
        assertTrue(NativeFeed.active)
        assertTrue(runCatching { old.isConnectedToECU }.isFailure)
        TorqueAccess.persist(app,true)
        assertTrue(runCatching { old.isConnectedToECU }.isFailure)
        assertEquals(1,calls)
        assertTrue(requireNotNull(TorqueAccess.client(remote)).isConnectedToECU)
        assertEquals(2,calls)
    }
}
