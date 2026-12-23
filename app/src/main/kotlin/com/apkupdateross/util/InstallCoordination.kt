package com.apkupdateross.util

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The downloader indexes calls and cache files by update id. All owners must share this gate. */
class TransferGate {
    private val mutex = Mutex()
    suspend fun <T> run(block: suspend () -> T): T = mutex.withLock { block() }

    suspend fun <T : Any> tryRun(block: suspend () -> T?): T? {
        if (!mutex.tryLock()) return null
        return try { block() } finally { mutex.unlock() }
    }
}

/** One timer per lease, including when no other caller ever attempts acquire(). */
internal class InstallSessionLock(
    private val timeoutMs: Long = 180_000L,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val expired: (Int) -> Unit = {}
) {
    private class Lease(val id: Int, val started: Long) {
        val done = CompletableDeferred<Unit>()
        var timer: Job? = null
    }
    private var lease: Lease? = null

    suspend fun acquire(id: Int) {
        while (true) {
            currentCoroutineContext().ensureActive()
            val wait = synchronized(this) {
                reclaimIfExpired()
                val current = lease
                if (current == null) {
                    val next = Lease(id, clock())
                    lease = next
                    next.timer = scope.launch {
                        delay(timeoutMs)
                        synchronized(this@InstallSessionLock) {
                            if (lease === next) finish(next, true)
                        }
                    }
                    return
                }
                current.done
            }
            wait.await()
        }
    }

    private fun finish(current: Lease, timedOut: Boolean): Boolean {
        lease = null
        current.timer?.cancel()
        try {
            if (timedOut) expired(current.id)
        } finally {
            current.done.complete(Unit)
        }
        return true
    }

    @Synchronized fun release(id: Int): Boolean =
        lease?.takeIf { it.id == id }?.let { finish(it, false) } ?: false

    @Synchronized fun reclaimIfExpired(): Boolean =
        lease?.takeIf { clock() - it.started >= timeoutMs }?.let { finish(it, true) } ?: false

    @Synchronized fun currentOwner(): Long = lease?.id?.toLong() ?: Long.MIN_VALUE
}

/** Keep only the most recent entry while waiting. Flush immediately on upstream completion. */
@OptIn(FlowPreview::class)
internal fun <T : Any> Flow<T>.batchLatest(windowMs: Long): Flow<T> = flow {
    coroutineScope {
        val input = this@batchLatest.conflate().produceIn(this)
        var nextAt = 0L
        while (true) {
            var latest = input.receiveCatching().getOrNull() ?: break
            while (true) {
                val left = nextAt - System.nanoTime() / 1_000_000L
                if (left <= 0) break
                val next = withTimeoutOrNull(left) { input.receiveCatching() } ?: break
                latest = next.getOrNull() ?: break
            }
            nextAt = System.nanoTime() / 1_000_000L + windowMs
            emit(latest)
        }
    }
}

internal fun shouldRefreshOnRelease(enabled: Boolean, refreshing: Boolean, armed: Boolean, past: Boolean) =
    enabled && !refreshing && armed && past
