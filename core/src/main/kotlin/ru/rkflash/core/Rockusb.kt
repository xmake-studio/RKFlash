package ru.rkflash.core

import java.io.IOException
import java.util.Random

class FlashInfo(raw: ByteArray) {
    /** Объём в секторах по 512 байт. */
    val sectors = raw.u32le(0)
    val blockSectors = raw.u16le(4)
    val pageKb = raw.u8(6) / 2
    /** Логический блок в секторах: у UFS с 4-КБ блоками — 8. */
    val lb = if (raw.u8(9) > 200) raw.u8(9) - 200 else 1
    val bytes get() = sectors * SECTOR
}

class Capability(private val raw: ByteArray) {
    private fun bit(byte: Int, n: Int) = raw.u8(byte) shr n and 1 == 1
    val directLba get() = bit(0, 0)
    val first4m get() = bit(0, 2)
    val idbByBlocks get() = bit(0, 6)
    val newIdb get() = bit(1, 0)
    val switchStorage get() = bit(1, 1)
    fun describe() = buildList {
        if (directLba) add("прямой доступ к секторам"); if (first4m) add("запись в первые 4 МБ")
        if (newIdb) add("новый формат загрузчика"); if (switchStorage) add("выбор накопителя"); if (bit(1, 4)) add("USB 3.0")
    }.joinToString(", ").ifEmpty { "базовые команды" }
}

enum class Storage(val code: Int, val title: String) {
    FLASH(0, "NAND"), EMMC(1, "eMMC"), SD(2, "SD-карта"), SD1(3, "SD-карта 2"), RAM(6, "RAM"), USB(7, "USB-накопитель"),
    SPINAND(8, "SPI NAND"), SPINOR(9, "SPI NOR"), SATA(10, "SATA"), PCIE(11, "NVMe (PCIe)");
    companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } }
}

enum class Reset(val code: Int) { NORMAL(0), POWER_OFF(2), MASKROM(3) }

/** Команды протокола Rockusb (USB Bulk-Only: пакет CBW, данные, ответ CSW). */
class Rockusb(private val link: UsbLink, private val log: (String) -> Unit = {}) {
    private val rnd = Random()

    private class Csw(val status: Int, val raw: ByteArray)

    /** Дважды пробует выполнить команду, как и оригинальная утилита: одиночный сбой USB не должен рушить прошивку. */
    private fun command(
        op: Int, cb: Int, sub: Int = 0, lba: Long = 0, count: Int = 0, out: ByteArray? = null, outOff: Int = 0,
        inp: ByteArray? = null, inOff: Int = 0, len: Int = 0, timeout: Int = 10_000, tries: Int = 2, exact: Boolean = true,
    ): Csw {
        var last: IOException? = null
        repeat(tries) { attempt ->
            if (attempt > 0) {
                log("Команда 0x%02X: %s — повтор".format(op, last?.message))
                Thread.sleep(1000)
                link.resetPipes()
            }
            try {
                val tag = rnd.nextInt()
                val cbw = ByteArray(31)
                cbw.put32le(0, 0x43425355); cbw.put32le(4, tag.toLong()); cbw.put32le(8, len.toLong())
                cbw[12] = if (out != null || op in WRITES) 0 else 0x80.toByte()
                cbw[14] = cb.toByte(); cbw[15] = op.toByte(); cbw[16] = sub.toByte()
                cbw.put32be(17, lba); cbw.put16be(22, count)
                link.write(cbw, 0, 31, timeout)
                if (out != null) link.write(out, outOff, len, timeout)
                if (inp != null) {
                    var got = 0
                    while (got < len) {
                        val n = link.read(inp, inOff + got, len - got, timeout)
                        got += n
                        if (n == 0 || n % 512 != 0) break
                    }
                    // Короткий ответ на чтение данных нельзя принять молча: в бэкап попал бы мусор.
                    if (exact && got != len) throw IOException("получено $got байт из $len")
                }
                val csw = ByteArray(13)
                val n = link.read(csw, 0, 13, timeout)
                if (n != 13 || csw.u32le(0) != 0x53425355L || csw.u32le(4).toInt() != tag) throw IOException("неверный ответ устройства")
                return Csw(csw.u8(12), csw)
            } catch (e: IOException) { last = e }
        }
        throw RkException("Потеряна связь с устройством", "Проверьте кабель, подключите его к другому порту USB (лучше напрямую, без хаба) и повторите.", last)
    }

