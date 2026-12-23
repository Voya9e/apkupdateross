package com.apkupdateross

import android.content.Intent
import com.apkupdateross.data.ui.*
import com.apkupdateross.prefs.Prefs
import com.apkupdateross.util.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*

class InstallQueueManagerTest {
    private val executor = mock(AppInstallExecutor::class.java)
    private val installer = mock(SessionInstaller::class.java)
    private val downloader = mock(Downloader::class.java)
    private val notifier = mock(InstallResultNotifier::class.java)
    private val log = InstallLog()
    private fun queue() = InstallQueueManager(executor, installer, downloader, log,
        mock(Prefs::class.java), mock(Stringer::class.java), notifier, Dispatchers.Unconfined)
    private fun app(id: Int) = AppUpdate("App$id", "test.$id", "2", "1", 2, 1, GitHubSource, id = id)

    private suspend fun dispatch(id: Int) {
        `when`(installer.checkPermission()).thenReturn(true)
        `when`(executor.execute(id, "test.$id", Link.Empty, InstallMethod.SESSION, true))
            .thenReturn(InstallExecutionResult.Dispatched)
    }

    @Test fun saveProgressIsNotInstallationAndServiceFailureIsVisible() = runBlocking {
        val queue = queue()
        val done = CompletableDeferred<Unit>()
        val job = queue.save(app(5)) { done.await() }!!
        log.emitProgress(AppInstallProgress(5, 40, 100))
        assertTrue(queue.snapshot.value.currentRunning.isSaving)
        assertEquals(40L, queue.snapshot.value.currentRunning?.progress)
        assertTrue(queue.serviceUnavailable.value)
        queue.serviceReady()
        assertFalse(queue.serviceUnavailable.value)
        done.complete(Unit)
        job.join()
        assertFalse(queue.snapshot.value.hasActiveWork)
        verify(notifier, never()).showBackgroundSuccess(5, "App5")
    }

    @Test fun cancelledDownloadCanRetryOnlyAfterCleanup() = runBlocking {
        val queue = queue()
        val first = queue.save(app(7)) { awaitCancellation() }!!
        assertSame(first, queue.save(app(7)) { fail("duplicate") })
        queue.cancel(7)
        first.join()
        verify(downloader).clear(7)
        var ran = false
        queue.save(app(7)) { ran = true }!!.join()
        assertTrue(ran)
    }
}
