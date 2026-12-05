package com.sendspindroid.sendspin.protocol.timesync

import com.sendspindroid.sendspin.SendspinTimeFilter
import com.sendspindroid.sendspin.protocol.TimeMeasurement
import com.sendspindroid.shared.log.Log
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * `messaging.md#clock-synchronization`: bursts of requests each sent after
 * the previous reply, at least 8 to a valid burst, a timed-out reply ends the
 * burst, and only a valid burst's best measurement reaches the filter.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TimeSyncManagerTest {

    private lateinit var timeFilter: SendspinTimeFilter
    private lateinit var manager: TimeSyncManager

    // Ids of the requests sent, in order
    private val sent = mutableListOf<Long>()
    private var nextId = 1L

    // Answers each request at once while set: the measurement for the nth reply
    private var answer: ((n: Int) -> TimeMeasurement?)? = null

    // Time the device has spent asleep, as Platform.suspendedTimeMicros reports it
    private var suspendedUs = 0L

    // A strictly increasing receive time for each reply
    private var receivedUs = 1_000_000L

    @Before
    fun setUp() {
        mockkObject(Log)
        every { Log.v(any(), any()) } returns 0
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0

        timeFilter = SendspinTimeFilter()
        sent.clear()
        nextId = 1L
        answer = null
        suspendedUs = 0L
        manager = TimeSyncManager(
            timeFilter = timeFilter,
            sendClientTime = {
                val id = nextId++
                sent += id
                answer?.invoke(sent.size)?.let { manager.onServerTime(it, id) }
                id
            },
            suspendedTimeMicros = { suspendedUs },
        )
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun reply(offset: Long = 10_000L, rtt: Long = 4_000L): TimeMeasurement {
        receivedUs += 1_000
        return TimeMeasurement(offset, rtt, receivedUs)
    }

    private fun TestScope.startAndRun() {
        manager.start(this)
        runCurrent()
    }

    // --- Lifecycle ---

    @Test
    fun initialState_isNotRunning() {
        assertFalse(manager.isRunning)
    }

    @Test
    fun startAndStop_setRunning() = runTest {
        manager.start(this)
        assertTrue(manager.isRunning)
        manager.stop()
        assertFalse(manager.isRunning)
    }

    @Test
    fun start_whenAlreadyRunning_doesNotStartASecondLoop() = runTest {
        startAndRun()
        manager.start(this)
        runCurrent()
        assertEquals(1, sent.size)
        manager.stop()
    }

    @Test
    fun aReply_whenStopped_isDropped() {
        assertFalse(manager.onServerTime(reply(), 1L))
    }

    // --- Sequential bursts ---

    @Test
    fun theNextRequest_goesOutOnlyOnceThePreviousReplyIsIn() = runTest {
        startAndRun()
        assertEquals(1, sent.size)
        advanceTimeBy(1_000)
        assertEquals("no second request before the first reply", 1, sent.size)

        manager.onServerTime(reply(), sent.last())
        runCurrent()
        assertEquals(2, sent.size)
        manager.stop()
    }

    @Test
    fun aReplyToAnotherRequest_doesNotStandForTheOneAwaited() = runTest {
        startAndRun()
        manager.onServerTime(reply(), sent.last() + 100)
        runCurrent()
        assertEquals(1, sent.size)
        manager.stop()
    }

    @Test
    fun aValidBurst_feedsTheFilterOnceWithItsLowestMaxError() = runTest {
        answer = { n -> reply(offset = 10_000L + n, rtt = if (n == 3) 2_000L else 8_000L) }
        startAndRun()

        assertEquals("default burst", 10, sent.size)
        assertEquals(1, timeFilter.measurementCountValue)
        assertEquals("the third reply had the shortest round trip", 10_003L, timeFilter.offsetMicros)
        manager.stop()
    }

    @Test
    fun aBurstWithATimedOutReply_feedsNothing() = runTest {
        answer = { n -> if (n < 7) reply() else null }
        startAndRun()
        assertEquals(7, sent.size)

        advanceTimeBy(TimeSyncManager.REPLY_TIMEOUT_MS + 1)
        assertEquals("a burst that timed out is not valid", 0, timeFilter.measurementCountValue)
        assertEquals("the burst ended there", 7, sent.size)
        manager.stop()
    }

    @Test
    fun aBurstAfterATimeout_startsWithinTheInterval() = runTest {
        startAndRun()
        advanceTimeBy(TimeSyncManager.REPLY_TIMEOUT_MS + TimeSyncManager.INTERVAL_MS_DEFAULT + 10)
        assertEquals(2, sent.size)
        manager.stop()
    }

    @Test
    fun aLateReply_fromATimedOutBurst_isNotTakenByTheNext() = runTest {
        startAndRun()
        val timedOut = sent.last()
        advanceTimeBy(TimeSyncManager.REPLY_TIMEOUT_MS + TimeSyncManager.INTERVAL_MS_DEFAULT + 10)
        assertEquals(2, sent.size)

        manager.onServerTime(reply(), timedOut)
        runCurrent()
        assertEquals("still waiting for the reply to the second request", 2, sent.size)
        manager.stop()
    }

    @Test
    fun aRoundTripWithNoPositiveMaxError_doesNotWinTheBurst() = runTest {
        // rtt 1 us halves to a max_error of 0, which the filter skips
        answer = { n -> if (n == 1) reply(offset = 900_000L, rtt = 1L) else reply(offset = 10_000L, rtt = 4_000L) }
        startAndRun()

        assertEquals(1, timeFilter.measurementCountValue)
        assertEquals(10_000L, timeFilter.offsetMicros)
        manager.stop()
    }

    @Test
    fun everyBurst_hasAtLeastEightRequests_andBurstsStartWithinTenSeconds() = runTest {
        answer = { reply() }
        manager.start(this)
        advanceTimeBy(60_000)
        manager.stop()

        assertTrue("converged", timeFilter.isConverged)
        assertTrue(manager.testCurrentBurstCount >= TimeSyncManager.MIN_BURST_COUNT)
        assertTrue(manager.testCurrentIntervalMs <= 10_000L)
    }

    @Test
    fun stop_resetsTheBurstStrategy() = runTest {
        answer = { reply() }
        manager.start(this)
        advanceTimeBy(20_000)
        assertTrue(manager.testRttHistoryCount > 0)

        manager.stop()
        assertEquals(0, manager.testRttHistoryCount)
        assertEquals(10, manager.testCurrentBurstCount)
        assertEquals(TimeSyncManager.INTERVAL_MS_DEFAULT, manager.testCurrentIntervalMs)
    }

    // --- Deep sleep ---

    @Test
    fun aBurstThatSpansASleep_isDiscarded() = runTest {
        // Only the first burst is answered: the bursts after the sleep time out
        answer = { n -> if (n == 5) { suspendedUs += 5_000_000L }; if (n <= 10) reply() else null }
        startAndRun()

        assertEquals("started over, without this burst", 0, timeFilter.measurementCountValue)
        manager.stop()
    }

    @Test
    fun aSleepBetweenBursts_startsSyncOverWithTheNextBurst() = runTest {
        answer = { reply(offset = 10_000L) }
        startAndRun()
        assertEquals(1, timeFilter.measurementCountValue)

        suspendedUs += 5_000_000L
        // Only the next burst is answered: those after it time out
        answer = { n -> if (n <= 20) reply(offset = 5_010_000L) else null }
        advanceTimeBy(TimeSyncManager.INTERVAL_MS_DEFAULT + 10)

        assertEquals("started over, with this burst as its first measurement", 1, timeFilter.measurementCountValue)
        assertEquals(5_010_000L, timeFilter.offsetMicros)
        manager.stop()
    }

    @Test
    fun aSleepIsNoticedOnTheFrameThatEndsIt() = runTest {
        answer = { reply() }
        startAndRun()
        timeFilter.addMeasurement(10_000L, 2_000L, receivedUs + 1_000_000L)
        assertTrue(timeFilter.isReady)
        answer = null
        val before = sent.size
        suspendedUs += 5_000_000L  // a server frame wakes the device

        manager.checkForSleep()

        assertFalse("the estimate from before the sleep must not translate this frame", timeFilter.isReady)
        runCurrent()
        assertTrue("sync starts over without waiting the interval", sent.size > before)
        manager.stop()
    }

    @Test
    fun aSleep_burstsAtOnceUntilConverged() = runTest {
        var trueOffsetUs = 10_000L
        answer = { reply(offset = trueOffsetUs) }
        manager.start(this)
        advanceTimeBy(20_000)
        assertTrue(timeFilter.isConverged)

        suspendedUs += 5_000_000L
        trueOffsetUs += 5_000_000L
        manager.checkForSleep()
        runCurrent()
        manager.stop()

        // Replies come at once here, so the bursts after the sleep run back
        // to back with no wait at all
        assertTrue(timeFilter.isConverged)
        assertEquals(5_010_000L, timeFilter.offsetMicros)
    }
}
