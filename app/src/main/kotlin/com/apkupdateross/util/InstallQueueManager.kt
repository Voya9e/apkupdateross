package com.apkupdateross.util

import android.content.Context
import android.content.Intent
import android.util.Log
import com.apkupdateross.R
import com.apkupdateross.data.snack.ActionSnack
import com.apkupdateross.data.snack.TextSnack
import com.apkupdateross.data.ui.AppInstallProgress
import com.apkupdateross.data.ui.AppInstallStatus
import com.apkupdateross.data.ui.AppUpdate
import com.apkupdateross.data.ui.HistoryEventType
import com.apkupdateross.data.ui.InstallFailureReason
import com.apkupdateross.data.ui.InstallHistoryEntry
import com.apkupdateross.data.ui.classifyInstallFailure
import com.apkupdateross.prefs.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

sealed interface InstallTaskState {
	val update: AppUpdate

	data class Queued(override val update: AppUpdate, val downloadOnly: Boolean = false) : InstallTaskState

	data class Running(
		override val update: AppUpdate,
		val progress: Long = 0L,
		val total: Long = 0L,
		val downloadOnly: Boolean = false,
		val awaitingResult: Boolean = false
	) : InstallTaskState

	data class PendingUserAction(
		override val update: AppUpdate,
		val confirmationIntent: Intent
	) : InstallTaskState
}

internal val InstallTaskState?.isSaving: Boolean
	get() = when (this) {
		is InstallTaskState.Queued -> downloadOnly
		is InstallTaskState.Running -> downloadOnly
		else -> false
	}

data class InstallQueueSnapshot(
	val activeTasks: Map<Int, InstallTaskState> = emptyMap(),
	val isBulkRunning: Boolean = false
) {
	val hasActiveWork: Boolean
		get() = activeTasks.isNotEmpty() || isBulkRunning

	val activeIds: Set<Int>
		get() = activeTasks.keys

	val currentRunning: InstallTaskState.Running?
		get() = activeTasks.values
			.filterIsInstance<InstallTaskState.Running>()
			.let { running -> running.firstOrNull { !it.awaitingResult } ?: running.firstOrNull() }

	val queuedCount: Int
		get() = activeTasks.values.count { it is InstallTaskState.Queued }
}

sealed interface InstallTerminalEvent {
	val id: Int
	val update: AppUpdate?

	data class Succeeded(override val id: Int, override val update: AppUpdate?) : InstallTerminalEvent

	data class Failed(
		override val id: Int,
		override val update: AppUpdate?,
		val reason: InstallFailureReason,
		val details: String
	) : InstallTerminalEvent

	data class Cancelled(override val id: Int, override val update: AppUpdate?) : InstallTerminalEvent
}

interface InstallResultNotifier {
	fun isInForeground(): Boolean
	fun showForegroundMessage(message: String, actionLabel: String? = null, action: (() -> Unit)? = null)
	fun showPendingConfirmation(id: Int, appName: String, confirmationIntent: Intent)
	fun cancelPendingConfirmation(id: Int)
	fun showBackgroundSuccess(id: Int, appName: String)
	fun showBackgroundFailure(id: Int, appName: String, reasonDetail: String)
	fun launchConfirmationActivity(confirmationIntent: Intent)
	fun startForegroundService(): Boolean
}

class DefaultInstallResultNotifier(
	private val context: Context,
	private val foregroundMonitor: AppForegroundMonitor,
	private val snackBar: SnackBar,
	private val notification: UpdatesNotification,
	private val serviceStarter: () -> Boolean
) : InstallResultNotifier {

	override fun isInForeground(): Boolean = foregroundMonitor.current()

	override fun showForegroundMessage(message: String, actionLabel: String?, action: (() -> Unit)?) {
		val snack = if (actionLabel != null && action != null) {
			ActionSnack(message = message, actionLabel = actionLabel, action = action)
		} else {
			TextSnack(message)
		}
		snackBar.snackBar(message = snack)
	}

	override fun showPendingConfirmation(id: Int, appName: String, confirmationIntent: Intent) {
		notification.showPendingInstallConfirmationNotification(id, appName, confirmationIntent)
	}

	override fun cancelPendingConfirmation(id: Int) {
		notification.cancelPendingInstallConfirmationNotification(id)
	}

	override fun showBackgroundSuccess(id: Int, appName: String) {
		notification.showBackgroundInstallSuccessNotification(id, appName)
	}

	override fun showBackgroundFailure(id: Int, appName: String, reasonDetail: String) {
		notification.showBackgroundInstallFailureNotification(id, appName, reasonDetail)
	}

	override fun launchConfirmationActivity(confirmationIntent: Intent) {
		runCatching {
			confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
			context.startActivity(confirmationIntent)
		}.onFailure { error ->
			Log.w(TAG, "Failed to launch install confirmation activity directly", error)
		}
	}

	override fun startForegroundService(): Boolean {
		return serviceStarter()
	}

	private companion object {
		const val TAG = "InstallResultNotifier"
	}
}

