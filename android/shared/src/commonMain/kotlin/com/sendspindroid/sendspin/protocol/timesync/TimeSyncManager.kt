package com.sendspindroid.sendspin.protocol.timesync

import com.sendspindroid.sendspin.SendspinTimeFilter
import com.sendspindroid.sendspin.protocol.TimeMeasurement
import com.sendspindroid.shared.log.Log
import com.sendspindroid.shared.platform.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Drives the `client/time` bursts and feeds the time filter, as
 * `messaging.md#clock-synchronization` requires:
 *
 * - "Clients MUST send them in bursts, sending each message after the reply
 *   to the previous one arrives." A burst sends one request, waits for its
 *   reply (matched by the id the server echoes in `client_transmitted`), and
 *   only then sends the next.
 * - "When a reply does not arrive within a timeout the client chooses, the
 *   burst ends there." [REPLY_TIMEOUT_MS].
 * - "A burst is valid when it has at least 8 messages and none of its
 *   replies timed out. Clients MUST feed the filter only from valid bursts,
 *   and from each only its measurement with the lowest max_error above 0."
 *   No reply ever reaches the filter on its own.
 * - "Consecutive bursts MUST start no more than 10 seconds apart." The
 *   longest wait between bursts is [INTERVAL_MS_CONVERGED].
 *
 * Under a heavy stream (the server fills a 30 s buffer as fast as the link
 * goes) replies queue behind megabytes of audio; such bursts time out and are
 * skipped, and the filter carries on from its offset and drift.
 *
 * Threading: [start] launches the burst loop on the supplied scope.
 * [onServerTime] is called from the transport's receive thread and only
 * hands the reply to the loop.
 *
 * Deep sleep: the client timestamps are on CLOCK_MONOTONIC, which stops
 * while the device sleeps, and the server's clock does not, so after a
 * sleep the offset has stepped by the time asleep. [suspendedTimeMicros]
 * (the time spent asleep since boot) is checked on every inbound frame
 * ([checkForSleep]), so the frame that wakes the device is not translated
 * with the estimate from before the sleep. The filter then starts over and
 * bursts follow back to back; a burst whose round trips span the sleep is
 * discarded.
 *
 * @param sendClientTime sends one `client/time` and returns the id it
 *   carries, which the server echoes; null when nothing could be sent.
 */
