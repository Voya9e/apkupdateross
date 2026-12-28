package com.apkupdateross

import android.content.Intent
import com.apkupdateross.data.ui.*
import com.apkupdateross.prefs.Prefs
import com.apkupdateross.viewmodel.clearConsumedAction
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
    private val journal = mock(InstallJournal::class.java)
    private val log = InstallLog()
    private fun queue() = InstallQueueManager(executor, installer, downloader, log,
        mock(Prefs::class.java), mock(Stringer::class.java), notifier, journal, Dispatchers.Unconfined)
    private fun app(id: Int) = AppUpdate("App$id", "test.$id", "2", "1", 2, 1, GitHubSource, id = id)

    private suspend fun dispatch(id: Int) {
        `when`(installer.checkPermission()).thenReturn(true)
        `when`(executor.execute(id, "test.$id", Link.Empty, InstallMethod.SESSION, true))
            .thenReturn(InstallExecutionResult.Dispatched)
    }

    @Test fun bulkWaitsForFinalStatusAndRejectsDuplicateTaps() = runBlocking {
        dispatch(1)
        dispatch(2)
        val queue = queue()
        val job = queue.enqueueAll(listOf(app(1), app(2), app(2)), InstallMethod.SESSION)!!
        queue.enqueue(app(1), InstallMethod.SESSION)
        assertTrue(queue.snapshot.value.isBulkRunning)
        assertEquals(1, queue.snapshot.value.queuedCount)
        verify(executor, times(1)).execute(1, "test.1", Link.Empty, InstallMethod.SESSION, true)
        verify(executor, never()).execute(2, "test.2", Link.Empty, InstallMethod.SESSION, true)
        log.emitStatus(AppInstallStatus(true, 1))
        assertEquals(2, queue.snapshot.value.currentRunning?.update?.id)
        assertFalse(job.isCompleted)
        log.emitStatus(AppInstallStatus(true, 2))
        withTimeout(2000) { job.join() }
        assertFalse(queue.snapshot.value.hasActiveWork)
    }

    @Test fun pendingConfirmationSurvivesSuppressedNotification() = runBlocking {
        dispatch(1)
        val queue = queue()
        queue.enqueue(app(1), InstallMethod.SESSION)
        val intent = mock(Intent::class.java)
        queue.onPendingUserAction(1, intent)
        verify(notifier).showPendingConfirmation(1, "App1", intent)
        assertSame(intent, queue.prompts.value[1])
        assertTrue(queue.snapshot.value.activeTasks[1] is InstallTaskState.PendingUserAction)
        log.emitStatus(AppInstallStatus(false, 1, false, InstallFailureReason.CANCELLED))
        assertTrue(queue.prompts.value.isEmpty())
        assertFalse(queue.snapshot.value.hasActiveWork)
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

    @Test fun coldResultMatchesJournalAndDoesNotReinstall() {
        val entry = InstallJournal.Entry(8, InstallMethod.SESSION, app(8).toCachedEntry())
        `when`(journal.interrupted()).thenReturn(listOf(entry))
        `when`(journal.restore(entry)).thenReturn(app(8))
        val queue = queue()
        log.emitStatus(AppInstallStatus(true, 8))
        assertTrue(queue.interrupted.value.isEmpty())
        verify(journal).forget(8)
        verify(notifier).showBackgroundSuccess(8, "App8")
        verifyNoInteractions(executor)
    }

    @Test fun retrySkipsAlreadyInstalledVersion() {
        val entry = InstallJournal.Entry(9, InstallMethod.ROOT, app(9).toCachedEntry())
        `when`(journal.interrupted()).thenReturn(listOf(entry))
        `when`(journal.restore(entry)).thenReturn(app(9))
        `when`(journal.installed(entry)).thenReturn(true)
        val queue = queue()
        queue.recover(entry, true)
        assertTrue(queue.interrupted.value.isEmpty())
        verifyNoInteractions(executor)
    }

    @Test fun shizukuLostAfterEnqueueReportsFailureAndReleasesGate() = runBlocking {
        `when`(installer.isShizukuAvailable()).thenReturn(true)
        `when`(executor.execute(4, "test.4", Link.Empty, InstallMethod.SHIZUKU, true))
            .thenReturn(InstallExecutionResult.Unavailable("Shizuku stopped"))
        val queue = queue()
        queue.enqueue(app(4), InstallMethod.SHIZUKU)!!.join()
        verify(notifier).showBackgroundFailure(4, "App4", "Shizuku stopped")
        assertFalse(queue.snapshot.value.hasActiveWork)
        assertEquals(true, queue.tryWorkerTransfer { true })
    }

    @Test fun cancellingBulkDoesNotDispatchQueuedTasks() = runBlocking {
        dispatch(1)
        dispatch(2)
        val queue = queue()
        val job = queue.enqueueAll(listOf(app(1), app(2)), InstallMethod.SESSION)!!
        queue.cancelAll()
        withTimeout(2000) { job.join() }
        assertFalse(queue.snapshot.value.hasActiveWork)
        verify(executor, never()).execute(2, "test.2", Link.Empty, InstallMethod.SESSION, true)
        verify(journal).forget(2)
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

    @Test fun bothIntentPathsClearActionDataAndSharedText() {
        val intent = mock(Intent::class.java)
        intent.clearConsumedAction()
        verify(intent).setAction(null)
        verify(intent).setData(null)
        verify(intent).removeExtra(Intent.EXTRA_TEXT)
    }

    @Test fun waitingManualTaskCannotCancelWorkerDownload() = runBlocking {
        val queue = queue()
        val finish = CompletableDeferred<Unit>()
        val worker = launch(start = CoroutineStart.UNDISPATCHED) {
            queue.tryWorkerTransfer { finish.await() }
        }
        val job = queue.save(app(11)) { fail("worker still holds gate") }!!
        queue.cancel(11)
        job.join()
        verifyNoInteractions(downloader)
        finish.complete(Unit)
        worker.join()
        assertFalse(queue.snapshot.value.hasActiveWork)
    }

    @Test fun manualDownloadRunsWhileSessionAwaitsConfirmation() = runBlocking {
        dispatch(1)
        val queue = queue()
        val installJob = queue.enqueue(app(1), InstallMethod.SESSION)!!
        queue.onPendingUserAction(1, mock(Intent::class.java))
        assertTrue(queue.snapshot.value.activeTasks[1] is InstallTaskState.PendingUserAction)
        var saved = false
        queue.save(app(2)) { saved = true }!!.join()
        assertTrue(saved)
        assertNull(queue.tryWorkerTransfer { true })
        log.emitStatus(AppInstallStatus(true, 1))
        installJob.join()
        assertFalse(queue.snapshot.value.hasActiveWork)
    }

    @Test fun cancellingDispatchedTaskBeforePendingActionDoesNotCancelDownloader() = runBlocking {
        dispatch(1)
        val queue = queue()
        val installJob = queue.enqueue(app(1), InstallMethod.SESSION)!!
        assertTrue(queue.snapshot.value.activeTasks[1] is InstallTaskState.Running)
        queue.cancel(1)
        installJob.join()
        verify(downloader, never()).cancel(1)
        verify(downloader).clear(1)
        assertFalse(queue.snapshot.value.hasActiveWork)
    }

    @Test fun currentRunningPrefersActiveDownloadOverDispatchedInstall() = runBlocking {
        dispatch(1)
        val queue = queue()
        val installJob = queue.enqueue(app(1), InstallMethod.SESSION)!!
        val gate = CompletableDeferred<Unit>()
        val saveJob = queue.save(app(2)) { gate.await() }!!
        assertEquals(2, queue.snapshot.value.currentRunning?.update?.id)
        gate.complete(Unit)
        saveJob.join()
        assertEquals(1, queue.snapshot.value.currentRunning?.update?.id)
        log.emitStatus(AppInstallStatus(true, 1))
        installJob.join()
        assertFalse(queue.snapshot.value.hasActiveWork)
    }
}
