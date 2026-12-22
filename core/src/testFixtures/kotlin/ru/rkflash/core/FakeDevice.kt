package ru.rkflash.core

import java.io.IOException

/** Программная модель устройства Rockchip: Maskrom → загрузчик → команды Rockusb над памятью в ОЗУ. */
class FakeDevice(var mode: DeviceMode = DeviceMode.MASKROM, val sectors: Long = 0x40000, val chip: String = "3576", val lb: Int = 1, val pid: Int = 0x350E) : UsbBackend {
    val mem = HashMap<Long, ByteArray>()
    val boot = ArrayList<Pair<Int, ByteArray>>()
    var booted = mode == DeviceMode.LOADER
    var resets = 0
    var maxWrite = 0
    /** Номера записей LBA, на которых «пропадёт» связь. */
    val failWrites = HashSet<Int>()
    var writes = 0
    var corrupt: Long? = null
    private var plug = 0
    /** Как на Android: после переподключения доступ выдаётся заново. */
    var askAgain = false
    var allowed = true
    var asks = 0
    override fun requestAccess(d: UsbDevice): Boolean { asks++; allowed = true; return true }

    override fun list() = listOf(UsbDevice("fake#$plug", "1-1", pid, mode, if (booted) "Rockchip" else null, if (booted) 0x223 else 0x100, if (allowed) null else Blocker.NO_PERMISSION))
    fun sector(lba: Long) = mem[lba] ?: ByteArray(SECTOR)
    fun bytes(lba: Long, len: Int) = ByteArray(len) { sector(lba + it / SECTOR)[it % SECTOR] }

    override fun open(d: UsbDevice): UsbLink {
        if (d.path != "fake#$plug") throw IOException("устройство отключено")
        val my = plug
        return object : UsbLink {
            val cur = HashMap<Int, java.io.ByteArrayOutputStream>()
            var cbw: ByteArray? = null
            var inData = ArrayDeque<ByteArray>()
            var need = 0; var data = java.io.ByteArrayOutputStream()
            fun live() { if (my != plug) throw IOException("устройство отключено") }

            override fun bootRequest(index: Int, buf: ByteArray, off: Int, len: Int) {
                live(); if (booted) throw IOException("stall"); check(len <= 4096)
                val s = cur.getOrPut(index) { java.io.ByteArrayOutputStream() }
                s.write(buf, off, len)
                if (len < 4096) {
                    boot += index to s.toByteArray(); cur.remove(index)
                    if (index == 0x472) { booted = true; plug++; if (askAgain) allowed = false }
                }
            }

            override fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) {
                live(); if (!booted) throw IOException("timeout")
                if (cbw == null) {
                    check(len == 31 && buf.u32le(off) == 0x43425355L)
                    cbw = buf.copyOfRange(off, off + 31)
                    val n = cbw!!.u32le(8).toInt()
                    if (cbw!!.u8(15) == 0x15) { need = n; data.reset() } else reply()
                } else {
                    data.write(buf, off, len)
                    if (data.size() >= need) reply()
                }
            }

            fun reply() {
                val c = cbw!!; cbw = null
                val op = c.u8(15); val lba = (c.u16be(17).toLong() shl 16) or c.u16be(19).toLong(); val count = c.u16be(22)
                var status = 0; var residue = ByteArray(4)
                fun data(b: ByteArray) { inData.add(b) }
                when (op) {
                    0x00 -> residue = byteArrayOf(0, 0, 0, 6)
                    0x01 -> data(if (lb == 1) "EMMC ".toByteArray() else ByteArray(5))
                    0x1A -> data(ByteArray(11).also { it.put32le(0, sectors); it.put16le(4, 1024); it[6] = 4; it[9] = (if (lb > 1) 200 + lb else 0).toByte(); it[10] = 1 })
                    0x1B -> data(chip.reversed().toByteArray().copyOf(16))
                    0xAA -> data(byteArrayOf(0x05, 0x03, 0, 0, 0, 0, 0, 0))
                    0x2B -> data(byteArrayOf(2, 0, 0, 0))
                    0x14 -> data(bytes(lba, count * SECTOR))
                    0x15 -> {
                        writes++; maxWrite = maxOf(maxWrite, count)
                        if (writes in failWrites) { failWrites -= writes; throw IOException("сбой линии") }
                        check(lba % lb == 0L && count % lb == 0) { "невыровненная запись $lba+$count" }
                        if (lba + count > sectors) status = 1 else {
                            val d = data.toByteArray()
                            for (i in 0 until count) mem[lba + i] = d.copyOfRange(i * SECTOR, (i + 1) * SECTOR)
                            corrupt?.let { if (it in lba until lba + count) mem[it]!![7]++ }
                        }
                    }
                    0x25 -> for (i in 0 until count) mem.remove(lba + i)
                    0xFF -> resets++
                    else -> status = 1
                }
                val csw = ByteArray(13)
                csw.put32le(0, 0x53425355); c.copyInto(csw, 4, 4, 8); residue.copyInto(csw, 8); csw[12] = status.toByte()
                inData.add(csw)
            }

            override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
                live(); if (inData.isEmpty()) throw IOException("timeout")
                val b = inData.removeFirst()
                if (b.size > len) { b.copyInto(buf, off, 0, len); inData.addFirst(b.copyOfRange(len, b.size)); return len }
                b.copyInto(buf, off); return b.size
            }
            override fun resetPipes() { cbw = null; inData.clear(); data.reset() }
            override fun close() {}
        }
    }
}

