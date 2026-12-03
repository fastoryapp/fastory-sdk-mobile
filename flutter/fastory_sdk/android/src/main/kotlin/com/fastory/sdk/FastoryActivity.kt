package com.fastory.sdk

import org.json.JSONObject
import org.json.JSONTokener
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.util.Locale

/**
 * Why [Fastory.trackActivity] refused a call (SPEC § 14.1), as its machine-readable [code]:
 * `fan_not_identified`, `invalid_activity_type` or `invalid_activity_metadata`. A call made before
 * [Fastory.configure] throws `IllegalStateException` instead, as [Fastory.openGames] does.
 */
public class FastoryActivityException(public val code: String) : Exception(code) {
    internal companion object {
        const val FAN_NOT_IDENTIFIED = "fan_not_identified"
        const val INVALID_TYPE = "invalid_activity_type"
        const val INVALID_METADATA = "invalid_activity_metadata"
    }
}

/** Why an activity left the queue without a star (SPEC § 14.4). A closed list. */
public enum class FastoryActivityNotCreditedReason(internal val wireName: String) {
    /** Recorded with no star: the fan reached today's cap for this type. */
    TYPE_CAP_REACHED("type_cap_reached"),

    /** Recorded with no star: the fan reached today's cap on activities sent by the SDK. */
    SDK_CAP_REACHED("sdk_cap_reached"),

    /** Recorded with no star: the workspace has no season in progress to credit. */
    NO_CURRENT_SEASON("no_current_season"),

    /** Refused for good by the server; [FastoryActivityNotCredited.code] carries its code when it named one. */
    REJECTED("rejected"),

    /** Never sent: it was the oldest activity of a full queue when another was accepted. */
    QUEUE_FULL("queue_full"),

    /** Never sent: it waited more than 7 days. */
    EXPIRED("expired"),
    ;

    internal companion object {
        fun fromWireName(value: String?): FastoryActivityNotCreditedReason? =
            entries.firstOrNull { it.wireName == value }
    }
}

/**
 * The `activityNotCredited` event's payload (SPEC § 14.4): the activity's type and metadata as the
 * queue holds them — after a round trip through JSON when the activity was read back from storage,
 * so key order and number types may differ from what was passed — why it earned no star, and the
 * server's code, which is null for every reason but [FastoryActivityNotCreditedReason.REJECTED].
 */
public data class FastoryActivityNotCredited(
    val activityType: String,
    val metadata: Map<String, Any?>,
    val reason: FastoryActivityNotCreditedReason,
    val code: String? = null,
)

/** The numbers and the call rules of SPEC § 14.1 to § 14.3. */
internal object FastoryActivityRules {
    const val TYPE_MAX_UTF16_UNITS = 255
    const val METADATA_MAX_BYTES = 4_096
    const val QUEUE_MAX_ACTIVITIES = 100
    const val QUEUE_MAX_AGE_MS = 604_800_000L
    const val REQUEST_TIMEOUT_MS = 15_000L
    const val FIRST_RETRY_DELAY_MS = 30_000L
    const val RETRY_FACTOR = 2
    const val MAX_RETRY_DELAY_MS = 900_000L
    const val RETRY_JITTER = 0.2

    /**
     * Not blank in Unicode's `White_Space` sense — which is neither Kotlin's `isBlank` nor Java's
     * `isWhitespace`: U+001F is not blank, U+0085 is — at most 255 UTF-16 code units, and free of
     * U+0000 and of unpaired surrogates, which the server cannot store.
     */
    fun isValidType(type: String): Boolean =
        type.length in 1..TYPE_MAX_UTF16_UNITS &&
            !type.all(::isWhiteSpace) &&
            FastoryCanonicalJson.isStorable(type)

    /** The metadata's canonical JSON text when it is accepted, null when it is refused. */
    fun canonicalMetadata(metadata: Any?): String? =
        if (metadata is Map<*, *>) FastoryCanonicalJson.write(metadata, METADATA_MAX_BYTES) else null

    fun nominalRetryDelayMs(failuresInARow: Int): Long {
        var delay = FIRST_RETRY_DELAY_MS
        repeat((failuresInARow - 1).coerceAtLeast(0)) {
            delay = (delay * RETRY_FACTOR).coerceAtMost(MAX_RETRY_DELAY_MS)
        }
        return delay.coerceAtMost(MAX_RETRY_DELAY_MS)
    }

    /** [random] in [0, 1) spreads the nominal delay over ±[RETRY_JITTER]. */
    fun drawnRetryDelayMs(nominalMs: Long, random: Double): Long =
        (nominalMs * (1 + RETRY_JITTER * (2 * random - 1))).toLong()

    private fun isWhiteSpace(c: Char): Boolean = when (c) {
        in '\u0009'..'\u000d', ' ', '\u0085', ' ', ' ', in ' '..' ',
        ' ', ' ', ' ', ' ', '　',
        -> true
        else -> false
    }
}

