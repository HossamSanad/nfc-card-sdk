package io.github.hossamsanad.cardkit

private const val HEX_DIGITS = "0123456789ABCDEF"

/**
 * Formats the bytes as upper-case hexadecimal, two digits per byte.
 *
 * @param separator text placed between bytes, for example `" "` for a readable trace.
 */
public fun ByteArray.toHex(separator: String = ""): String {
    if (isEmpty()) return ""
    val out = StringBuilder(size * 2 + (size - 1) * separator.length)
    for (index in indices) {
        if (index > 0) out.append(separator)
        val value = this[index].toInt() and 0xFF
        out.append(HEX_DIGITS[value ushr 4]).append(HEX_DIGITS[value and 0x0F])
    }
    return out.toString()
}

/**
 * Parses hexadecimal text into bytes. Upper and lower case are accepted and whitespace is
 * ignored, so `"00 A4 04 00"` and `"00a40400"` give the same result.
 *
 * @throws IllegalArgumentException if a character is not a hexadecimal digit or the number of
 * digits is odd.
 */
public fun String.hexToBytes(): ByteArray {
    val digits = filterNot { it.isWhitespace() }
    require(digits.length % 2 == 0) { "hex text has an odd number of digits (${digits.length})" }
    return ByteArray(digits.length / 2) { index ->
        val high = digitValue(digits[2 * index])
        val low = digitValue(digits[2 * index + 1])
        ((high shl 4) or low).toByte()
    }
}

private fun digitValue(char: Char): Int = when (char) {
    in '0'..'9' -> char - '0'
    in 'a'..'f' -> char - 'a' + 10
    in 'A'..'F' -> char - 'A' + 10
    else -> throw IllegalArgumentException("not a hexadecimal digit: '$char'")
}