class TestMonitor(private val cancelAfter: Int = Int.MAX_VALUE) : Monitor {
    val lines = ArrayList<String>(); val stages = ArrayList<Stage>(); var ticks = 0
    var last = Triple("", 0L, 0L)
    override val cancelled get() = ticks > cancelAfter
    override fun log(line: String) { lines += line }
    override fun stage(stage: Stage) { stages += stage }
    override fun progress(item: String, done: Long, total: Long) {
        check(done in 0..total) { "$item: $done из $total" }; ticks++; last = Triple(item, done, total)
    }
}

/** Собирает маленькую, но настоящую по формату прошивку. */
object Build {
    fun loader(chip: String = "3576", newIdb: Boolean = true, crcOff: Boolean = true): ByteArray {
        fun code(n: Int, seed: Int) = ByteArray(n) { (it * 31 + seed).toByte() }
        val head = code(4096, 9).also { "RKNS".toByteArray().copyInto(it) }
        val flash = if (newIdb) listOf("FlashHead" to head, "FlashData" to code(6000, 2), "FlashBoot" to code(9000, 3)) else listOf("FlashData" to code(600, 2))
        val all = listOf(1 to ("ddr" to code(4094, 5)), 1 to ("ddr2" to code(5000, 6)), 2 to ("usbplug" to code(9000, 7))) + flash.map { 4 to it }
        val table = ByteArray(all.size * 57); val body = java.io.ByteArrayOutputStream()
        all.forEachIndexed { i, (type, e) ->
            val o = i * 57; val d = e.second.copyOf()
            if (type == 4) RkRc4.sectors(d)
            table[o] = 57; table.put32le(o + 1, type.toLong()); e.first.toByteArray(Charsets.UTF_16LE).copyInto(table, o + 5)
            table.put32le(o + 45, (0x66 + table.size + body.size()).toLong()); table.put32le(o + 49, d.size.toLong()); body.write(d)
        }
        val h = ByteArray(0x66)
        "LDR ".toByteArray().copyInto(h); h.put16le(4, 0x66); h.put32le(6, 0x112); chip.reversed().toByteArray().copyInto(h, 0x15)
        var at = 0x66
        for ((o, n) in listOf(0x19 to 2, 0x1F to 1, 0x25 to flash.size)) { h[o] = n.toByte(); h.put32le(o + 1, at.toLong()); h[o + 5] = 57; at += n * 57 }
        h[0x2C] = 1; h[0x2E] = if (crcOff) 1 else 0
        val out = h + table + body.toByteArray()
        return out + ByteArray(4).also { it.put32le(0, RkCrc32.of(out)) }
    }

