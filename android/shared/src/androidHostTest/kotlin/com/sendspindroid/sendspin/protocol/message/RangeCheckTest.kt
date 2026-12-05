package com.sendspindroid.sendspin.protocol.message

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** `messaging.md#out-of-range-values`, for the fields a server sends. */
class RangeCheckTest {

    private fun check(type: String, payload: String) =
        RangeCheck.violation(type, Json.parseToJsonElement(payload).jsonObject)

    private val groupId = "A".repeat(43)

    @Test
    fun `values within their limits pass`() {
        assertNull(check("server/hello", """{"name":"${"n".repeat(64)}","languages":["en","ca"]}"""))
        assertNull(check("group/update", """{"group_id":"${"aZ09_-".repeat(7)}x","group_name":"Kitchen"}"""))
        assertNull(check("server/state", """{"metadata":{"title":"${"t".repeat(255)}"},"controller":{"volume":100},""" +
            """"color":{"primary":[0,128,255]}}"""))
        assertNull(check("server/command", """{"player":{"command":"set_output_delay","output_delay_ms":5000}}"""))
    }

    @Test
    fun `a group id that is not 43 base64url characters is out of range`() {
        assertNotNull(check("group/update", """{"group_id":"${groupId.dropLast(1)}"}"""))
        assertNotNull(check("group/update", """{"group_id":"${groupId.dropLast(1)}+"}"""))
        assertNull(check("group/update", """{"group_id":"$groupId"}"""))
    }

    @Test
    fun `a name is limited in UTF-8 bytes, not characters`() {
        // 33 two-byte characters: 66 bytes
        assertNotNull(check("group/update", """{"group_name":"${"é".repeat(33)}"}"""))
        assertNotNull(check("server/hello", """{"name":"${"n".repeat(65)}"}"""))
    }

    @Test
    fun `server hello languages are 1 to 8 tags of at most 35 bytes`() {
        assertNotNull(check("server/hello", """{"name":"s","languages":[]}"""))
        assertNotNull(check("server/hello", """{"name":"s","languages":[${List(9) { "\"en\"" }.joinToString(",")}]}"""))
        assertNotNull(check("server/hello", """{"name":"s","languages":["${"x".repeat(36)}"]}"""))
    }

    @Test
    fun `metadata text and artwork url caps`() {
        assertNotNull(check("server/state", """{"metadata":{"album":"${"a".repeat(256)}"}}"""))
        assertNotNull(check("server/state", """{"metadata":{"artwork_url":"${"u".repeat(2049)}"}}"""))
    }

    @Test
    fun `volumes, delays and colors out of range`() {
        assertNotNull(check("server/state", """{"controller":{"volume":101}}"""))
        assertNotNull(check("server/state", """{"color":{"accent":[0,256,0]}}"""))
        assertNotNull(check("server/command", """{"player":{"command":"volume","volume":-1}}"""))
        assertNotNull(check("server/command", """{"player":{"command":"set_output_delay","output_delay_ms":5001}}"""))
    }

    @Test
    fun `a message without bounded fields is not checked`() {
        assertNull(check("stream/start", """{"player":{"sample_rate":999999999}}"""))
    }

    @Test
    fun `a long player name goes out at 64 bytes, cut between characters`() = with(MessageBuilder) {
        val name = "\u00e9".repeat(40)  // 80 bytes
        assertEquals("\u00e9".repeat(32), name.truncateUtf8(64))
        assertEquals("ab", "ab\uD83C\uDFB5".truncateUtf8(5))  // a 4-byte emoji does not fit
        assertEquals("short", "short".truncateUtf8(64))

        val hello = buildClientHello(deviceName = name, bufferCapacity = 1, manufacturer = "m", supportedFormats = emptyList())
        val sent = Json.parseToJsonElement(hello).jsonObject["payload"]!!.jsonObject["name"]!!
        assertEquals("\"${"\u00e9".repeat(32)}\"", sent.toString())
    }
}
