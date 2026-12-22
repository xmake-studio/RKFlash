package ru.rkflash.core

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private fun fw(b: ByteArray = Build.firmware()) = Firmware.open(BytesSource("update.img", b))
    private fun session(d: FakeDevice, m: Monitor = TestMonitor()) = Session(d, d.list()[0], m, bootPauseMs = 0)
    private fun fails(text: String, block: () -> Unit) {
        val e = try { block(); null } catch (e: RkException) { e }
        assertNotNull("ожидалась ошибка «$text»", e); assertTrue("${e!!.message}", text in e.message!!)
    }

    private fun assertFlashed(d: FakeDevice, f: Firmware) {
        for (it in f.flashItems) if (it.name != "super") {
            assertArrayEquals(it.name, f.open(it).bytes(0, it.size.toInt()), d.bytes(it.lba!!, it.size.toInt()))
        }
        val s = 0x8000L
        assertArrayEquals(ByteArray(8192) { (it / 7).toByte() }, d.bytes(s, 8192))
        assertArrayEquals(ByteArray(90 * 4096), d.bytes(s + 2 * 8, 90 * 4096))
        assertArrayEquals(ByteArray(500 * 4096) { (it % 4 + 1).toByte() }, d.bytes(s + 92 * 8, 500 * 4096))
        assertArrayEquals(ByteArray(32768) { 0x5A }, d.bytes(s + 592 * 8, 32768))
        val idb = f.loader!!.buildIdb()
        assertArrayEquals(idb, d.bytes(64, idb.size)); assertArrayEquals(idb, d.bytes(64 + 1024, idb.size))
        val p = Gpt.parse(d.bytes(0, 64 * SECTOR))!!
        assertEquals(listOf("uboot", "boot", "super", "userdata"), p.map { it.name })
        assertEquals(listOf(0x4000L, 0x6000L, 0x8000L, 0xC000L), p.map { it.lba })
    }

    @Test fun `полная прошивка из Maskrom`() {
        val d = FakeDevice(); val m = TestMonitor(); val f = fw()
        // Остатки старой системы в «дырах» sparse-образа должны исчезнуть.
        for (i in 0L until 0x3000) d.mem[0x8000 + i] = ByteArray(SECTOR) { 0x77 }
        session(d, m).flashFirmware(f, verify = true, reboot = true)
        assertFlashed(d, f)
        assertEquals(1, d.resets); assertEquals(2048, d.maxWrite)
        assertEquals(listOf(Stage.CONNECT, Stage.LOADER, Stage.WRITE, Stage.VERIFY, Stage.REBOOT), m.stages)
        assertEquals(m.last.third, m.last.second)
        // 471: 4094 байта + 2 нуля вместо CRC = ровно 4096, поэтому нужен дополнительный байт.
        assertEquals(listOf(0x471 to 4097, 0x471 to 5002, 0x472 to 9002), d.boot.map { it.first to it.second.size })
        assertEquals(0, d.boot[1].second.takeLast(2).sumOf { it.toInt() })
    }

    @Test fun `накопитель UFS с блоками 4 КБ`() {
        val d = FakeDevice(DeviceMode.LOADER, lb = 8); val f = fw()
        for (i in 0L until 0x3000) d.mem[0x8000 + i] = ByteArray(SECTOR) { 0x77 }
        session(d).flashFirmware(f, verify = true, reboot = false)
        assertFlashed(d, f)
        assertEquals("EFI PART", String(d.bytes(8, 8)))
        assertEquals("EFI PART", String(d.bytes(d.sectors - 8, 8)))
    }

    @Test fun `CRC для старых загрузчиков`() {
        val d = FakeDevice(); val f = fw(Build.firmware(loader = Build.loader(crcOff = false)))
        session(d).connect(f.loader)
        val b = d.boot[1].second
        assertEquals(crc16(b, 5000), b.u16be(5000))
        assertEquals(0x29B1, crc16("123456789".toByteArray(), 9))
    }

    @Test fun `повторный запуск без перезагрузки`() {
        val d = FakeDevice(); session(d).connect(fw().loader)
        val before = d.boot.size
        session(d).apply { connect(null); inspect() }
        assertEquals(before, d.boot.size)
    }

    @Test fun `чужая прошивка отклоняется до записи`() {
        val d = FakeDevice(DeviceMode.LOADER, chip = "3588", pid = 0x350B)
        fails("Прошивка для RK3576, а устройство на RK3588") { session(d).flashFirmware(fw(), false, true) }
        assertEquals(0, d.writes)
        val m = FakeDevice(pid = 0x350B)
        fails("Загрузчик для RK3576") { session(m).flashFirmware(fw(), false, true) }
        assertEquals(0, m.boot.size)
    }

    @Test fun `мало памяти — отказ до записи`() {
        val d = FakeDevice(DeviceMode.LOADER, sectors = 0x7000)
        fails("не помещается") { session(d).flashFirmware(fw(), false, true) }
        assertEquals(0, d.writes)
    }

    @Test fun `сбой USB переживается повтором`() {
        val d = FakeDevice(DeviceMode.LOADER); d.failWrites += listOf(2, 5); val f = fw()
        session(d).flashFirmware(f, verify = true, reboot = false)
        assertFlashed(d, f)
    }

    @Test fun `испорченная память ловится проверкой`() {
        val d = FakeDevice(DeviceMode.LOADER); d.corrupt = 0x6001
        fails("раздел «boot», смещение 0x207") { session(d).flashFirmware(fw(), true, true) }
        assertEquals(0, d.resets)
    }

    @Test fun `повторный запрос доступа на Android`() {
        val d = FakeDevice().apply { askAgain = true }; val f = fw()
        session(d).flashFirmware(f, false, true); assertFlashed(d, f); assertEquals(1, d.asks)
    }

    @Test fun `отмена`() {
        val d = FakeDevice(DeviceMode.LOADER)
        assertThrows(CancelledException::class.java) { session(d, TestMonitor(3)).flashFirmware(fw(), false, true) }
    }

    @Test fun `старая разметка parameter`() {
        val d = FakeDevice(DeviceMode.LOADER); val p = Build.PARAM.replace("TYPE: GPT\n", "")
        val s = session(d); s.flashFirmware(fw(Build.firmware(param = p)), true, false)
        assertEquals("PARM", String(d.bytes(0x2000, 4))); assertEquals("PARM", String(d.bytes(0x3C00, 4)))
        assertEquals(0x6000L, s.partitions()[0].lba)
    }

    @Test fun `загрузчик старого формата`() {
        val old = Build.firmware(loader = Build.loader(newIdb = false))
        fails("старого формата") { session(FakeDevice()).flashFirmware(fw(old), false, true) }
        val d = FakeDevice(DeviceMode.LOADER); session(d).flashFirmware(fw(old), true, true)
        assertFalse(d.mem.containsKey(64L))
    }

    @Test fun `чтение и стирание`() {
        val d = FakeDevice(DeviceMode.LOADER); val f = fw(); val s = session(d); s.flashFirmware(f, false, false)
        val boot = s.partitions().first { it.name == "boot" }
        val o = java.io.ByteArrayOutputStream(); s.readTo("boot", boot.lba, 4096, o)
        assertArrayEquals(Build.images()[1].third, o.toByteArray())
        s.erase("boot", boot.lba, boot.sectors!!); assertFalse(d.mem.containsKey(boot.lba)); assertTrue(d.mem.containsKey(0x8000L))
        fails("за пределы") { s.erase("x", d.sectors - 1, 2) }
    }

    @Test fun `повреждённые файлы`() {
        val b = Build.firmware()
        assertTrue(fw(b).verifyChecksum({ false }) {})
        assertFalse(fw(b.copyOf().also { it[b.size / 2]++ }).verifyChecksum({ false }) {})
        fails("неполный") { fw(b.copyOf(b.size - 5000)) }
        fails("не прошивка") { fw(ByteArray(10000)) }
        fails("не прошивка") { fw(ByteArray(3)) }
        fails("Контрольная сумма загрузчика") { fw(b.copyOf().also { it[0x66 + 700]++ }) }
    }
}
