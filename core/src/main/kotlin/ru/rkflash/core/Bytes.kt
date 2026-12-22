package ru.rkflash.core

const val SECTOR = 512

/** Ошибка с текстом для пользователя: что случилось ([message]) и что с этим делать ([hint]). */
class RkException(message: String, val hint: String? = null, cause: Throwable? = null) : Exception(message, cause)

class CancelledException : Exception("Отменено пользователем")

internal fun ByteArray.u8(o: Int) = this[o].toInt() and 0xFF
internal fun ByteArray.u16le(o: Int) = u8(o) or (u8(o + 1) shl 8)
internal fun ByteArray.u16be(o: Int) = (u8(o) shl 8) or u8(o + 1)
internal fun ByteArray.u32le(o: Int): Long = (u16le(o).toLong()) or (u16le(o + 2).toLong() shl 16)
internal fun ByteArray.u64le(o: Int): Long = u32le(o) or (u32le(o + 4) shl 32)

internal fun ByteArray.put16le(o: Int, v: Int) { this[o] = v.toByte(); this[o + 1] = (v shr 8).toByte() }
internal fun ByteArray.put32le(o: Int, v: Long) { for (i in 0..3) this[o + i] = (v shr (8 * i)).toByte() }
internal fun ByteArray.put64le(o: Int, v: Long) { for (i in 0..7) this[o + i] = (v shr (8 * i)).toByte() }
internal fun ByteArray.put32be(o: Int, v: Long) { for (i in 0..3) this[o + i] = (v shr (24 - 8 * i)).toByte() }
internal fun ByteArray.put16be(o: Int, v: Int) { this[o] = (v shr 8).toByte(); this[o + 1] = v.toByte() }

internal fun ByteArray.ascii(o: Int, max: Int): String {
    var n = 0
    while (n < max && this[o + n] != 0.toByte()) n++
    return String(this, o, n, Charsets.UTF_8)
}

internal fun ByteArray.utf16(o: Int, chars: Int): String =
    String(this, o, chars * 2, Charsets.UTF_16LE).substringBefore('\u0000')

fun Long.hex() = "0x%X".format(this)
internal fun ceilDiv(a: Long, b: Long) = (a + b - 1) / b

/** CRC-16/CCITT (init 0xFFFF), ею завершаются блоки 471/472. */
internal fun crc16(data: ByteArray, len: Int): Int {
    var crc = 0xFFFF
    for (i in 0 until len) {
        crc = crc xor (data.u8(i) shl 8)
        repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
    }
    return crc
}

/** CRC-32 Rockchip: полином 0x04C10DB7 (не опечатка), начальное значение 0, без отражения. */
internal object RkCrc32 {
    private val table = IntArray(256) { n ->
        var c = n shl 24
        repeat(8) { c = if (c < 0) (c shl 1) xor 0x04C10DB7 else c shl 1 }
        c
    }
    fun of(data: ByteArray, from: Int = 0, to: Int = data.size): Long {
        var c = 0
        for (i in from until to) c = (c shl 8) xor table[(c ushr 24) xor data.u8(i)]
        return c.toLong() and 0xFFFFFFFFL
    }
}

/** RC4 с фиксированным ключом Rockchip; ключевой поток начинается заново в каждом секторе. */
internal object RkRc4 {
    private val key = byteArrayOf(124, 78, 3, 4, 85, 5, 9, 7, 45, 44, 123, 56, 23, 13, 23, 17)
    private val stream = ByteArray(SECTOR).also { out ->
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0..255) { j = (j + s[i] + key[i % 16]) and 255; val t = s[i]; s[i] = s[j]; s[j] = t }
        var a = 0; j = 0
        for (n in out.indices) {
            a = (a + 1) and 255; j = (j + s[a]) and 255
            val t = s[a]; s[a] = s[j]; s[j] = t
            out[n] = s[(s[a] + s[j]) and 255].toByte()
        }
    }
    fun sectors(data: ByteArray) {
        for (i in data.indices) data[i] = (data[i].toInt() xor stream[i % SECTOR].toInt()).toByte()
    }
}
