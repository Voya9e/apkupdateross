package com.apkupdateross.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import com.apkupdateross.data.ui.AppInstallStatus
import com.apkupdateross.data.ui.InstallFailureReason
import com.apkupdateross.data.ui.classifyInstallFailure
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class InstallReceiver : BroadcastReceiver(), KoinComponent {

	private val installLog: InstallLog by inject()
	private val installer: SessionInstaller by inject()
	private val queueManager: InstallQueueManager by inject()

	override fun onReceive(context: Context, intent: Intent) {
		val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
		if (!intent.hasExtra(SessionInstaller.INSTALL_ID)) return
		val id = intent.getIntExtra(SessionInstaller.INSTALL_ID, -1)
		val token = intent.getIntExtra(SessionInstaller.SESSION_TOKEN, -1)
		if (token >= 0 && installer.sessionId(id) != token) return

		Log.d("InstallReceiver", "Received install status: $status for id: $id")

		when (status) {
			PackageInstaller.STATUS_PENDING_USER_ACTION -> {
				val confirmationIntent = intent.getIntentExtra()
				if (confirmationIntent != null) {
					queueManager.onPendingUserAction(id, confirmationIntent)
				} else {
					installer.abort(id)
					installLog.emitStatus(AppInstallStatus(false, id))
				}
			}
			PackageInstaller.STATUS_SUCCESS -> {
				installer.finish(id)
				installLog.emitStatus(AppInstallStatus(true, id, true))
			}
			else -> {
				val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
				val reason = classifyInstallFailure(status, message)
				Log.e("InstallReceiver", "Installation failed ($reason): $message ($status)")
				installer.finish(id)
				installLog.emitStatus(
					AppInstallStatus(
						success = false,
						id = id,
						snack = reason != InstallFailureReason.CANCELLED,
						reason = reason,
						message = message
					)
				)
			}
		}
	}
}
