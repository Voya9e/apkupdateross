package com.apkupdateross.service

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.apkupdateross.R
import com.apkupdateross.util.InstallQueueManager
import com.apkupdateross.util.InstallQueueSnapshot
import com.apkupdateross.util.UpdatesNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Thin foreground service that keeps background APK downloads and installations alive
 * and renders ongoing queue progress in the system notification shade.
 */
class InstallForegroundService : Service(), KoinComponent {

	private val queueManager: InstallQueueManager by inject()
	private val notification: UpdatesNotification by inject()
	private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

	private var startedInForeground = false
	private var lastNotificationUpdateMs = 0L
	private var lastRenderedKey: String? = null
	private var wakeLock: PowerManager.WakeLock? = null
	private var wifiLock: WifiManager.WifiLock? = null
	private var lastActiveTaskId: Int? = null

	override fun onBind(intent: Intent?): IBinder? = null

	override fun onCreate() {
		super.onCreate()
		queueManager.snapshot
			.onEach(::onSnapshotChanged)
			.launchIn(serviceScope)
	}

	override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
		val snapshot = queueManager.snapshot.value
		val initialNotification = buildNotification(snapshot)
		promoteToForeground(initialNotification)

		if (!snapshot.hasActiveWork) {
			stopSelfSafely()
		}
		return START_NOT_STICKY
	}

	override fun onTimeout(startId: Int, fgsType: Int) {
		queueManager.serviceFailed()
		stopSelfSafely()
	}

	override fun onDestroy() {
		releaseLocks()
		serviceScope.cancel()
		super.onDestroy()
	}

	private fun onSnapshotChanged(snapshot: InstallQueueSnapshot) {
		if (!snapshot.hasActiveWork) {
			stopSelfSafely()
			return
		}
		val now = SystemClock.elapsedRealtime()
		val running = snapshot.currentRunning
		if (startedInForeground) {
			if (running != null && !running.awaitingResult) {
				if (running.update.id != lastActiveTaskId) {
					lastActiveTaskId = running.update.id
					acquireOrRefreshLocks()
				}
			} else {
				releaseLocks()
			}
		}
		val percent = if (running != null && running.total > 0L) {
			((running.progress * 100L) / running.total).toInt().coerceIn(0, 100)
		} else {
			-1
		}
		val renderKey = "${running?.update?.id}:${percent}:${snapshot.queuedCount}:${snapshot.activeTasks.size}"
		if (renderKey == lastRenderedKey) return
		if (startedInForeground && now - lastNotificationUpdateMs < NOTIFICATION_THROTTLE_MS && percent in 1..99) {
			return
		}

		lastRenderedKey = renderKey
		lastNotificationUpdateMs = now
		val built = buildNotification(snapshot)
		if (!startedInForeground) {
			promoteToForeground(built)
		} else {
			notification.updateInstallProgressNotification(built)
		}
	}

	private fun buildNotification(snapshot: InstallQueueSnapshot): Notification {
		val running = snapshot.currentRunning
		val appName = running?.update?.name
			?: snapshot.activeTasks.values.firstOrNull()?.update?.name
			?: getString(R.string.app_name)
		val hasDeterminateProgress = running != null && running.total > 0L
		val percent = if (hasDeterminateProgress) {
			((running.progress * 100L) / running.total).toInt().coerceIn(0, 100)
		} else {
			0
		}
		return notification.buildInstallProgressNotification(
			appName = appName,
			progress = percent,
			max = 100,
			indeterminate = !hasDeterminateProgress,
			queuedCount = snapshot.queuedCount
		)
	}

	private fun promoteToForeground(foregroundNotification: Notification) {
		runCatching {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
				startForeground(
					UpdatesNotification.INSTALL_FOREGROUND_NOTIFICATION_ID,
					foregroundNotification,
					ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
				)
			} else {
				startForeground(
					UpdatesNotification.INSTALL_FOREGROUND_NOTIFICATION_ID,
					foregroundNotification
				)
			}
			startedInForeground = true
			val activeRunning = queueManager.snapshot.value.currentRunning
			if (activeRunning != null && !activeRunning.awaitingResult) {
				lastActiveTaskId = activeRunning.update.id
				acquireOrRefreshLocks()
			}
			queueManager.serviceReady()
		}.onFailure { error ->
			releaseLocks()
			queueManager.serviceFailed()
			stopSelf()
			Log.e(TAG, "Unable to promote InstallForegroundService to foreground", error)
		}
	}

	@Suppress("DEPRECATION")
	private fun acquireOrRefreshLocks() {
		runCatching {
			val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
			val lock = wakeLock ?: pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
				setReferenceCounted(false)
			}?.also { wakeLock = it }
			lock?.acquire(WAKE_LOCK_TIMEOUT_MS)
		}.onFailure { error ->
			Log.w(TAG, "Failed to acquire wake lock", error)
		}
		runCatching {
			val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
			val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
				WifiManager.WIFI_MODE_FULL_LOW_LATENCY
			} else {
				WifiManager.WIFI_MODE_FULL_HIGH_PERF
			}
			val lock = wifiLock ?: wm?.createWifiLock(mode, WIFI_LOCK_TAG)?.apply {
				setReferenceCounted(false)
			}?.also { wifiLock = it }
			if (lock != null && !lock.isHeld) lock.acquire()
		}.onFailure { error ->
			Log.w(TAG, "Failed to acquire wifi lock", error)
		}
	}

	private fun releaseLocks() {
		lastActiveTaskId = null
		runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
		wakeLock = null
		runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
		wifiLock = null
	}

	private fun stopSelfSafely() {
		releaseLocks()
		runCatching {
			if (startedInForeground) {
				stopForeground(STOP_FOREGROUND_REMOVE)
				startedInForeground = false
			}
		}
		stopSelf()
	}

	companion object {
		private const val TAG = "InstallForegroundService"
		private const val WAKE_LOCK_TAG = "apkupdateross:InstallDownloadWakeLock"
		private const val WIFI_LOCK_TAG = "apkupdateross:InstallDownloadWifiLock"
		private const val WAKE_LOCK_TIMEOUT_MS = 30L * 60L * 1000L
		private const val NOTIFICATION_THROTTLE_MS = 500L

		fun start(context: Context): Boolean {
			val intent = Intent(context, InstallForegroundService::class.java)
			return runCatching {
				ContextCompat.startForegroundService(context, intent)
				true
			}.onFailure { error ->
				Log.w(TAG, "Failed to start InstallForegroundService", error)
			}.getOrDefault(false)
		}
	}
}
