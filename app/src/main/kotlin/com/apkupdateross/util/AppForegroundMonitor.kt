package com.apkupdateross.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tracks whether any Activity of the application is currently in the foreground
 * without requiring extra lifecycle-process dependencies.
 */
class AppForegroundMonitor : Application.ActivityLifecycleCallbacks {

	private val startedActivityCount = AtomicInteger(0)
	private val _isInForeground = MutableStateFlow(false)
	val isInForeground: StateFlow<Boolean> = _isInForeground.asStateFlow()

	fun current(): Boolean = _isInForeground.value

	override fun onActivityStarted(activity: Activity) {
		val count = startedActivityCount.incrementAndGet()
		if (count > 0) _isInForeground.value = true
	}

	override fun onActivityStopped(activity: Activity) {
		val count = startedActivityCount.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
		if (count == 0) _isInForeground.value = false
	}

	override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
	override fun onActivityResumed(activity: Activity) = Unit
	override fun onActivityPaused(activity: Activity) = Unit
	override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
	override fun onActivityDestroyed(activity: Activity) = Unit
}