/**
 * The text ECMAScript's `JSON.stringify` writes, which is what SPEC § 14.1 measures metadata by and
 * what the request carries — never the platform encoder's, which writes `/` as `\/` and `1e7` as
 * `1.0E7`, so the same metadata would be accepted on one platform and refused on another.
 */
internal object FastoryCanonicalJson {

    /**
     * Writes [value] as long as it stays within [maxBytes] of UTF-8; null when it is refused. A
     * value that holds itself is refused as JSON cannot carry it, and a nesting too deep for the
     * caller's stack is refused rather than thrown.
     */
    fun write(value: Map<*, *>, maxBytes: Int): String? {
        val writer = Writer(maxBytes)
        return try {
            if (writer.value(value)) writer.text() else null
        } catch (_: StackOverflowError) {
            null
        }
    }

    fun string(value: String): String = StringBuilder().also { appendString(it, value) }.toString()

    /** Free of U+0000 and of unpaired surrogates. */
    fun isStorable(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val c = value[index]
            when {
                c == '\u0000' -> return false
                Character.isHighSurrogate(c) -> {
                    if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) return false
                    index++
                }
                Character.isLowSurrogate(c) -> return false
            }
            index++
        }
        return true
    }

    /** ECMAScript's `Number::toString` for a finite [value]: the shortest digits that read back as it. */
    fun number(value: Double): String {
        if (value == 0.0) return "0"
        if (value < 0) return "-" + number(-value)
        val (digits, exponent) = shortestDigits(value)
        val k = digits.length
        val n = exponent + 1
        return when {
            n in k..21 -> digits + "0".repeat(n - k)
            n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
            n in -5..0 -> "0." + "0".repeat(-n) + digits
            else -> {
                val sign = if (n - 1 < 0) "-" else "+"
                val mantissa = if (k == 1) digits else digits[0] + "." + digits.substring(1)
                mantissa + "e" + sign + Math.abs(n - 1)
            }
        }
    }

    /**
     * The fewest significant digits that read back as [value], and the decimal exponent of the
     * first. Rounded from the exact binary value, ties to even, so that among candidates of the same
     * length the closest wins, as ECMAScript requires.
     */
    private fun shortestDigits(value: Double): Pair<String, Int> {
        val exact = BigDecimal(value)
        for (precision in 1..17) {
            val rounded = exact.round(MathContext(precision, RoundingMode.HALF_EVEN))
            if (rounded.toDouble() != value) continue
            val stripped = rounded.stripTrailingZeros()
            val digits = stripped.unscaledValue().toString()
            return digits to digits.length - 1 - stripped.scale()
        }
        error("no round trip for $value")
    }

    private fun appendString(out: StringBuilder, value: String) {
        out.append('"')
        for (c in value) {
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\b' -> out.append("\\b")
                c == '\u000c' -> out.append("\\f")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append(String.format(Locale.ROOT, "\\u%04x", c.code))
                else -> out.append(c)
            }
        }
        out.append('"')
    }

    /**
     * Counts UTF-8 bytes as it writes and gives up past the bound, so a value nested in itself is
     * refused by its size rather than written forever.
     */
    private class Writer(private val maxBytes: Int) {
        private val out = StringBuilder()
        private var bytes = 0
        private val open = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())

        fun text(): String = out.toString()

        /** Every character is a byte at least, so a string longer than what is left cannot fit. */
        private fun fits(text: String): Boolean = text.length <= maxBytes - bytes

        fun value(value: Any?): Boolean = when (value) {
            null -> raw("null")
            is String -> fits(value) && FastoryCanonicalJson.isStorable(value) && string(value)
            is Boolean -> raw(value.toString())
            is Double -> value.isFinite() && raw(number(value))
            is Float -> value.isFinite() && raw(number(value.toDouble()))
            is Int, is Long, is Short, is Byte -> raw(number((value as Number).toDouble()))
            is Map<*, *> -> nested(value) { obj(value) }
            is List<*> -> nested(value) { array(value) }
            is Array<*> -> nested(value) { array(value.asList()) }
            else -> false
        }

        private fun nested(container: Any, write: () -> Boolean): Boolean {
            if (!open.add(container)) return false
            val written = write()
            open.remove(container)
            return written
        }

        private fun obj(map: Map<*, *>): Boolean {
            if (!raw("{")) return false
            var first = true
            for ((key, entry) in map) {
                if (key !is String || !fits(key) || !FastoryCanonicalJson.isStorable(key)) return false
                if (key == "__proto__") return false
                if (key == "constructor" && entry is Map<*, *> && entry.containsKey("prototype")) return false
                if (!first && !raw(",")) return false
                first = false
                if (!string(key) || !raw(":") || !value(entry)) return false
            }
            return raw("}")
        }

        private fun array(list: List<*>): Boolean {
            if (!raw("[")) return false
            list.forEachIndexed { index, entry ->
                if (index > 0 && !raw(",")) return false
                if (!value(entry)) return false
            }
            return raw("]")
        }

        private fun string(value: String): Boolean {
            val start = out.length
            appendString(out, value)
            return counted(start)
        }

        private fun raw(text: String): Boolean {
            val start = out.length
            out.append(text)
            return counted(start)
        }

        private fun counted(start: Int): Boolean {
            for (index in start until out.length) {
                val c = out[index]
                bytes += when {
                    c.code < 0x80 -> 1
                    c.code < 0x800 -> 2
                    Character.isHighSurrogate(c) -> 4
                    Character.isLowSurrogate(c) -> 0
                    else -> 3
                }
            }
            return bytes <= maxBytes
        }
    }
}

