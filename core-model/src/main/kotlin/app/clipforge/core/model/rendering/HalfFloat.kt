package app.clipforge.core.model.rendering

/** IEEE 754 binary16 encoding of a float, for uploading data to a filterable 16-bit GL texture. */
fun floatToHalfBits(value: Float): Short {
    val bits = value.toRawBits()
    val sign = ((bits ushr 16) and 0x8000).toInt()
    val exponent = (bits ushr 23) and 0xFF
    var mantissa = bits and 0x7FFFFF
    val biased = exponent - 127 + 15
    if (exponent == 0xFF) return (sign or 0x7C00 or if (mantissa != 0) 0x200 else 0).toShort()
    if (exponent == 0) return sign.toShort()
    if (biased >= 0x1F) return (sign or 0x7C00).toShort()
    if (biased <= 0) {
        if (biased < -10) return sign.toShort()
        mantissa = mantissa or 0x800000
        val shift = 14 - biased
        val halfSticky = (mantissa ushr (shift - 1)) and 1
        val sticky = (mantissa and ((1 shl (shift - 1)) - 1)) != 0
        var out = mantissa ushr shift
        if (halfSticky == 1 && (sticky || (out and 1) == 1)) out++
        return (sign or out).toShort()
    }
    val roundBit = (mantissa shr 12) and 1
    val sticky = (mantissa and 0xFFF) != 0
    var out = (biased shl 10) + (mantissa ushr 13)
    if (roundBit == 1 && (sticky || (out and 1) == 1)) out++
    return (sign or out).toShort()
}