class TimeSyncManager(
    private val timeFilter: SendspinTimeFilter,
    private val sendClientTime: () -> Long?,
    private val onMeasurementApplied: () -> Unit = {},
    private val tag: String = "TimeSyncManager",
    private val suspendedTimeMicros: () -> Long = Platform::suspendedTimeMicros,
) {
    companion object {
        /** The fewest messages a valid burst has (spec minimum). */
        const val MIN_BURST_COUNT = 8

        /** How long a burst waits for one reply before it ends, invalid. */
        const val REPLY_TIMEOUT_MS = 1_500L

        private const val RTT_HISTORY_SIZE = 15
        private const val BURST_COUNT_HIGH_JITTER = 15
        private const val BURST_COUNT_DEFAULT = 10
        private const val BURST_COUNT_LOW_JITTER = MIN_BURST_COUNT
        private const val BURST_COUNT_CONVERGED = MIN_BURST_COUNT
        const val INTERVAL_MS_DEFAULT = 250L
        private const val INTERVAL_MS_HIGH_JITTER = 200L
        private const val INTERVAL_MS_LOW_JITTER = 500L
        const val INTERVAL_MS_CONVERGED = 3000L
        private const val HIGH_JITTER_THRESHOLD_US = 20_000L
        private const val LOW_JITTER_THRESHOLD_US = 5_000L

        // More time asleep than this since the last burst starts sync over.
        // Any real sleep is far longer; the reading itself is good to 50 us.
        private const val SLEEP_STEP_US = 1_000L

        // After a sleep: bursts without the usual wait, enough for the
        // filter to converge again (five measurements).
        private const val BURSTS_AFTER_SLEEP = 5
    }

    private class Reply(val id: Long?, val measurement: TimeMeasurement)

    @Volatile
    private var running = false
    private var syncJob: Job? = null

    // Replies handed over by the receive thread. A burst takes only the one
    // for the request it is waiting on; any other (one that came after its
    // burst timed out) is dropped.
    private val replies = Channel<Reply>(Channel.UNLIMITED)

    private val lock = Any()

    private val rttHistory = LongArray(RTT_HISTORY_SIZE)
    private var rttHistoryIndex = 0
    private var rttHistoryCount = 0

    private var currentBurstCount = BURST_COUNT_DEFAULT
    private var currentIntervalMs = INTERVAL_MS_DEFAULT

    // Time asleep since boot as of the last burst, and as this one began.
    // Guarded by lock.
    private var suspendedAtLastBurstUs = 0L
    private var suspendedAtBurstStartUs = 0L

    // Bursts to send without waiting the interval. Guarded by lock.
    private var immediateBursts = 0

    // Ends the wait between bursts early
    private val wakeLoop = Channel<Unit>(Channel.CONFLATED)

    val isRunning: Boolean
        get() = running

    // Visible for testing: burst strategy and RTT history state
    internal val testCurrentBurstCount: Int get() = synchronized(lock) { currentBurstCount }
    internal val testCurrentIntervalMs: Long get() = synchronized(lock) { currentIntervalMs }
    internal val testRttHistoryCount: Int get() = synchronized(lock) { rttHistoryCount }

    fun start(scope: CoroutineScope) {
        if (running) return
        running = true
        synchronized(lock) {
            suspendedAtLastBurstUs = suspendedTimeMicros()
            immediateBursts = 0
        }
        wakeLoop.tryReceive()
        drainReplies()

        syncJob = scope.launch {
            sendTimeSyncBurst()

            while (running && isActive) {
                val now = synchronized(lock) {
                    if (immediateBursts > 0) { immediateBursts--; true } else false
                }
                if (!now) withTimeoutOrNull(synchronized(lock) { currentIntervalMs }) { wakeLoop.receive() }
                if (running) {
                    sendTimeSyncBurst()
                }
            }
        }
    }

    fun stop() {
        running = false
        syncJob?.cancel()
        syncJob = null
        drainReplies()
        synchronized(lock) {
            rttHistoryIndex = 0
            rttHistoryCount = 0
            currentBurstCount = BURST_COUNT_DEFAULT
            currentIntervalMs = INTERVAL_MS_DEFAULT
        }
    }

    /**
     * Hand a `server/time` reply to the running burst.
     *
     * @param requestId the `client_transmitted` id the reply echoes.
     * @return false when the manager is stopped and the reply was dropped.
     */
    fun onServerTime(measurement: TimeMeasurement, requestId: Long? = null): Boolean {
        if (!running) return false
        replies.trySend(Reply(requestId, measurement))
        return true
    }

    private fun drainReplies() {
        while (replies.tryReceive().isSuccess) { /* drop */ }
    }

    /**
     * One burst: [currentBurstCount] requests, each sent once the previous
     * reply is in. Feeds the filter only if every reply came.
     */
    private suspend fun sendTimeSyncBurst() {
        val count = synchronized(lock) {
            suspendedAtBurstStartUs = suspendedTimeMicros()
            currentBurstCount
        }
        // Replies to an earlier burst's requests that came after it ended
        drainReplies()
        val measurements = ArrayList<TimeMeasurement>(count)
        repeat(count) {
            if (!running || !currentCoroutineContext().isActive) return
            val id = sendClientTime() ?: run {
                Log.d(tag, "Time sync burst ended: client/time could not be sent")
                return
            }
            val reply = withTimeoutOrNull(REPLY_TIMEOUT_MS) {
                var r = replies.receive()
                // A reply without an id cannot be matched: take it as this one's
                while (r.id != null && r.id != id) r = replies.receive()
                r
            }
            if (reply == null) {
                Log.d(tag, "Time sync burst ended after ${measurements.size}/$count replies: " +
                    "no reply within ${REPLY_TIMEOUT_MS}ms")
                // Still checked for a sleep, which explains a missing reply
                processBurstResults(emptyList(), valid = false)
                return
            }
            measurements += reply.measurement
        }
        processBurstResults(measurements, valid = true)
    }

    private fun processBurstResults(measurements: List<TimeMeasurement>, valid: Boolean) {
        synchronized(lock) {
            val suspendedNowUs = suspendedTimeMicros()
            val sleptUs = suspendedNowUs - suspendedAtLastBurstUs
            suspendedAtLastBurstUs = suspendedNowUs
            // Normally checkForSleep has found it already, on a frame
            if (sleptUs > SLEEP_STEP_US) startOverAfterSleep(sleptUs)
            // This burst's round trips span the sleep
            if (suspendedNowUs - suspendedAtBurstStartUs > SLEEP_STEP_US) return
            // All of this burst came after it: it is the first measurement
            if (sleptUs > SLEEP_STEP_US) immediateBursts = BURSTS_AFTER_SLEEP - 1
            if (!valid) return

            // The lowest max_error above 0: max_error is rtt / 2
            val best = measurements.filter { computeMaxError(it.rtt) > 0 }.minByOrNull { it.rtt }
            if (best == null) {
                Log.w(tag, "Time sync burst had no reply with a positive max_error - skipping it")
                return
            }
            val maxError = computeMaxError(best.rtt)

            recordRtt(best.rtt)
            updateBurstStrategy()

            Log.v(tag, "Time sync burst: ${measurements.size} replies, best RTT=${best.rtt}us, offset=${best.offset}us")

            val accepted = timeFilter.addMeasurement(best.offset, maxError, best.clientReceived)

            if (timeFilter.isReady) {
                Log.v(tag, "Time sync: offset=${timeFilter.offsetMicros}us, error=${timeFilter.errorMicros}us, " +
                        "drift=${"%.3f".format(timeFilter.driftPpm)}ppm" +
                        if (!accepted) " [rejected]" else "")
            }
        }
        onMeasurementApplied()
    }

    /**
     * Notice a sleep on the first frame after it, before anything in that
     * frame is translated, rather than at the next burst: the filter starts
     * over and the burst loop is woken. Call on every inbound frame. Safe
     * from any thread.
     */
    fun checkForSleep() {
        if (!running) return
        synchronized(lock) {
            val nowUs = suspendedTimeMicros()
            val sleptUs = nowUs - suspendedAtLastBurstUs
            if (sleptUs <= SLEEP_STEP_US) return
            suspendedAtLastBurstUs = nowUs
            startOverAfterSleep(sleptUs)
            // The burst the wake-up starts is the first of them
            immediateBursts = BURSTS_AFTER_SLEEP - 1
        }
        onMeasurementApplied()
        wakeLoop.trySend(Unit)
    }

    /** The filter starts over, with bursts back to back. Guarded by lock. */
    private fun startOverAfterSleep(sleptUs: Long) {
        Log.i(tag, "Device was asleep for ${sleptUs / 1000}ms - starting time sync over")
        timeFilter.reset()
        immediateBursts = BURSTS_AFTER_SLEEP
    }

    // max_error = ((T4 - T1) - (T3 - T2)) / 2, truncating toward zero
    private fun computeMaxError(rtt: Long): Long = rtt / 2L

    private fun recordRtt(rtt: Long) {
        rttHistory[rttHistoryIndex] = rtt
        rttHistoryIndex = (rttHistoryIndex + 1) % RTT_HISTORY_SIZE
        if (rttHistoryCount < RTT_HISTORY_SIZE) rttHistoryCount++
    }

    private fun updateBurstStrategy() {
        if (rttHistoryCount < 5) return

        val count = minOf(rttHistoryCount, RTT_HISTORY_SIZE)
        val sorted = LongArray(count)
        for (i in 0 until count) {
            sorted[i] = rttHistory[i]
        }
        sorted.sort()

        val q1 = sorted[count / 4]
        val q3 = sorted[(count * 3) / 4]
        val jitter = q3 - q1

        when {
            jitter > HIGH_JITTER_THRESHOLD_US -> {
                currentBurstCount = BURST_COUNT_HIGH_JITTER
                currentIntervalMs = INTERVAL_MS_HIGH_JITTER
            }
            jitter < LOW_JITTER_THRESHOLD_US -> {
                currentBurstCount = BURST_COUNT_LOW_JITTER
                currentIntervalMs = INTERVAL_MS_LOW_JITTER
            }
            else -> {
                currentBurstCount = BURST_COUNT_DEFAULT
                currentIntervalMs = INTERVAL_MS_DEFAULT
            }
        }

        if (timeFilter.isConverged) {
            currentBurstCount = BURST_COUNT_CONVERGED
            currentIntervalMs = INTERVAL_MS_CONVERGED
        }
    }
}
