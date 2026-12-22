package ru.rkflash.core

import java.io.Closeable
import java.security.MessageDigest

/** Прошивка update.img (контейнер RKFW с архивом RKAF внутри либо просто RKAF). */
class Firmware private constructor(
    private val src: Source,
    val version: String,
    val built: String,
    val chip: String,
    val model: String,
    val loader: Loader?,
    val items: List<Item>,
    val parameter: Parameter?,
    private val md5At: Long?,
) : Closeable by src {
    /** [lba] == null — служебный файл архива, на устройство не пишется. [partSectors] == null — до конца памяти. */
    class Item(val name: String, val file: String, val lba: Long?, val partSectors: Long?, val offset: Long, val size: Long)

    val fileName get() = src.name
    val fileSize get() = src.size
    /** Прошивки с env вместо parameter: загрузчик и таблица разделов лежат в них обычными образами. */
    val isEnv = items.any { it.name == "env" && it.lba == 0L }
    val flashItems get() = items.filter { it.lba != null && it.size > 0 && it.name != "parameter" }

    fun open(item: Item): Source = SliceSource(src, item.offset, item.size, item.file)

    val hasChecksum get() = md5At != null

    /** Полная проверка файла по MD5 из его хвоста. */
    fun verifyChecksum(cancelled: () -> Boolean, progress: (Float) -> Unit): Boolean {
        val end = md5At ?: return true
        val md = MessageDigest.getInstance("MD5")
        val buf = ByteArray(4 shl 20)
        var p = 0L
        while (p < end) {
            if (cancelled()) throw CancelledException()
            val n = minOf(buf.size.toLong(), end - p).toInt()
            src.read(p, buf, 0, n); md.update(buf, 0, n); p += n
            progress(p.toFloat() / end)
        }
        return md.digest().joinToString("") { "%02x".format(it) } == src.bytes(end, 32).toString(Charsets.US_ASCII).lowercase()
    }

    companion object {
        private const val ITEM = 0x70

        fun open(src: Source): Firmware = try { parse(src) } catch (e: IndexOutOfBoundsException) { throw notFirmware(src) }

        private fun notFirmware(src: Source) = RkException(
            "«${src.name}» — не прошивка Rockchip",
            "Нужен файл update.img. Отдельные образы разделов (boot.img, rootfs.img…) прошиваются на вкладке «Разделы».",
        )

        private fun parse(src: Source): Firmware {
            if (src.size < 0x800) throw notFirmware(src)
            val h = src.bytes(0, 0x66)
            return when (h.ascii(0, 4)) {
                "RKFW" -> {
                    val v = h.u32le(6)
                    val bootAt = h.u32le(0x19); val bootSize = h.u32le(0x1D)
                    val fwAt = h.u32le(0x21)
                    var fwSize = h.u32le(0x25)
                    if (h.ascii(0x39, 2) == "HI") fwSize += h.u32le(0x3B) shl 32
                    if (fwAt + fwSize > src.size) throw RkException(
                        "Файл прошивки неполный: ${src.size} байт вместо ${fwAt + fwSize}", "Скачайте или скопируйте файл заново.")
                    if (bootSize !in 0x70..(64L shl 20)) throw notFirmware(src)
                    val loader = Loader.parse(SliceSource(src, bootAt, bootSize, "MiniLoaderAll.bin"))
                    // Размер старых образов больше 4 ГБ в заголовке обрезан, поэтому MD5 ищем в самом хвосте файла.
                    val tail = src.bytes(src.size - 32, 32)
                    val md5 = (src.size - 32).takeIf { tail.all { c -> c.toInt().toChar().let { x -> x in '0'..'9' || x in 'a'..'f' || x in 'A'..'F' } } }
                    archive(src, fwAt, loader, chipTag(h, 0x15), "%d.%d.%d".format(v shr 24, (v shr 16) and 0xFF, v and 0xFFFF),
                        "%02d.%02d.%04d %02d:%02d".format(h.u8(17), h.u8(16), h.u16le(14), h.u8(18), h.u8(19)), md5)
                }
                "RKAF" -> archive(src, 0, null, "", null, "", null)
                else -> throw notFirmware(src)
            }
        }

        private fun archive(src: Source, at: Long, boot: Loader?, chip: String, ver: String?, built: String, md5: Long?): Firmware {
            val h = src.bytes(at, 0x8C)
            if (h.ascii(0, 4) != "RKAF") throw notFirmware(src)
            val count = h.u32le(0x88).toInt()
            if (count !in 1..64) throw notFirmware(src)
            val t = src.bytes(at + 0x8C, count * ITEM)
            val items = List(count) { i ->
                val o = i * ITEM
                // Старшие 32 бита смещения и размера спрятаны в хвосте имени файла под меткой 'H'.
                val posHi = if (t.u8(o + 0x52) == 'H'.code) t.u32le(o + 0x53) else 0
                val sizeHi = if (t.u8(o + 0x57) == 'H'.code) t.u32le(o + 0x58) else 0
                val item = Item(
                    name = t.ascii(o, 32), file = t.ascii(o + 32, 50),
                    lba = t.u32le(o + 0x64).takeIf { it != 0xFFFFFFFFL },
                    partSectors = t.u32le(o + 0x5C).takeIf { it != 0xFFFFFFFFL && it != 0L },
                    offset = at + t.u32le(o + 0x60) + (posHi shl 32), size = t.u32le(o + 0x6C) + (sizeHi shl 32),
                )
                if (item.offset + item.size > src.size) throw RkException("Файл прошивки неполный: нет данных раздела «${item.name}»", "Скачайте или скопируйте файл заново.")
                item
            }
            fun load(name: String) = items.firstOrNull { it.name == name && it.size in 1..(64L shl 20) }?.let { SliceSource(src, it.offset, it.size, it.file) }
            val v = h.u32le(0x84)
            return Firmware(
                src, ver ?: "%d.%d.%d".format(v shr 24, (v shr 16) and 0xFF, v and 0xFFFF), built,
                chip.ifEmpty { boot?.chip ?: "" }, h.ascii(8, 0x1D).trim(),
                boot ?: load("bootloader")?.let { Loader.parse(it) }, items,
                load("parameter")?.let { Parameter.parse(it.bytes(0, it.size.toInt())) }, md5,
            )
        }
    }
}
