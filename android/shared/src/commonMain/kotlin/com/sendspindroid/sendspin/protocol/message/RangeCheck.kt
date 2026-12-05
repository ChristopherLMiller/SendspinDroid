package com.sendspindroid.sendspin.protocol.message

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * `messaging.md#out-of-range-values`: "A field value in a recognized message
 * that is outside the fixed range or length limit its definition gives is a
 * protocol error: the receiver MUST close the connection."
 *
 * The limits of the fields a server sends this client. A field of the wrong
 * type is not out of range and is left to the message's own parser; only a
 * value the definition bounds is checked here.
 */
object RangeCheck {

    const val NAME_MAX_BYTES = 64
    const val LANGUAGE_TAG_MAX_BYTES = 35
    const val LANGUAGES_MAX = 8
    const val METADATA_TEXT_MAX_BYTES = 255
    const val ARTWORK_URL_MAX_BYTES = 2048
    const val OUTPUT_DELAY_MAX_MS = 5000L
    private const val GROUP_ID_LENGTH = 43

    private val BASE64URL = Regex("[A-Za-z0-9_-]+")
    private val METADATA_TEXT = listOf("title", "artist", "album_artist", "album")
    private val COLORS = listOf("background_dark", "background_light", "primary", "accent", "on_dark", "on_light")

    /** Why the message of [type] with [payload] is out of range, or null if it is not. */
    fun violation(type: String, payload: JsonObject?): String? {
        payload ?: return null
        return when (type) {
            "server/hello" -> serverHello(payload)
            "group/update" -> groupUpdate(payload)
            "server/state" -> serverState(payload)
            "server/command" -> serverCommand(payload)
            else -> null
        }
    }

    private fun serverHello(p: JsonObject): String? {
        tooLong(p, "name", NAME_MAX_BYTES)?.let { return "server/hello $it" }
        val languages = p["languages"] as? JsonArray ?: return null
        if (languages.size !in 1..LANGUAGES_MAX) {
            return "server/hello languages has ${languages.size} tags, not 1-$LANGUAGES_MAX"
        }
        for (tag in languages) {
            val text = tag.stringOrNull() ?: continue
            if (text.utf8Size() > LANGUAGE_TAG_MAX_BYTES) {
                return "server/hello language tag over $LANGUAGE_TAG_MAX_BYTES bytes"
            }
        }
        return null
    }

    private fun groupUpdate(p: JsonObject): String? {
        // "A value that is not 43 base64url characters is a protocol error"
        p["group_id"]?.stringOrNull()?.let { id ->
            if (id.length != GROUP_ID_LENGTH || !BASE64URL.matches(id)) {
                return "group/update group_id is not 43 base64url characters"
            }
        }
        return tooLong(p, "group_name", NAME_MAX_BYTES)?.let { "group/update $it" }
    }

    private fun serverState(p: JsonObject): String? {
        (p["metadata"] as? JsonObject)?.let { m ->
            for (field in METADATA_TEXT) {
                tooLong(m, field, METADATA_TEXT_MAX_BYTES)?.let { return "metadata $it" }
            }
            tooLong(m, "artwork_url", ARTWORK_URL_MAX_BYTES)?.let { return "metadata $it" }
        }
        (p["controller"] as? JsonObject)?.let { c ->
            outOfRange(c, "volume", 0, 100)?.let { return "controller $it" }
        }
        (p["color"] as? JsonObject)?.let { c ->
            for (field in COLORS) {
                val rgb = c[field] as? JsonArray ?: continue
                if (rgb.any { v -> v.longOrNull()?.let { it !in 0..255 } == true }) {
                    return "color $field has a value outside 0-255"
                }
            }
        }
        return null
    }

    private fun serverCommand(p: JsonObject): String? {
        (p["player"] as? JsonObject)?.let { c ->
            outOfRange(c, "volume", 0, 100)?.let { return "player command $it" }
            outOfRange(c, "output_delay_ms", 0, OUTPUT_DELAY_MAX_MS)?.let { return "player command $it" }
        }
        (p["client"] as? JsonObject)?.let { c ->
            tooLong(c, "name", NAME_MAX_BYTES)?.let { return "client command $it" }
        }
        return null
    }

    private fun tooLong(o: JsonObject, field: String, maxBytes: Int): String? {
        val text = o[field]?.stringOrNull() ?: return null
        val bytes = text.utf8Size()
        return if (bytes > maxBytes) "$field is $bytes bytes, over $maxBytes" else null
    }

    private fun outOfRange(o: JsonObject, field: String, min: Long, max: Long): String? {
        val value = o[field]?.longOrNull() ?: return null
        return if (value !in min..max) "$field $value is outside $min-$max" else null
    }

    private fun JsonElement.stringOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonElement.longOrNull(): Long? =
        (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

    private fun String.utf8Size(): Int = encodeToByteArray().size
}
