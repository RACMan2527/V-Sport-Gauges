package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import org.prowl.torque.remote.ITorqueService
import java.io.File
import java.lang.reflect.Proxy

class TorquePidSourceTest {
    private val ids = arrayOf("0c,0", "221c1b,-318725782")
    private val values = doubleArrayOf(700.0, 40.0)
    private val timestamps = longArrayOf(1000L, 1250L)
    private val metadata = arrayOf("RPM", "Oil Pressure")
    private val calls = mutableListOf<String>()

    private fun proxy(handler: (String, Array<out Any?>) -> Any?): ITorqueService =
        Proxy.newProxyInstance(ITorqueService::class.java.classLoader,
            arrayOf(ITorqueService::class.java)) { _, method, args ->
            val arguments = args ?: emptyArray()
            calls.add(method.name)
            handler(method.name, arguments)
        } as ITorqueService

    @Test fun readsForwardExactIdsAndPreserveResponseIdentity() {
        val api = proxy { name, args ->
            assertSame(ids, args.single())
            when (name) {
                "getPIDValuesAsDouble" -> values
                "getPIDUpdateTime" -> timestamps
                "getPIDInformation" -> metadata
                else -> error("Unexpected call: $name")
            }
        }
        assertSame(values, TorquePidSource.readValues(api, ids))
        assertSame(timestamps, TorquePidSource.readUpdateTimes(api, ids))
        assertSame(metadata, TorquePidSource.readMetadata(api, ids))
        assertEquals(listOf("getPIDValuesAsDouble", "getPIDUpdateTime", "getPIDInformation"), calls)
    }

    @Test fun inventoryAndAdapterMetricsAreReadOnlyPassThroughs() {
        val active = arrayOf("0c,0")
        val api = proxy { name, args ->
            assertTrue(args.isEmpty())
            when (name) {
                "listAllPIDs" -> ids
                "listActivePIDs" -> active
                "getPIDReadSpeed" -> 35.0
                "getDataErrorCount" -> 2
                "getProtocolNumber" -> 6
                else -> error("Unexpected call: $name")
            }
        }
        assertSame(ids, TorquePidSource.availablePidIds(api))
        assertSame(active, TorquePidSource.activePidIds(api))
        assertEquals(35.0, TorquePidSource.adapterReadRate(api), 0.0)
        assertEquals(2, TorquePidSource.adapterErrorCount(api))
        assertEquals(6, TorquePidSource.protocolNumber(api))
        assertEquals(5, calls.size)
    }

    @Test fun refreshPreservesLegacyIdAndExplicitRefreshFlag() {
        val api = proxy { name, args ->
            assertEquals("getValueForPid", name)
            assertEquals(0x010cL, args[0])
            assertEquals(true, args[1])
            700f
        }
        assertEquals(700f, TorquePidSource.requestStandardPidRefresh(api, 0x010cL), 0f)
        assertEquals(listOf("getValueForPid"), calls)
    }

    @Test fun ignitionProbeForwardsOnlyTheFixedReadRequest() {
        val raw = arrayOf("7E8 04 62 20 7E 00")
        val api = proxy { name, args ->
            assertEquals("sendCommandGetResponse", name)
            assertEquals(listOf("7E0", "22207E"), args.toList())
            raw
        }
        assertSame(raw, TorquePidSource.readIgnitionPowerMode(api))
        assertEquals(listOf("sendCommandGetResponse"), calls)
    }

    @Test fun failuresPropagateWithoutRetry() {
        val failure = IllegalStateException("source unavailable")
        val api = proxy { _, _ -> throw failure }
        try {
            TorquePidSource.readValues(api, ids)
            fail("Expected original failure")
        } catch (e: IllegalStateException) {
            assertSame(failure, e)
        }
        assertEquals(listOf("getPIDValuesAsDouble"), calls)
    }

    @Test fun productionPidApiCallsStayInsideTorquePidSource() {
        val source = listOf(File("src/main/java"), File("app/src/main/java"))
            .firstOrNull { it.isDirectory } ?: error("Production source directory missing")
        val forbidden = Regex("""\.\s*(getPIDValuesAsDouble|getPIDValues|getPIDUpdateTime|getUpdateTimeForPID|getValueForPid|getValueForPids|listAllPIDs|listActivePIDs|listECUSupportedPIDs|listAllPIDsIncludingDetectedPIDs|getListOfActivePids|getListOfECUSupportedPids|getListOfAllPids|getPIDInformation|getPIDRawResponse|getDataErrorCount|getPIDReadSpeed|getProtocolNumber|getProtocolName|getDescriptionForPid|getShortNameForPid|getUnitForPid|getMinValueForPid|getMaxValueForPid|getScaleForPid|getConfiguredSpeed|sendCommandGetResponse)\s*\(""")
        val allowed = setOf("com/aatorque/stats/TorquePidSource.kt", "org/prowl/torque/remote/ITorqueService.java")
        val violations = source.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
            .filter { it.relativeTo(source).invariantSeparatorsPath !in allowed }
            .flatMap { file -> file.readLines().asSequence().mapIndexedNotNull { i, line ->
                if (forbidden.containsMatchIn(line)) "${file.relativeTo(source)}:${i + 1}" else null
            } }.toList()
        assertTrue("Direct PID API calls outside TorquePidSource: $violations", violations.isEmpty())
    }
}
