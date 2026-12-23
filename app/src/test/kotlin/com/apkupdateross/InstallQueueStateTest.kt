package com.apkupdateross

import com.apkupdateross.data.ui.AppUpdate
import com.apkupdateross.data.ui.GitHubSource
import com.apkupdateross.data.ui.Link
import com.apkupdateross.util.InstallQueueSnapshot
import com.apkupdateross.util.InstallTaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallQueueStateTest {

	private fun sampleUpdate(id: Int, pkg: String = "com.example.app$id") = AppUpdate(
		name = "App $id",
		packageName = pkg,
		version = "2.0",
		oldVersion = "1.0",
		versionCode = 2L,
		oldVersionCode = 1L,
		source = GitHubSource,
		link = Link.Empty,
		id = id
	)

	@Test
	fun `empty snapshot reports no active work`() {
		val snapshot = InstallQueueSnapshot()
		assertFalse(snapshot.hasActiveWork)
		assertEquals(0, snapshot.queuedCount)
		assertNull(snapshot.currentRunning)
	}

	@Test
	fun `snapshot derives running task and queued count accurately`() {
		val running = sampleUpdate(1)
		val queued1 = sampleUpdate(2)
		val queued2 = sampleUpdate(3)
		val snapshot = InstallQueueSnapshot(
			activeTasks = linkedMapOf(
				1 to InstallTaskState.Running(running, progress = 50L, total = 100L),
				2 to InstallTaskState.Queued(queued1),
				3 to InstallTaskState.Queued(queued2)
			),
			isBulkRunning = true
		)

		assertTrue(snapshot.hasActiveWork)
		assertEquals(2, snapshot.queuedCount)
		assertEquals(1, snapshot.currentRunning?.update?.id)
		assertEquals(50L, snapshot.currentRunning?.progress)
	}
}
