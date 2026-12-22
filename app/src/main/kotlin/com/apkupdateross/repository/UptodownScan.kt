package com.apkupdateross.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

// One instance per refresh. The global timeout can cancel both a partial batch
// and batches already sent to flattenMerge but not yet collected.
internal class UptodownScan<T : Any> {
    private val completed = ConcurrentLinkedQueue<T>()

    fun missingFrom(received: List<T>): List<T> = completed.filterNot { it in received }

    fun <A> batches(apps: List<A>, check: suspend (A) -> T?) = flow {
        coroutineScope {
            val results = Channel<T>(Channel.UNLIMITED)
            val next = AtomicInteger()
            val workers = List(UPDATE_CONCURRENCY) {
                launch(Dispatchers.IO) {
                    while (true) {
                        ensureActive()
                        val index = next.getAndIncrement()
                        if (index >= apps.size) break
                        val update = check(apps[index]) ?: continue
                        completed.add(update)
                        results.send(update)
                    }
                }
            }
            launch {
                workers.joinAll()
                results.close()
            }

            for (first in results) {
                val batch = mutableListOf(first)
                withTimeoutOrNull(BATCH_WINDOW_MS) {
                    while (batch.size < BATCH_SIZE) {
                        batch.add(results.receiveCatching().getOrNull() ?: break)
                    }
                }
                emit(batch)
            }
        }
    }

    private companion object {
        const val UPDATE_CONCURRENCY = 3
        const val BATCH_SIZE = 5
        const val BATCH_WINDOW_MS = 1_000L
    }
}
