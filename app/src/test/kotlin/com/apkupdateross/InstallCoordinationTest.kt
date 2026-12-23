package com.apkupdateross

import com.apkupdateross.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test

class InstallCoordinationTest {
    @Test fun waiterAlreadyBlockedIsReleasedWithoutThirdAcquire() = runBlocking {
        val expired = CompletableDeferred<Int>()
        val lock = InstallSessionLock(150, expired = { expired.complete(it) })
        lock.acquire(1)
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { lock.acquire(2) }
        assertFalse(waiter.isCompleted)
        withTimeout(3000) { waiter.await() }
        assertEquals(1, expired.await())
        assertFalse(lock.release(1))
        assertTrue(lock.release(2))
    }

    @Test fun timeoutWithoutAnyWaiterClearsOwner() = runBlocking {
        val expired = CompletableDeferred<Int>()
        val lock = InstallSessionLock(40, expired = { expired.complete(it) })
        lock.acquire(-12)
        assertEquals(-12, withTimeout(3000) { expired.await() })
        assertEquals(Long.MIN_VALUE, lock.currentOwner())
    }

    @Test fun cancellingWaiterDoesNotReleaseOwner() = runBlocking {
        val lock = InstallSessionLock()
        lock.acquire(42)
        launch(start = CoroutineStart.UNDISPATCHED) { lock.acquire(43) }.cancelAndJoin()
        assertTrue(lock.release(42))
        assertFalse(lock.release(43))
    }

    @Test fun workerFirstManualWaitsUntilCleanup() = runBlocking {
        val gate = TransferGate()
        val done = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val worker = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.tryRun { done.await(); order.add("cleanup") }
        }
        val manual = launch(start = CoroutineStart.UNDISPATCHED) { gate.run { order.add("manual") } }
        assertTrue(order.isEmpty())
        done.complete(Unit)
        joinAll(worker, manual)
        assertEquals(listOf("cleanup", "manual"), order)
    }

    @Test fun manualFirstWorkerDefersUntilTerminalResult() = runBlocking {
        val gate = TransferGate()
        val terminal = CompletableDeferred<Unit>()
        val task = launch(start = CoroutineStart.UNDISPATCHED) { gate.run { terminal.await() } }
        assertNull(gate.tryRun { "unexpected" })
        terminal.complete(Unit)
        task.join()
        assertEquals("ok", gate.tryRun { "ok" })
    }

    @Test fun cancelledTransferReleasesGate() = runBlocking {
        val gate = TransferGate()
        launch(start = CoroutineStart.UNDISPATCHED) { gate.run { awaitCancellation() } }.cancelAndJoin()
        assertEquals(1, gate.tryRun { 1 })
    }

    @Test fun refreshRequiresArmingAndStillBeingPastThreshold() {
        assertTrue(shouldRefreshOnRelease(true, false, true, true))
        assertFalse(shouldRefreshOnRelease(true, false, false, true))
        assertFalse(shouldRefreshOnRelease(true, false, true, false))
        assertFalse(shouldRefreshOnRelease(false, false, true, true))
        assertFalse(shouldRefreshOnRelease(true, true, true, true))
    }

    @Test fun quietProducerDoesNotStrandLastUpdate() = runBlocking {
        val values = withTimeout(3000) {
            flow { emit(1); delay(5); emit(2); awaitCancellation() }
                .batchLatest(50).take(2).toList()
        }
        assertEquals(listOf(1, 2), values)
    }
}
