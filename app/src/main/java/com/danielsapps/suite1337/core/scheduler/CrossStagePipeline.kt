package com.danielsapps.suite1337.core.scheduler

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Reusable 3-stage cross-stage pipelining utility:
 * - **Stage 1 (`stage1Prefetch`):** Prefetches/decodes item `N+1` while item `N` executes.
 * - **Stage 2 (`stage2Execute`):** Runs local compute (ONNX/FFmpeg) or remote GPU/network call on item `N`.
 * - **Stage 3 (`stage3Commit`):** Encodes, writes EXIF/ICC, exports, and/or enqueues upload for item `N-1`.
 *
 * Bounded channels (`prefetchBuffer`, `commitBuffer`) enforce strict backpressure so decoded bitmaps
 * never accumulate unboundedly in RAM, while `onUndeliveredElement` guarantees deterministic cleanup
 * if the batch is cancelled mid-flight. Per-item failures are isolated to the failing item via
 * [onItemError] without aborting sibling items.
 */
object CrossStagePipeline {

    private data class StagedEnvelope<T>(
        val index: Int,
        val payload: T
    )

    suspend fun <In, Prepared, Computed, Out> executeThreeStage(
        items: List<In>,
        prefetchBuffer: Int = 1,
        commitBuffer: Int = 1,
        shouldSkipItem: suspend (index: Int, item: In) -> Boolean = { _, _ -> false },
        cleanupPrepared: (Prepared) -> Unit = {},
        cleanupComputed: (Computed) -> Unit = {},
        stage1Prefetch: suspend (index: Int, item: In) -> Prepared,
        stage2Execute: suspend (index: Int, item: In, prepared: Prepared) -> Computed,
        stage3Commit: suspend (index: Int, item: In, computed: Computed) -> Out,
        onItemError: suspend (index: Int, item: In, stage: Int, error: Throwable) -> Unit = { _, _, _, _ -> },
        onItemCompleted: suspend (index: Int, item: In, output: Out) -> Unit = { _, _, _ -> }
    ) {
        if (items.isEmpty()) return

        coroutineScope {
            val preparedChannel = Channel<StagedEnvelope<Prepared>>(
                capacity = prefetchBuffer.coerceAtLeast(1),
                onUndeliveredElement = { env -> runCatching { cleanupPrepared(env.payload) } }
            )
            val computedChannel = Channel<StagedEnvelope<Computed>>(
                capacity = commitBuffer.coerceAtLeast(1),
                onUndeliveredElement = { env -> runCatching { cleanupComputed(env.payload) } }
            )

            // Stage 1: Prefetch / Decode item N+1
            val stage1Job = launch {
                try {
                    for (idx in items.indices) {
                        val item = items[idx]
                        if (shouldSkipItem(idx, item)) continue
                        val prepared = try {
                            stage1Prefetch(idx, item)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            onItemError(idx, item, 1, t)
                            continue
                        }
                        preparedChannel.send(StagedEnvelope(idx, prepared))
                    }
                } finally {
                    preparedChannel.close()
                }
            }

            // Stage 2: Execute ONNX / Remote GPU / Compute on item N
            val stage2Job = launch {
                try {
                    for (env in preparedChannel) {
                        val item = items[env.index]
                        if (shouldSkipItem(env.index, item)) {
                            runCatching { cleanupPrepared(env.payload) }
                            continue
                        }
                        val computed = try {
                            stage2Execute(env.index, item, env.payload)
                        } catch (ce: CancellationException) {
                            runCatching { cleanupPrepared(env.payload) }
                            throw ce
                        } catch (t: Throwable) {
                            runCatching { cleanupPrepared(env.payload) }
                            onItemError(env.index, item, 2, t)
                            continue
                        }
                        computedChannel.send(StagedEnvelope(env.index, computed))
                    }
                } finally {
                    computedChannel.close()
                }
            }

            // Stage 3: Encode / EXIF / Export / Auto-Upload item N-1
            val stage3Job = launch {
                for (env in computedChannel) {
                    val item = items[env.index]
                    if (shouldSkipItem(env.index, item)) {
                        runCatching { cleanupComputed(env.payload) }
                        continue
                    }
                    val out = try {
                        stage3Commit(env.index, item, env.payload)
                    } catch (ce: CancellationException) {
                        runCatching { cleanupComputed(env.payload) }
                        throw ce
                    } catch (t: Throwable) {
                        runCatching { cleanupComputed(env.payload) }
                        onItemError(env.index, item, 3, t)
                        continue
                    }
                    onItemCompleted(env.index, item, out)
                }
            }

            stage1Job.join()
            stage2Job.join()
            stage3Job.join()
        }
    }
}
