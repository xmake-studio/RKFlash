package ru.rkflash.core

/** Загрузчик (MiniLoaderAll.bin): код для режима Maskrom (471/472) и блоки для записи в память (IDB). */
class Loader private constructor(private val b: ByteArray) {
    class Entry(val name: String, val offset: Int, val size: Int, val delayMs: Int)

    val version: String
    val chip: String
    val boot471: List<Entry>
    val boot472: List<Entry>
    val flash: List<Entry>
    /** В новых загрузчиках шифрование RC4 отключено — перед записью блоки нужно расшифровать. */
    private val rc4Off = b.u8(0x2C) != 0
    /** Новые чипы ждут нули вместо CRC после блоков 471/472. */
    val crcOff = b.u8(0x2E) != 0

    init {
        val v = b.u32le(6)
        version = "%x.%02x".format((v shr 8) and 0xFF, v and 0xFF)
        chip = chipTag(b, 0x15)
        fun table(at: Int): List<Entry> {
            val count = b.u8(at); val off = b.u32le(at + 1).toInt(); val step = b.u8(at + 5)
            return List(count) { i ->
                val e = off + i * step
                Entry(b.utf16(e + 5, 20), b.u32le(e + 45).toInt(), b.u32le(e + 49).toInt(), b.u32le(e + 53).toInt())
                    .also { if (it.offset < 0 || it.size < 0 || it.offset.toLong() + it.size > b.size) throw bad() }
            }
        }
        boot471 = table(0x19); boot472 = table(0x1F); flash = table(0x25)
    }

    fun data(e: Entry): ByteArray = b.copyOfRange(e.offset, e.offset + e.size)

    /** true, если загрузчик нового формата (RK356x, RK3588, RK3576, RK3528…) и его можно записать целиком. */
    val hasNewIdb get() = flash.any { it.name == "FlashHead" }

    /** Образ IDB: сначала FlashHead, затем остальные блоки по порядку, каждый дополнен до 2 КБ. */
    fun buildIdb(): ByteArray {
        val head = flash.first { it.name == "FlashHead" }
        val parts = (listOf(head) + flash.filter { it !== head }).map { e ->
            data(e).copyOf(ceilDiv(e.size.toLong(), 2048).toInt() * 2048).also { if (rc4Off) RkRc4.sectors(it) }
        }
        val out = ByteArray(parts.sumOf { it.size })
        var o = 0
        for (p in parts) { p.copyInto(out, o); o += p.size }
        val tag = out.ascii(0, 4)
        if (tag != "RKNS" && tag != "RKSS") throw RkException("Загрузчик в прошивке повреждён (нет метки RKNS)", "Скачайте прошивку заново.")
        return out
    }

    companion object {
        private fun bad() = RkException("Файл загрузчика повреждён", "Нужен файл MiniLoaderAll.bin или rkXXXX_spl_loader.bin от вашего чипа.")

        fun parse(data: ByteArray): Loader {
            if (data.size < 0x70) throw bad()
            val tag = data.ascii(0, 4)
            if (tag != "LDR " && tag != "BOOT") throw bad()
            if (RkCrc32.of(data, 0, data.size - 4) != data.u32le(data.size - 4))
                throw RkException("Контрольная сумма загрузчика не совпала", "Файл повреждён, скачайте его заново.")
            return try { Loader(data) } catch (e: IndexOutOfBoundsException) { throw bad() }
        }

        fun parse(src: Source): Loader {
            if (src.size !in 0x70..64L * 1024 * 1024) throw bad()
            return parse(src.bytes(0, src.size.toInt()))
        }
    }
}

/** Код чипа хранится задом наперёд: «6753» → «3576». */
internal fun chipTag(b: ByteArray, o: Int): String {
    val raw = b.copyOfRange(o, o + 4)
    return if (raw.all { it in 0x30..0x5A }) String(raw.reversedArray(), Charsets.US_ASCII) else ""
}