    private fun checked(c: Csw, what: String) {
        if (c.status != 0) throw RkException("Устройство отказалось $what", "Попробуйте перевести устройство в режим Maskrom и повторить.")
    }

    /** Возвращает степень двойки из ответа: блок передачи = 16 КБ × 2^n. */
    fun testReady(timeout: Int = 3000, tries: Int = 1): Int = command(0x00, 6, timeout = timeout, tries = tries).raw.u16be(10)

    /** Размер блока передачи, который просит само устройство (16 КБ…1 МБ). */
    fun transferSectors(): Int = (16 * 1024 shl testReady(tries = 2).coerceIn(0, 6)) / SECTOR

    fun chipInfo(): ByteArray = ByteArray(16).also { command(0x1B, 6, inp = it, len = 16, exact = false) }
    fun flashId(): ByteArray = ByteArray(5).also { command(0x01, 6, inp = it, len = 5, exact = false) }
    fun flashInfo(): FlashInfo = FlashInfo(ByteArray(11).also { command(0x1A, 6, inp = it, len = 11, exact = false) })
    fun capability(): Capability = Capability(ByteArray(8).also { command(0xAA, 6, inp = it, len = 8, exact = false) })

    fun currentStorage(): Storage? {
        val b = ByteArray(4)
        checked(command(0x2B, 6, inp = b, len = 4, exact = false), "сообщить накопитель")
        val mask = b.u32le(0).toInt()
        return if (mask == 0) null else Storage.of(Integer.numberOfTrailingZeros(mask))
    }
    fun switchStorage(s: Storage) = checked(command(0x2A, 6, sub = s.code), "переключиться на ${s.title}")

    fun readLba(lba: Long, count: Int, buf: ByteArray, off: Int = 0) =
        checked(command(0x14, 10, lba = lba, count = count, inp = buf, inOff = off, len = count * SECTOR, timeout = 20_000), "читать память (сектор ${lba.hex()})")

    fun writeLba(lba: Long, count: Int, buf: ByteArray, off: Int = 0) =
        checked(command(0x15, 10, lba = lba, count = count, out = buf, outOff = off, len = count * SECTOR, timeout = 30_000), "записать данные (сектор ${lba.hex()})")

    fun eraseLba(lba: Long, count: Int) = checked(command(0x25, 10, lba = lba, count = count, timeout = 60_000), "стереть память (сектор ${lba.hex()})")

    fun reset(kind: Reset) { command(0xFF, 6, sub = kind.code, tries = 1) }

    companion object {
        private val WRITES = setOf(0x15, 0x25, 0x2A, 0xFF)

        /** Отправляет блок кода в Maskrom: данные + CRC16 порциями по 4 КБ. */
        fun sendBoot(link: UsbLink, index: Int, data: ByteArray, crcOff: Boolean, pauseMs: Long = 50) {
            var n = data.size
            // Последний пакет должен быть неполным, иначе чип не поймёт, что блок закончился.
            val extra = n % 4096 == 4094
            if (n % 4096 == 4095) n++
            val buf = data.copyOf(n + 2)
            if (!crcOff) buf.put16be(n, crc16(buf, n))
            var o = 0
            while (o < buf.size) {
                val k = minOf(4096, buf.size - o)
                if (pauseMs > 0) Thread.sleep(pauseMs)
                link.bootRequest(index, buf, o, k)
                o += k
            }
            if (extra) link.bootRequest(index, ByteArray(1), 0, 1)
        }
    }
}
