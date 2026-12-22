package ru.rkflash.core

import java.util.Random
import java.util.UUID
import java.util.zip.CRC32

/** [sectors] == null — раздел занимает всё оставшееся место. */
data class Partition(val name: String, val lba: Long, val sectors: Long?)

/** Файл parameter.txt: описание разметки устройства. */
class Parameter private constructor(val text: String) {
    class Entry(val name: String, val lba: Long, val sectors: Long?, val flags: String)

    val isGpt = Regex("""(?m)^\s*TYPE\s*:\s*GPT\s*$""").containsMatchIn(text)
    val entries: List<Entry>
    val uuids: Map<String, UUID>
    val partitions get() = entries.map { Partition(it.name, it.lba, it.sectors) }

    init {
        val mtd = Regex("""mtdparts=[^:]*:([^\r\n]*)""").find(text)?.groupValues?.get(1)
            ?: throw RkException("В файле parameter нет таблицы разделов (mtdparts)")
        entries = Regex("""(-|0[xX][0-9a-fA-F]+)@(0[xX][0-9a-fA-F]+)\(([^)]+)\)""").findAll(mtd).map { m ->
            val (size, off, label) = m.destructured
            Entry(label.substringBefore(':').trim(), off.drop(2).toLong(16), if (size == "-") null else size.drop(2).toLong(16), label.substringAfter(':', ""))
        }.toList()
        if (entries.isEmpty()) throw RkException("Таблица разделов в parameter пуста")
        uuids = Regex("""(?m)^\s*uuid:([^=\s]+)=([0-9a-fA-F-]{32,36})""").findAll(text).associate { m ->
            val x = m.groupValues[2].replace("-", "")
            if (x.length != 32) throw RkException("Неверный UUID раздела «${m.groupValues[1]}» в parameter")
            m.groupValues[1] to UUID(x.take(16).toULong(16).toLong(), x.drop(16).toULong(16).toLong())
        }
    }

    /** Двоичный вид для старых устройств без GPT: PARM + длина + текст + CRC. */
    fun toBinary(): ByteArray {
        val body = text.toByteArray()
        val out = ByteArray(body.size + 12)
        "PARM".toByteArray().copyInto(out); out.put32le(4, body.size.toLong()); body.copyInto(out, 8)
        out.put32le(8 + body.size, RkCrc32.of(body))
        return out
    }

    companion object {
        fun parse(data: ByteArray): Parameter {
            val text = if (data.size > 12 && data.ascii(0, 4) == "PARM") {
                val n = data.u32le(4).toInt()
                if (n < 0 || n + 12 > data.size) throw RkException("Файл parameter повреждён")
                String(data, 8, n)
            } else String(data)
            return Parameter(text.trimEnd('\u0000'))
        }
    }
}

object Gpt {
    private const val ENTRY = 128
    private const val COUNT = 128
    private val ESP = UUID.fromString("C12A7328-F81F-11D2-BA4B-00A0C93EC93B")

    /** [primary] пишется с сектора 0, [backup] — в самый конец памяти. */
    class Image(val primary: ByteArray, val backup: ByteArray)

    /** Сколько секторов в конце памяти занимать нельзя: там резервная копия GPT. */
    fun tailSectors(p: Parameter, lb: Int): Long {
        val entries = (COUNT * ENTRY / SECTOR / lb).toLong()
        val lbs = if (p.uuids.isNotEmpty() || p.entries.any { it.name.equals("cache", true) }) ceilDiv(64, lb.toLong()) else entries + 1
        return lbs * lb
    }

