package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NativeBoundaryTest {
    @Test fun sourceHasOnlyReadAndIdentityOperations() {
        assertEquals(setOf("asBinder", "isConnectedToECU", "getPIDValuesAsDouble",
            "getPIDUpdateTime", "getPIDInformation", "listAllPIDs", "listActivePIDs",
            "getProtocolNumber", "getDataErrorCount", "getPIDReadSpeed"),
            TelemetrySource::class.java.declaredMethods.map { it.name }.toSet())
        assertTrue(TelemetrySource::class.java.isAssignableFrom(NativeSource::class.java))
    }

    @Test fun externalProviderCannotReturnThroughManifestOrCode() {
        val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
        val forbidden = listOf("org.prowl.torque", "ITorqueService", "TorqueAccess", "useTorquePro",
            "TorqueRecoveryPolicy", "TorqueRecoveryGate", "TorqueAdapterReset", "TorqueTransportCircuit",
            "RESTART_TORQUE", "REINITIALIZE_ADAPTER", "simulateEcuData", "QueenPostInstallRestart")
        val violations = main.walkTopDown().filter { it.extension in setOf("kt", "java", "aidl", "xml") }
            .filter { file -> file.useLines { lines -> lines.any { line -> forbidden.any { line.contains(it) } } } }
            .toList()
        assertTrue(violations.toString(), violations.isEmpty())
    }
}
