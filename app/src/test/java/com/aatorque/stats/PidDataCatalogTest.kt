package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executor

class PidDataCatalogTest {
    private val pid = "221c1b,-318725782"
    private class MemoryStorage(var bytes: ByteArray? = null) : PidCatalogPersistence.Storage {
        var reads = 0
        var writes = 0
        var fail = false
        override fun read(): ByteArray? { reads++; return bytes }
        override fun write(bytes: ByteArray) {
            if (fail) throw java.io.IOException("checkpoint failure")
            writes++
            this.bytes = bytes
        }
    }
    private class ManualWorker : Executor {
        val queued = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { queued.addLast(command) }
        fun runNext() { queued.removeFirst().run() }
    }

    @Test fun checkpointsAreAsyncCoalescedAndNeverDoubleCountAcrossProcesses() {
        val base = PidDataCatalog.Summary(name = "Oil Pressure", unit = "psi",
            sourceObservations = 3, intervalCount = 2, intervalTotalMs = 800.0)
        val storage = MemoryStorage(PidCatalogCodec.encode(mapOf(pid to base)))
        val worker = ManualWorker()
        var live = emptyMap<String, PidDataCatalog.Summary>()
        val persistence = PidCatalogPersistence({ live }, storage, worker)
        assertTrue(persistence.requestCheckpoint())
        assertFalse(persistence.requestCheckpoint())
        assertEquals(0, storage.reads)
        worker.runNext()
        assertEquals(1, storage.reads)
        assertEquals(0, storage.writes)
        assertEquals(base, persistence.snapshot()[pid])

        live = mapOf(pid to PidDataCatalog.Summary(sourceObservations = 2, intervalCount = 1, intervalTotalMs = 420.0))
        assertTrue(persistence.requestCheckpoint())
        assertEquals(0, storage.writes)
        worker.runNext()
        assertEquals(5L, persistence.snapshot().getValue(pid).sourceObservations)
        assertEquals(1220.0 / 3.0, persistence.snapshot().getValue(pid).meanSourceIntervalMs!!, 0.0)
        assertEquals(1, storage.writes)
        persistence.requestCheckpoint()
        worker.runNext()
        assertEquals(1, storage.writes)

        val restart = PidCatalogPersistence({ mapOf(pid to PidDataCatalog.Summary(sourceObservations = 1)) },
            storage, worker)
        restart.requestCheckpoint()
        worker.runNext()
        assertEquals(6L, PidCatalogCodec.decode(storage.bytes!!).getValue(pid).sourceObservations)
        assertEquals("psi", restart.snapshot().getValue(pid).unit)
    }

    @Test fun failedWriteRetriesWithoutLosingOrDuplicatingIncidentCounts() {
        val storage = MemoryStorage()
        val worker = ManualWorker()
        var failures = 0
        val persistence = PidCatalogPersistence({
            mapOf(pid to PidDataCatalog.Summary(invalidIncidents = 2))
        }, storage, worker) { failures++ }
        storage.fail = true
        persistence.requestCheckpoint()
        worker.runNext()
        assertEquals(1, failures)
        assertEquals(0, storage.writes)
        storage.fail = false
        persistence.requestCheckpoint()
        worker.runNext()
        assertEquals(2L, PidCatalogCodec.decode(storage.bytes!!).getValue(pid).invalidIncidents)
        assertEquals(1, storage.writes)
    }

    @Test fun malformedHistoryDoesNotOverwriteExistingFileOrBlockLiveData() {
        val original = byteArrayOf(1, 2, 3)
        val storage = MemoryStorage(original)
        val worker = ManualWorker()
        var failures = 0
        val persistence = PidCatalogPersistence({ mapOf(pid to PidDataCatalog.Summary(sourceObservations = 1)) },
            storage, worker) { failures++ }
        persistence.requestCheckpoint()
        worker.runNext()
        assertEquals(1, failures)
        assertEquals(0, storage.writes)
        assertArrayEquals(original, storage.bytes)
    }

    @Test fun actualTransportAggregatesSurviveCodecAndMerge() {
        val catalog=PidDataCatalog()
        catalog.transport(pid,true,0.4)
        catalog.transport(pid,false,0.6)
        val row=PidCatalogCodec.decode(PidCatalogCodec.encode(catalog.snapshot())).getValue(pid)
        assertEquals(2L,row.transportAttempts)
        assertEquals(1L,row.transportResponses)
        assertEquals(0.5,row.meanValueIpcMs!!,0.0001)
        assertEquals(4L,row.plus(row).transportAttempts)
    }
    @Test fun persistenceCodecPreservesExactIdsAndAggregatesOnly() {
        val values = mapOf(pid to PidDataCatalog.Summary("Oil Pressure", "psi", 4, 3, 1200.0,
            1_800_000_000_000L, 1, 2, 3), "221c1b,0" to PidDataCatalog.Summary())
        assertEquals(values, PidCatalogCodec.decode(PidCatalogCodec.encode(values)))
    }
}