/**
 * Application-scoped installation coordinator that decouples downloads and installs from
 * ViewModel lifecycles, keeps background work alive via a foreground service, and routes
 * confirmation prompts and terminal feedback based on foreground/background state.
 */
class InstallQueueManager(
	private val installExecutor: AppInstallExecutor,
	private val installer: SessionInstaller,
	private val downloader: Downloader,
	private val installLog: InstallLog,
	private val prefs: Prefs,
	private val stringer: Stringer,
	private val notifier: InstallResultNotifier,
	private val journal: InstallJournal,
	dispatcher: CoroutineDispatcher = Dispatchers.IO
) {

	private val scope = CoroutineScope(SupervisorJob() + dispatcher)
	private val activeJobs = ConcurrentHashMap<Int, Job>()
	private val signatureConflictActions = ConcurrentHashMap<Int, () -> Unit>()
	@Volatile private var bulkJob: Job? = null

	private val _snapshot = MutableStateFlow(InstallQueueSnapshot())
	val snapshot: StateFlow<InstallQueueSnapshot> = _snapshot.asStateFlow()

	private val _terminalEvents = MutableSharedFlow<InstallTerminalEvent>(extraBufferCapacity = 32)
	val terminalEvents: SharedFlow<InstallTerminalEvent> = _terminalEvents.asSharedFlow()

	private val transfers = TransferGate()
	private val inTransfer = ConcurrentHashMap.newKeySet<Int>()
	private val awaiting = ConcurrentHashMap<Int, CompletableDeferred<AppInstallStatus>>()
	private val _interrupted = MutableStateFlow(journal.interrupted())
	val interrupted = _interrupted.asStateFlow()
	private val _prompts = MutableStateFlow<Map<Int, Intent>>(emptyMap())
	val prompts = _prompts.asStateFlow()
	private val _serviceUnavailable = MutableStateFlow(false)
	val serviceUnavailable = _serviceUnavailable.asStateFlow()

	init {
		installLog.progress().onEach(::onProgress).launchIn(scope)
		ensureStarted()
	}

	fun ensureStarted() {
		// Registration must be synchronous, including receiver-only cold starts.
		installLog.onTerminal = ::onSessionStatus
	}

	fun serviceFailed() { _serviceUnavailable.value = true }
	fun serviceReady() { _serviceUnavailable.value = false }

	suspend fun <T : Any> tryWorkerTransfer(block: suspend () -> T): T? =
		transfers.tryRun { if (snapshot.value.hasActiveWork) null else block() }

	private fun ready(method: InstallMethod): Boolean = when (method) {
		InstallMethod.SESSION -> installer.checkPermission()
		InstallMethod.ROOT -> true
		InstallMethod.SHIZUKU -> installer.isShizukuAvailable().also {
			if (!it) notifier.showForegroundMessage(stringer.get(R.string.shizuku_not_running))
		}
	}

	private fun busy(id: Int) = activeJobs.containsKey(id) || id in snapshot.value.activeIds ||
		interrupted.value.any { it.id == id } || id in prompts.value

	@Synchronized fun enqueue(
		update: AppUpdate,
		method: InstallMethod = InstallMethod.fromMode(prefs.installMode.get()),
		onSignatureConflict: (() -> Unit)? = null
	): Job? {
		if (busy(update.id)) return activeJobs[update.id] ?: bulkJob
		if (!ready(method)) return null
		return launchSingleTask(update, method, onSignatureConflict)
	}

	@Synchronized fun enqueueAll(
		targets: List<AppUpdate>,
		method: InstallMethod = InstallMethod.fromMode(prefs.installMode.get()),
		onSignatureConflict: ((AppUpdate) -> (() -> Unit)?)? = null
	): Job? {
		bulkJob?.let { if (!it.isCompleted) return it }
		val work = targets.distinctBy { it.id }.filterNot { busy(it.id) }
		if (work.isEmpty() || !ready(method)) return null
		work.forEach { journal.remember(it, method) }
		_snapshot.update { state ->
			state.copy(activeTasks = state.activeTasks + work.associate { it.id to InstallTaskState.Queued(it) },
				isBulkRunning = true)
		}
		// Start while the user gesture still permits foreground service startup.
		if (!notifier.startForegroundService()) serviceFailed()
		val job = scope.launch(start = CoroutineStart.LAZY) {
			for (update in work) {
				currentCoroutineContext().ensureActive()
				val task = synchronized(this@InstallQueueManager) {
					if (snapshot.value.activeTasks[update.id] is InstallTaskState.Queued)
						launchSingleTask(update, method, onSignatureConflict?.invoke(update)) else null
				}
				task?.join()
			}
		}
		bulkJob = job
		job.invokeOnCompletion {
			synchronized(this) {
				if (bulkJob === job) {
					bulkJob = null
					_snapshot.update { it.copy(isBulkRunning = false) }
				}
			}
		}
		job.start()
		return job
	}

	@Synchronized fun cancel(id: Int) {
		val task = snapshot.value.activeTasks[id]
		val job = activeJobs[id]
		if (job != null) {
			if (id in inTransfer) {
				downloader.cancel(id)
			}
			job.cancel()
		} else if (task != null) {
			discard(id)
		} else if (_prompts.value.containsKey(id)) {
			installer.abort(id)
			installLog.emitStatus(AppInstallStatus(false, id, false, InstallFailureReason.CANCELLED))
		}
	}

	private fun discard(id: Int) {
		val removed = removeTask(id)
		signatureConflictActions.remove(id)
		clearPrompt(id)
		journal.forget(id)
		if (removed != null) _terminalEvents.tryEmit(InstallTerminalEvent.Cancelled(id, removed.update))
	}

	@Synchronized fun cancelAll() {
		bulkJob?.cancel()
		snapshot.value.activeIds.toList().forEach(::cancel)
	}

	private fun clearPrompt(id: Int) {
		_prompts.update { it - id }
		notifier.cancelPendingConfirmation(id)
	}

	fun onPendingUserAction(id: Int, confirmationIntent: Intent) {
		_prompts.update { it + (id to confirmationIntent) }
		_snapshot.update { state ->
			val task = state.activeTasks[id] ?: return@update state
			state.copy(activeTasks = state.activeTasks + (id to InstallTaskState.PendingUserAction(task.update, confirmationIntent)))
		}
		if (notifier.isInForeground()) confirm(id)
		else notifier.showPendingConfirmation(id, label(id), confirmationIntent)
	}

	fun label(id: Int) = snapshot.value.activeTasks[id]?.update?.name
		?: interrupted.value.find { it.id == id }?.update?.name ?: stringer.get(R.string.app_name)

	fun confirm(id: Int) {
		if (notifier.isInForeground()) prompts.value[id]?.let { notifier.launchConfirmationActivity(Intent(it)) }
	}

	@Synchronized fun recover(entry: InstallJournal.Entry, retry: Boolean) {
		if (entry !in interrupted.value || entry.id in prompts.value || activeJobs.containsKey(entry.id)) return
		val update = journal.restore(entry)
		if (journal.installed(entry)) {
			installer.finish(entry.id)
			completeTask(entry.id, update, true)
		} else {
			if (retry && !ready(entry.method)) return
			if (installer.sessionId(entry.id) >= 0) installer.abort(entry.id)
			clearPrompt(entry.id)
			journal.forget(entry.id)
			if (retry) launchSingleTask(update, entry.method, null)
		}
		_interrupted.update { it - entry }
	}

	@Synchronized fun save(update: AppUpdate, block: suspend () -> Unit): Job? {
		if (busy(update.id)) return activeJobs[update.id]
		return launchSingleTask(update, InstallMethod.SESSION, null, block)
	}

	fun localizedFailureReason(reason: InstallFailureReason, rawMessage: String = ""): String = when (reason) {
		InstallFailureReason.SIGNATURE_CONFLICT -> stringer.get(R.string.install_error_signature_conflict)
		InstallFailureReason.STORAGE_FULL -> stringer.get(R.string.install_error_storage_full)
		InstallFailureReason.INCOMPATIBLE -> stringer.get(R.string.install_error_incompatible)
		InstallFailureReason.DOWNGRADE -> stringer.get(R.string.install_error_downgrade)
		InstallFailureReason.PARSE_ERROR -> stringer.get(R.string.install_error_parse)
		InstallFailureReason.CANCELLED -> ""
		InstallFailureReason.NONE,
		InstallFailureReason.UNKNOWN -> rawMessage.trim()
	}

	private fun launchSingleTask(
		update: AppUpdate,
		method: InstallMethod,
		hide: (() -> Unit)?,
		save: (suspend () -> Unit)? = null
	): Job {
		val id = update.id
		if (save == null) journal.remember(update, method)
		if (hide != null) signatureConflictActions[id] = hide
		_snapshot.update { it.copy(activeTasks = it.activeTasks + (id to InstallTaskState.Queued(update, save != null))) }
		if (!snapshot.value.isBulkRunning && !notifier.startForegroundService()) serviceFailed()
		val job = scope.launch(start = CoroutineStart.LAZY) {
			var enteredTransfer = false
			try {
				if (save != null) {
					transfers.run {
						currentCoroutineContext().ensureActive()
						enteredTransfer = true
						synchronized(this@InstallQueueManager) { inTransfer.add(id) }
						_snapshot.update { it.copy(activeTasks = it.activeTasks +
							(id to InstallTaskState.Running(update, downloadOnly = true))) }
						try {
							save()
						} finally {
							synchronized(this@InstallQueueManager) {
								inTransfer.remove(id)
								downloader.clear(id)
							}
						}
					}
				} else {
					val terminal = CompletableDeferred<AppInstallStatus>()
					val result = transfers.run {
						currentCoroutineContext().ensureActive()
						enteredTransfer = true
						synchronized(this@InstallQueueManager) { inTransfer.add(id) }
						_snapshot.update { it.copy(activeTasks = it.activeTasks +
							(id to InstallTaskState.Running(update, downloadOnly = false))) }
						try {
							awaiting[id] = terminal
							installExecutor.execute(id, update.packageName, update.link, method, emitProgress = true)
						} finally {
							synchronized(this@InstallQueueManager) {
								inTransfer.remove(id)
								downloader.clear(id)
							}
						}
					}
					currentCoroutineContext().ensureActive()
					// Release TransferGate before awaiting user confirmation so other manual
					// downloads can proceed while SESSION installs wait in the background.
					if (result == InstallExecutionResult.Dispatched) {
						_snapshot.update { state ->
							val latest = state.activeTasks[id] as? InstallTaskState.Running ?: return@update state
							state.copy(activeTasks = state.activeTasks + (id to latest.copy(awaitingResult = true)))
						}
					}
					val status = when (result) {
						InstallExecutionResult.Dispatched -> terminal.await()
						InstallExecutionResult.Succeeded -> AppInstallStatus(true, id)
						is InstallExecutionResult.Failed -> AppInstallStatus(false, id, true, result.reason, result.details)
						is InstallExecutionResult.Unavailable -> AppInstallStatus(false, id, message = result.message)
					}
					if (status.reason == InstallFailureReason.CANCELLED) {
						if (installer.sessionId(id) >= 0) installer.abort(id)
					} else {
						completeTask(id, update, status.success, status.reason, status.message, status.snack)
					}
				}
			} catch (cancelled: CancellationException) {
				if (save == null && enteredTransfer && installer.sessionId(id) >= 0) installer.abort(id)
				throw cancelled
			} catch (error: Exception) {
				Log.e(TAG, "Transfer failed for ${update.packageName}", error)
				if (save == null) completeTask(id, update, false, classifyInstallFailure(-1, error.message), error.message.orEmpty())
			} finally {
				awaiting.remove(id)
				if (enteredTransfer) installLog.emitProgress(AppInstallProgress(id, 0L))
			}
		}
		activeJobs[id] = job
		job.invokeOnCompletion {
			synchronized(this) {
				if (activeJobs.remove(id, job) && id in snapshot.value.activeIds) discard(id)
			}
		}
		job.start()
		return job
	}

	private fun onProgress(progress: AppInstallProgress) {
		val current = _snapshot.value.activeTasks[progress.id] ?: return
		if (current is InstallTaskState.Running) {
			val nextProgress = progress.progress ?: current.progress
			val nextTotal = progress.total ?: current.total
			if (nextProgress == current.progress && nextTotal == current.total) return
			_snapshot.update { state ->
				val latest = state.activeTasks[progress.id] as? InstallTaskState.Running ?: return@update state
				state.copy(
					activeTasks = state.activeTasks + (progress.id to latest.copy(progress = nextProgress, total = nextTotal))
				)
			}
		}
	}

	private fun onSessionStatus(status: AppInstallStatus) {
		clearPrompt(status.id)
		awaiting[status.id]?.let {
			it.complete(status)
			return
		}
		val entry = interrupted.value.find { it.id == status.id }
		if (entry != null) {
			_interrupted.update { it - entry }
			completeTask(status.id, journal.restore(entry), status.success, status.reason, status.message, status.snack)
		} else if (status.success) {
			// External installs (including Uptodown) can invalidate a visible update.
			_terminalEvents.tryEmit(InstallTerminalEvent.Succeeded(status.id, null))
		}
	}

	private fun completeTask(
		id: Int,
		fallbackUpdate: AppUpdate?,
		success: Boolean,
		reason: InstallFailureReason = InstallFailureReason.NONE,
		rawMessage: String = "",
		emitUserFeedback: Boolean = true
	) {
		val removed = removeTask(id)
		val update = removed?.update ?: fallbackUpdate
		val hideAction = signatureConflictActions.remove(id)
		clearPrompt(id)
		journal.forget(id)

		if (success) {
			if (update != null && emitUserFeedback) {
				recordHistory(update, success = true, details = "")
				if (notifier.isInForeground()) {
					notifier.showForegroundMessage(stringer.get(R.string.install_success, update.name))
				} else {
					notifier.showBackgroundSuccess(id, update.name)
				}
			}
			_terminalEvents.tryEmit(InstallTerminalEvent.Succeeded(id, update))
		} else {
			installLog.emitProgress(AppInstallProgress(id, 0L))
			val detail = localizedFailureReason(reason, rawMessage)
			if (update != null && emitUserFeedback) {
				notifyFailure(update, reason, detail, recordHistory = true, signatureHideAction = hideAction)
			}
			_terminalEvents.tryEmit(InstallTerminalEvent.Failed(id, update, reason, detail))
		}
	}

	private fun notifyFailure(
		update: AppUpdate,
		reason: InstallFailureReason,
		detail: String,
		recordHistory: Boolean,
		signatureHideAction: (() -> Unit)? = null
	) {
		if (recordHistory) {
			recordHistory(update, success = false, details = detail)
		}
		if (notifier.isInForeground()) {
			val base = stringer.get(R.string.install_failure, update.name)
			val message = if (detail.isNotBlank()) "$base — $detail" else base
			if (reason == InstallFailureReason.SIGNATURE_CONFLICT && signatureHideAction != null) {
				notifier.showForegroundMessage(
					message = message,
					actionLabel = stringer.get(R.string.card_action_hide),
					action = signatureHideAction
				)
			} else {
				notifier.showForegroundMessage(message)
			}
		} else {
			notifier.showBackgroundFailure(update.id, update.name, detail)
		}
	}

	private fun recordHistory(update: AppUpdate, success: Boolean, details: String) {
		runCatching {
			prefs.appendInstallHistory(
				InstallHistoryEntry(
					packageName = update.packageName,
					appName = update.name,
					version = update.version,
					sourceName = update.source.name,
					eventType = HistoryEventType.FOREGROUND_INSTALL,
					success = success,
					details = details
				)
			)
		}
	}

	private fun removeTask(id: Int): InstallTaskState? {
		var removed: InstallTaskState? = null
		_snapshot.update { state ->
			removed = state.activeTasks[id]
			if (removed == null) state
			else state.copy(activeTasks = state.activeTasks - id)
		}
		return removed
	}

	private companion object {
		const val TAG = "InstallQueueManager"
	}
}
