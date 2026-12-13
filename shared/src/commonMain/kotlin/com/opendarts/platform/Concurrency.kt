package com.opendarts.platform

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** Runs [block] on the main thread, after the current work (like Handler.post). */
fun postMain(block: () -> Unit) {
    mainScope.launch { block() }
}

/** The main-thread timer that [postMain] cannot give: runs [block] after [delayMs], unless cancelled first. */
fun postMainDelayed(delayMs: Long, block: () -> Unit): Job = mainScope.launch {
    delay(delayMs)
    block()
}

/**
 * Runs tasks one after the other, in the order they were given, on a background thread.
 * [shutdown] lets the tasks already given finish and refuses new ones, like a single-thread executor.
 */
class SerialWorker {
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            for (task in queue) runCatching(task)
        }
    }

    fun execute(task: () -> Unit) {
        queue.trySend(task)
    }

    fun shutdown() {
        queue.close()
    }
}

/** A first-in first-out queue several threads may use. */
@OptIn(ExperimentalAtomicApi::class)
class ConcurrentQueue<T> {
    private val items = AtomicReference<List<T>>(emptyList())

    fun add(item: T) {
        while (true) {
            val current = items.load()
            if (items.compareAndSet(current, current + item)) return
        }
    }

    fun poll(): T? {
        while (true) {
            val current = items.load()
            if (current.isEmpty()) return null
            if (items.compareAndSet(current, current.drop(1))) return current.first()
        }
    }
}
