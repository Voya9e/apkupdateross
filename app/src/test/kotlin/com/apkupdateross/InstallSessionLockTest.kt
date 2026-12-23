package com.apkupdateross

import com.apkupdateross.util.InstallSessionLock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class InstallSessionLockTest {

	@Test
	fun `release only succeeds for matching owner`() = runBlocking {
		val lock = InstallSessionLock(timeoutMs = 10_000L)
		lock.acquire(101)
		assertEquals(101L, lock.currentOwner())

		assertFalse(lock.release(999))
		assertEquals(101L, lock.currentOwner())

		assertTrue(lock.release(101))
		assertEquals(Long.MIN_VALUE, lock.currentOwner())
	}

	@Test
	fun `expired session lock is reclaimed automatically before next acquire`() = runBlocking {
		val now = AtomicLong(1_000L)
		val lock = InstallSessionLock(timeoutMs = 5_000L, clock = now::get)

		lock.acquire(1)
		assertFalse(lock.reclaimIfExpired())

		now.addAndGet(5_000L)
		lock.acquire(2)
		assertEquals(2L, lock.currentOwner())
		assertTrue(lock.release(2))
	}
}
