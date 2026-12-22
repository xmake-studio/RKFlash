package ru.rkflash.core

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Проверки на настоящем update.img: gradlew :core:test -PrkImage=путь [-PrkFull=1]. */
class RealImageTest {
    private val path = System.getProperty("rk.image").orEmpty()
    private fun open(): Firmware { assumeTrue(path.isNotEmpty()); return Firmware.open(fileSource(File(path))) }

    /** Точные числа верны только для образа, на котором писалась программа. */
    private fun Source.isReference() = String(bytes(size - 32, 32)) == "b7bb6fddd47f5a310825260f58e920fb"

    @Test fun `разбор эталонного образа RK3576`() = open().use { f ->
        fileSource(File(path)).use { assumeTrue(it.isReference()) }
        assertTrue(f.loader!!.crcOff)
        assertEquals("3576", f.chip); assertEquals("1.0.0", f.version); assertEquals("14.12.2026 11:56", f.built)
        // Эталон — журнал успешной прошивки этого же файла оригинальной RKDevTool.
        val log = listOf(Triple("uboot", 0x4000L, 8388608L), Triple("misc", 0x8000L, 49152L), Triple("boot", 0xA000L, 134217728L),
            Triple("recovery", 0x4A000L, 53887488L), Triple("rootfs", 0x9A000L, 6375342080L), Triple("userdata", 0xC9A000L, 4513792L))
        assertEquals(log, f.flashItems.map { Triple(it.name, it.lba, it.size) })
        assertEquals(6576433152L, f.flashItems.sumOf { it.size } + 67 * 512)
        // Метка ext4 на месте — значит, смещения больше 4 ГБ посчитаны верно.
        for (n in listOf("boot", "rootfs", "userdata")) assertEquals(0xEF53, f.open(f.flashItems.first { it.name == n }).bytes(0x438, 2).u16le(0))
    }

    @Test fun `собранный IDB совпадает с хешами RKNS`() = open().use { f ->
        assumeTrue(f.loader!!.hasNewIdb)
        val idb = f.loader!!.buildIdb(); assumeTrue(idb.ascii(0, 4) == "RKNS")
        var n = 0
        for (i in 0..3) {
            val q = 0x78 + i * 0x58; val off = idb.u16le(q); val cnt = idb.u16le(q + 2)
            if (cnt == 0) continue
            val h = MessageDigest.getInstance("SHA-256").digest(idb.copyOfRange(off * 512, (off + cnt) * 512))
            assertArrayEquals("образ $i", idb.copyOfRange(q + 24, q + 56), h); n++
        }
        assertTrue(n > 0)
    }

    @Test fun `GPT для 64 ГБ eMMC`() = open().use { f ->
        assumeTrue(f.parameter?.isGpt == true)
        val g = Gpt.build(f.parameter!!, 0x7734000, 1)
        assertEquals(34 * 512, g.primary.size); assertEquals(33 * 512, g.backup.size)
        val p = Gpt.parse(g.primary)!!
        assertEquals(f.parameter!!.partitions.map { it.name to it.lba }, p.map { it.name to it.lba })
        f.parameter!!.entries.last().let { if (it.sectors == null) assertEquals(0x7734000L - Gpt.tailSectors(f.parameter!!, 1) - it.lba, p.last().sectors) }
        File("build/gpt-test.bin").writeBytes(g.primary); File("build/gpt-test-backup.bin").writeBytes(g.backup)
    }

    @Test fun `полная контрольная сумма`() {
        assumeTrue(System.getProperty("rk.full").orEmpty().isNotEmpty())
        open().use { assertTrue(it.verifyChecksum({ false }) {}) }
    }
}
