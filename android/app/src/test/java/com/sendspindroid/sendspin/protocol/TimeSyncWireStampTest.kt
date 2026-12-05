package com.sendspindroid.sendspin.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The clock-sync round trip is measured between the moment a `client/time`
 * leaves and the moment its `server/time` arrives. Anything the client does on
 * its own side of those two moments (queueing, encrypting, decrypting,
 * parsing) would otherwise be counted as network delay, and half of it as
 * measurement uncertainty.
 */
class TimeSyncWireStampTest {

    private lateinit var handler: TestProtocolHandler

    private val activate = """{"type":"server/activate","payload":{"activities":[],""" +
        """"active_roles":["player@v1"]}}"""

    @Before
    fun setUp() {
        handler = TestProtocolHandler()
        handler.setHandshakeCompleteForTest()
        handler.handleTextMessageForTest(activate)
        handler.sentMessages.clear()
    }

    private fun nowMicros() = System.nanoTime() / 1000

    /** A `server/time` frame as the transport delivers it: `[0][json]` on the plaintext channel. */
    private fun deliverServerTime(id: Long, serverMicros: Long) {
        val json = """{"type":"server/time","payload":{"client_transmitted":$id,""" +
            """"server_received":$serverMicros,"server_transmitted":$serverMicros}}"""
        handler.handleBinaryMessageForTest(byteArrayOf(0) + json.encodeToByteArray())
    }

    private fun sentClientTimeId(): Long =
        Json.parseToJsonElement(handler.sentMessages.last { "client/time" in it })
            .jsonObject["payload"]!!.jsonObject["client_transmitted"]!!.jsonPrimitive.long

    @Test
    fun `the round trip starts when the frame leaves, not when the message was built`() {
        handler.holdWrites = true
        handler.startTimeSyncForTest()
        val filter = handler.exposedTimeFilter()

        // A burst sends each request once the previous reply is in, so each
        // one is held, released and answered in turn until the burst is done.
        repeat(20) {
            if (filter.measurementCountValue > 0) return@repeat
            assertEquals("the frame is waiting in the send queue", 1, handler.heldWrites.size)
            // The time the message spends queued behind other sends.
            Thread.sleep(60)
            handler.heldWrites.removeAt(0).invoke()
            // A server that answers at once: the round trip is only the time
            // from the frame leaving to the reply being handled.
            deliverServerTime(sentClientTimeId(), serverMicros = 0)
            handler.testScheduler.runCurrent()
        }

        assertEquals(1, filter.measurementCountValue)
        // max_error is half the round trip: measured from when the message
        // was built, the 60 ms queued would make it 30 ms
        assertTrue("max_error ${filter.errorMicros}us", filter.errorMicros < 10_000)
    }

    @Test
    fun `a reply to no request of ours is not measured`() {
        handler.startTimeSyncForTest()
        deliverServerTime(nowMicros(), serverMicros = 0)
        handler.testScheduler.runCurrent()

        assertEquals(0, handler.exposedTimeFilter().measurementCountValue)
    }
}