    /** [diskSectors] — объём в секторах по 512 байт, [lb] — логический блок в таких секторах (у UFS — 8). */
    fun build(p: Parameter, diskSectors: Long, lb: Int, rnd: Random = java.security.SecureRandom()): Image {
        if (p.entries.size > COUNT) throw RkException("В parameter слишком много разделов")
        val bs = lb * SECTOR
        val total = ceilDiv(diskSectors, lb.toLong())
        val entryLbs = COUNT * ENTRY / bs
        val table = ByteArray(COUNT * ENTRY)
        p.entries.forEachIndexed { i, e ->
            val o = i * ENTRY
            val flags = e.flags.lowercase()
            putUuid(table, o, if ("efi" in flags) ESP else randomUuid(rnd))
            putUuid(table, o + 16, p.uuids[e.name] ?: randomUuid(rnd))
            val first = ceilDiv(e.lba, lb.toLong())
            val last = if (e.sectors == null || "grow" in flags) total - tailSectors(p, lb) / lb - 1 else first + ceilDiv(e.sectors, lb.toLong()) - 1
            if (last < first || last >= total - entryLbs - 1) throw RkException(
                "Раздел «${e.name}» не помещается в память устройства",
                "Прошивка рассчитана на больший объём памяти, чем ${diskSectors * SECTOR / 1_000_000_000} ГБ.")
            table.put64le(o + 32, first); table.put64le(o + 40, last)
            if ("bootable" in flags || "efi" in flags) table.put64le(o + 48, 4)
            e.name.take(36).toByteArray(Charsets.UTF_16LE).copyInto(table, o + 56)
        }
        val disk = randomUuid(rnd)
        fun header(self: Long, other: Long, entries: Long) = ByteArray(bs).also { h ->
            "EFI PART".toByteArray().copyInto(h); h.put32le(8, 0x10000); h.put32le(12, 92)
            h.put64le(24, self); h.put64le(32, other)
            h.put64le(40, 2L + entryLbs); h.put64le(48, total - entryLbs - 2)
            putUuid(h, 56, disk); h.put64le(72, entries)
            h.put32le(80, COUNT.toLong()); h.put32le(84, ENTRY.toLong()); h.put32le(88, crc(table, table.size))
            h.put32le(16, crc(h, 92))
        }
        val mbr = ByteArray(bs).also {
            it[0x1C2] = 0xEE.toByte(); it.put32le(0x1C6, 1); it.put32le(0x1CA, 0xFFFFFFFFL); it.put16le(0x1FE, 0xAA55)
        }
        return Image(mbr + header(1, total - 1, 2) + table, table + header(total - 1, 1, total - entryLbs - 1))
    }

    /** Разбирает начало памяти устройства; null — GPT там нет. */
    fun parse(d: ByteArray): List<Partition>? {
        for (lb in intArrayOf(1, 8)) {
            val h = lb * SECTOR
            if (d.size < h + 92 || d.ascii(h, 8) != "EFI PART") continue
            val copy = d.copyOfRange(h, h + 92).also { it.put32le(16, 0) }
            if (crc(copy, 92) != d.u32le(h + 16)) continue
            val at = (d.u64le(h + 72) * h).toInt(); val n = d.u32le(h + 80).toInt(); val step = d.u32le(h + 84).toInt()
            return (0 until n).map { at + it * step }.filter { it >= 0 && it + 128 <= d.size && (it until it + 16).any { k -> d[k] != 0.toByte() } }.map { o ->
                val first = d.u64le(o + 32); val last = d.u64le(o + 40)
                Partition(d.utf16(o + 56, 36), first * lb, (last - first + 1) * lb)
            }
        }
        return null
    }

    private fun crc(b: ByteArray, len: Int) = CRC32().apply { update(b, 0, len) }.value

    private fun randomUuid(rnd: Random) = UUID((rnd.nextLong() and 0xF000L.inv()) or 0x4000L, (rnd.nextLong() ushr 2) or Long.MIN_VALUE)

    private fun putUuid(b: ByteArray, o: Int, u: UUID) {
        val m = u.mostSignificantBits
        b.put32le(o, m ushr 32); b.put16le(o + 4, (m ushr 16).toInt()); b.put16le(o + 6, m.toInt())
        for (i in 0..7) b[o + 8 + i] = (u.leastSignificantBits ushr (56 - 8 * i)).toByte()
    }
}