    const val PARAM = "FIRMWARE_VER: 1.0\nTYPE: GPT\nCMDLINE: mtdparts=:0x00002000@0x00004000(uboot),0x00002000@0x00006000(boot:bootable),0x00004000@0x00008000(super),-@0x0000c000(userdata:grow)\nuuid:boot=7A3F0000-0000-446A-8000-702F00006273\n"

    fun sparse(): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        val raw = ByteArray(8192) { (it / 7).toByte() }
        fun c(type: Int, blocks: Int, d: ByteArray) { val h = ByteArray(12); h.put16le(0, type); h.put32le(4, blocks.toLong()); h.put32le(8, 12L + d.size); o.write(h); o.write(d) }
        val h = ByteArray(28); h.put32le(0, 0xED26FF3A); h.put16le(4, 1); h.put16le(8, 28); h.put16le(10, 12); h.put32le(12, 4096); h.put32le(16, 600); h.put32le(20, 4)
        o.write(h); c(0xCAC1, 2, raw); c(0xCAC3, 90, ByteArray(0)); c(0xCAC2, 500, byteArrayOf(1, 2, 3, 4)); c(0xCAC1, 8, ByteArray(32768) { 0x5A })
        return o.toByteArray()
    }

    fun firmware(chip: String = "3576", param: String = PARAM, loader: ByteArray = loader(chip), images: List<Triple<String, Long, ByteArray>> = images()): ByteArray {
        val p = ByteArray(param.length + 12).also { "PARM".toByteArray().copyInto(it); it.put32le(4, param.length.toLong()); param.toByteArray().copyInto(it, 8) }
        val items = listOf(Triple("package-file", 0xFFFFFFFFL, "x".toByteArray()), Triple("parameter", 0L, p), Triple("bootloader", 0xFFFFFFFFL, loader)) + images
        val parts = Parameter.parse(p).partitions
        val head = ByteArray(0x800); "RKAF".toByteArray().copyInto(head); "RK$chip".toByteArray().copyInto(head, 8); head.put32le(0x84, 0x01000002); head.put32le(0x88, items.size.toLong())
        val body = java.io.ByteArrayOutputStream()
        items.forEachIndexed { i, (n, lba, d) ->
            val o = 0x8C + i * 0x70
            n.toByteArray().copyInto(head, o); "$n.img".toByteArray().copyInto(head, o + 32)
            head.put32le(o + 0x5C, parts.firstOrNull { it.name == n }?.sectors ?: 0xFFFFFFFFL); head.put32le(o + 0x60, 0x800L + body.size())
            head.put32le(o + 0x64, lba); head.put32le(o + 0x6C, d.size.toLong())
            body.write(d); body.write(ByteArray((2048 - d.size % 2048) % 2048))
        }
        val af = head + body.toByteArray() + ByteArray(4)
        val h = ByteArray(0x66); "RKFW".toByteArray().copyInto(h); h.put16le(4, 0x66); h.put32le(6, 0x01020003); h.put16le(14, 2026); h[16] = 12; h[17] = 14
        chip.reversed().toByteArray().copyInto(h, 0x15); h.put32le(0x19, 0x66); h.put32le(0x1D, loader.size.toLong()); h.put32le(0x21, 0x66L + loader.size); h.put32le(0x25, af.size.toLong())
        val all = h + loader + af
        return all + java.security.MessageDigest.getInstance("MD5").digest(all).joinToString("") { "%02x".format(it) }.toByteArray()
    }

    fun images() = listOf(
        Triple("uboot", 0x4000L, ByteArray(1_300_001) { (it * 13 shr 3).toByte() }),
        Triple("boot", 0x6000L, ByteArray(2 shl 20) { (it shr 9).toByte() }),
        Triple("super", 0x8000L, sparse()),
        Triple("userdata", 0xC000L, ByteArray(777) { 0x33 }),
    )
}
