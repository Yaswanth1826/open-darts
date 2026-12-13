package com.opendarts.platform

/**
 * Text escaped like java.net.URLEncoder/URLDecoder with UTF-8, so the stored games and saved setups written by the
 * Android app before the code was shared read back unchanged: letters, digits and . - * _ stay, a space is +, everything else is %XX.
 */
object PercentCodec {
    private const val HEX = "0123456789ABCDEF"

    fun encode(text: String): String {
        val out = StringBuilder()
        for (byte in text.encodeToByteArray()) {
            val b = byte.toInt() and 0xFF
            val c = b.toChar()
            when {
                (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '.' || c == '-' || c == '*' || c == '_' -> out.append(c)
                c == ' ' -> out.append('+')
                else -> out.append('%').append(HEX[b shr 4]).append(HEX[b and 0xF])
            }
        }
        return out.toString()
    }

    /** Throws [IllegalArgumentException] on a broken escape, as URLDecoder does. */
    fun decode(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%') {
                val bytes = ArrayList<Byte>()
                while (i < text.length && text[i] == '%') {
                    require(i + 2 < text.length) { "incomplete escape" }
                    val hi = text[i + 1].digitToIntOrNull(16)
                    val lo = text[i + 2].digitToIntOrNull(16)
                    require(hi != null && lo != null) { "bad escape" }
                    bytes.add((hi * 16 + lo).toByte())
                    i += 3
                }
                out.append(bytes.toByteArray().decodeToString())
            } else {
                out.append(if (c == '+') ' ' else c)
                i++
            }
        }
        return out.toString()
    }
}