/** Reads an answer to `POST /sdk/activities` into the one row of SPEC § 14.3 it falls in. */
internal object FastoryActivityAnswers {
    enum class Row(val wireName: String) {
        CREDITED("credited"),
        CREDITED_ZERO("credited 0"),
        SESSION_EXPIRED("session expired"),
        RATE_LIMITED("rate limited"),
        SERVER_ERROR("server error"),
        NETWORK_ERROR("network error"),
        REFUSED("refused"),
    }

    data class Verdict(
        val row: Row,
        val leaves: Boolean,
        val notCredited: FastoryActivityNotCreditedReason?,
        val code: String?,
        val attemptContinues: Boolean,
        val renewsSession: Boolean,
        val holdsTriggers: Boolean,
    )

    /**
     * [httpStatus] is null when no answer arrived. [afterRenewal] is whether the request was the
     * first sent after a renewal a `401` asked for: a second `401` then asks for none, and is paced
     * like a `5xx`.
     */
    fun classify(httpStatus: Int?, body: String?, sentId: String, afterRenewal: Boolean): Verdict {
        val status = httpStatus ?: return networkError()
        return when {
            status == 200 || status == 201 -> recorded(body, sentId) ?: networkError()
            status == 401 -> Verdict(
                Row.SESSION_EXPIRED, leaves = false, notCredited = null, code = null,
                attemptContinues = false, renewsSession = !afterRenewal, holdsTriggers = afterRenewal,
            )
            status == 429 -> held(Row.RATE_LIMITED)
            status in 500..599 -> held(Row.SERVER_ERROR)
            status == 404 || status == 405 || status == 408 -> networkError()
            status in 400..499 -> refused(body) ?: networkError()
            else -> networkError()
        }
    }

    private fun recorded(body: String?, sentId: String): Verdict? {
        val json = parseObject(body) ?: return null
        if ((json.opt("id") as? String) != sentId) return null
        val stars = nonNegativeInteger(json.opt("stars")) ?: return null
        val reason = when (val raw = json.opt("reason")) {
            null, JSONObject.NULL -> null
            is String -> raw
            else -> return null
        }
        if (stars > 0) {
            return Verdict(Row.CREDITED, leaves = true, notCredited = null, code = null,
                attemptContinues = true, renewsSession = false, holdsTriggers = false)
        }
        val named = FastoryActivityNotCreditedReason.fromWireName(reason)?.takeIf { it in SERVER_CAPS }
        return Verdict(
            Row.CREDITED_ZERO, leaves = true,
            notCredited = named ?: FastoryActivityNotCreditedReason.REJECTED,
            code = if (named == null) reason else null,
            attemptContinues = true, renewsSession = false, holdsTriggers = false,
        )
    }

    private fun refused(body: String?): Verdict? {
        val json = parseObject(body) ?: return null
        if (json.opt("statusCode") !is Number) return null
        return Verdict(
            Row.REFUSED, leaves = true,
            notCredited = FastoryActivityNotCreditedReason.REJECTED,
            code = json.opt("code") as? String,
            attemptContinues = true, renewsSession = false, holdsTriggers = false,
        )
    }

    private fun nonNegativeInteger(value: Any?): Long? = when (value) {
        is Int, is Long -> (value as Number).toLong().takeIf { it >= 0 }
        is Double -> value.takeIf { it >= 0 && it % 1.0 == 0.0 && it.isFinite() }?.toLong()
        else -> null
    }

    /** The body as one JSON object and nothing after it: trailing text is not an answer the SDK reads. */
    private fun parseObject(body: String?): JSONObject? = body?.let {
        try {
            val tokener = JSONTokener(it)
            val value = tokener.nextValue() as? JSONObject
            // Read character by character: skipping to the next token would also skip a comment.
            while (tokener.more()) {
                if (tokener.next() !in JSON_WHITESPACE) return@let null
            }
            value
        } catch (_: Exception) {
            null
        }
    }

    private fun held(row: Row) = Verdict(row, leaves = false, notCredited = null, code = null,
        attemptContinues = false, renewsSession = false, holdsTriggers = true)

    private fun networkError() = Verdict(Row.NETWORK_ERROR, leaves = false, notCredited = null, code = null,
        attemptContinues = false, renewsSession = false, holdsTriggers = false)

    private val JSON_WHITESPACE = setOf(' ', '\t', '\n', '\r')

    private val SERVER_CAPS = setOf(
        FastoryActivityNotCreditedReason.TYPE_CAP_REACHED,
        FastoryActivityNotCreditedReason.SDK_CAP_REACHED,
        FastoryActivityNotCreditedReason.NO_CURRENT_SEASON,
    )
}
