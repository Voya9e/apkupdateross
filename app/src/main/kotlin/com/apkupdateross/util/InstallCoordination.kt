package com.apkupdateross.util

import kotlinx.coroutines.*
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
