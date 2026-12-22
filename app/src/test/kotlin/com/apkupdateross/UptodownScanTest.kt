package com.apkupdateross

import com.apkupdateross.repository.UptodownScan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class UptodownScanTest {
    @Test
    fun limitsConcurrencyAndEmitsOnlyNewMatches() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val batches = withTimeout(5_000L) {
            UptodownScan<Int>().batches((1..13).toList()) { app ->
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                if (count == 3) gate.complete(Unit)
                gate.await()
                active.decrementAndGet()
                app.takeUnless { it == 7 }
            }.toList()
        }
        assertEquals(3, peak.get())
        assertEquals(listOf(5, 5, 2), batches.map { it.size })
        assertEquals((1..13).filterNot { it == 7 }, batches.flatten().sorted())
    }

    @Test
    fun flushesSmallBatchWhileAnotherCheckIsStillRunning() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val results = mutableListOf<List<Int>>()
        withTimeout(5_000L) {
            UptodownScan<Int>().batches(listOf(1, 2)) {
                if (it == 2) slow.await()
                it
            }.collect {
                results.add(it)
                slow.complete(Unit)
            }
        }
        assertEquals(listOf(listOf(1), listOf(2)), results)
    }

    @Test
    fun timeoutRecoversPartialBatchWithoutRepeatingDeliveredUpdates() = runBlocking {
        val scan = UptodownScan<Int>()
        val received = mutableListOf<Int>()
        val finished = withTimeoutOrNull(500L) {
            scan.batches((1..9).toList()) {
                if (it > 6) awaitCancellation()
                it
            }.collect { received.addAll(it) }
            true
        }
        assertNull(finished)
        assertEquals(5, received.size)
        received.addAll(scan.missingFrom(received))
        assertEquals((1..6).toList(), received.sorted())
        assertTrue(scan.missingFrom(received).isEmpty())
    }

    @Test
    fun emptyScanAndNoMatchesEmitNothing() = runBlocking {
        assertTrue(UptodownScan<Int>().batches(emptyList<Int>()) { it }.toList().isEmpty())
        assertTrue(UptodownScan<Int>().batches(listOf(1, 2)) { null }.toList().isEmpty())
    }
}
