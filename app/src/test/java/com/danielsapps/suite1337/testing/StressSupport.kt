package com.danielsapps.suite1337.testing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Helpers for real-thread concurrency tests. Unlike single-threaded `runBlocking` tests these
 * start every worker behind a [CyclicBarrier] on genuine OS threads so races can actually occur.
 */
object StressSupport {
    /** Matches the 16 hardware threads of the reference workstation (Ryzen 7 9800X3D). */
    const val STRESS_THREADS = 16
    const val DEFAULT_TIMEOUT_SECONDS = 60L

    /** Fixed pool backing both raw-thread and coroutine stress tests; caller must [ExecutorService.shutdownNow]. */
    fun newPool(threads: Int = STRESS_THREADS, namePrefix: String = "stress"): ExecutorService {
        val counter = AtomicInteger(0)
        return Executors.newFixedThreadPool(threads) { runnable ->
            Thread(runnable, "$namePrefix-${counter.incrementAndGet()}").apply { isDaemon = true }
        }
    }

    fun dispatcherOf(pool: ExecutorService): CoroutineDispatcher = pool.asCoroutineDispatcher()

    /**
     * Runs [body] on [threads] real threads released simultaneously by a barrier, waits for all of
     * them, and rethrows the first failure. [body] receives its worker index.
     */
    fun runOnThreads(
        threads: Int = STRESS_THREADS,
        timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
        body: (workerIndex: Int) -> Unit
    ) {
        val pool = newPool(threads, "stress-worker")
        val barrier = CyclicBarrier(threads)
        val done = CountDownLatch(threads)
        val failures = CopyOnWriteArrayList<Throwable>()
        try {
            repeat(threads) { index ->
                pool.execute {
                    try {
                        barrier.await(timeoutSeconds, TimeUnit.SECONDS)
                        body(index)
                    } catch (t: Throwable) {
                        failures += t
                    } finally {
                        done.countDown()
                    }
                }
            }
            check(done.await(timeoutSeconds, TimeUnit.SECONDS)) {
                "Stress workers did not finish within ${timeoutSeconds}s (possible deadlock); " +
                    "${done.count} still running"
            }
        } finally {
            pool.shutdownNow()
        }
        failures.firstOrNull()?.let { first ->
            failures.drop(1).forEach(first::addSuppressed)
            throw first
        }
    }
}
