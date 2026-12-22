package ru.rkflash.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import ru.rkflash.core.*
import java.io.File
import java.io.IOException

/** Linux: напрямую через usbfs (/dev/bus/usb), без libusb и драйверов. Нужны права на узел — см. [LinuxSetup]. */
class LinuxUsb : UsbBackend {
    @Suppress("FunctionName")
    private interface C : Library {
        fun open(path: String, flags: Int): Int
        fun close(fd: Int): Int
        fun ioctl(fd: Int, req: NativeLong, arg: Pointer): Int
    }

    private val c = Native.load("c", C::class.java)

    override fun list(): List<UsbDevice> = File("/sys/bus/usb/devices").listFiles().orEmpty().filter { ':' !in it.name }.mapNotNull { d ->
        fun attr(n: String) = try { File(d, n).readText().trim() } catch (_: IOException) { null }
        if (attr("idVendor")?.toIntOrNull(16) != ROCKCHIP_VID) return@mapNotNull null
        val node = "/dev/bus/usb/%03d/%03d".format(attr("busnum")?.toIntOrNull() ?: return@mapNotNull null, attr("devnum")?.toIntOrNull() ?: return@mapNotNull null)
        val v = attr("version")?.split('.')?.let { p -> (p[0].trim().toInt(16) shl 8) or p.getOrElse(1) { "0" }.toInt(16) }
        describe(node, d.name, attr("idProduct")?.toIntOrNull(16) ?: return@mapNotNull null, attr("serial"), v, attr("bcdDevice")?.toIntOrNull(16) ?: 0,
            if (File(node).canWrite()) null else Blocker.NO_PERMISSION)
    }

    override fun open(d: UsbDevice): UsbLink = Link(d)

    private inner class Link(d: UsbDevice) : UsbLink {
        private val fd = c.open(d.path, 2 or 0x80000)
        private var iface = -1
        private var epIn = 0x81
        private var epOut = 0x02
        private val sys = File("/sys/bus/usb/devices/${d.port}")
        private var mem = Memory(CHUNK.toLong())
        private var chunk = CHUNK
        private var closed = false

        init { if (fd < 0) throw IOException("${d.path}: ${error()}") }

        private fun error() = Native.getLastError().let { if (it == 13) "нет прав доступа" else if (it == 110) "устройство не отвечает" else "ошибка Linux $it" }

        /** Интерфейс Rockusb: класс FF, подкласс 6, протокол 5. */
        private fun claim() {
            if (iface >= 0) return
            val all = sys.listFiles().orEmpty().filter { it.name.startsWith("${sys.name}:") }
            fun hex(f: File, n: String) = File(f, n).readText().trim().toInt(16)
            val i = all.firstOrNull { hex(it, "bInterfaceClass") == 0xFF && hex(it, "bInterfaceSubClass") == 6 && hex(it, "bInterfaceProtocol") == 5 }
                ?: all.firstOrNull { hex(it, "bInterfaceClass") == 0xFF } ?: throw IOException("нет интерфейса Rockusb")
            for (e in i.listFiles().orEmpty().filter { it.name.startsWith("ep_") }) {
                if (hex(e, "bmAttributes") and 3 != 2) continue
                val a = hex(e, "bEndpointAddress")
                if (a and 0x80 != 0) epIn = a else epOut = a
            }
            val n = hex(i, "bInterfaceNumber")
            if (call(CLAIM, Memory(4).apply { setInt(0, n) }) < 0) throw IOException("интерфейс занят: ${error()}")
            iface = n
        }

        private fun call(req: Long, arg: Pointer) = c.ioctl(fd, NativeLong(req), arg)

        private fun bulk(ep: Int, len: Int, timeout: Int): Int {
            val t = Memory(24); t.clear(); t.setInt(0, ep); t.setInt(4, len); t.setInt(8, timeout); t.setPointer(16, mem)
            return call(BULK, t)
        }

        override fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) {
            claim()
            var p = 0
            while (p < len) {
                val n = minOf(chunk, len - p)
                mem.write(0, buf, off + p, n)
                val r = bulk(epOut, n, timeoutMs)
                if (r < 0 && Native.getLastError() == ENOMEM && chunk > MIN) { chunk = MIN; continue }
                if (r != n) throw IOException("запись: ${error()}")
                p += n
            }
        }

        override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
            claim()
            var p = 0
            while (p < len) {
                // Ядро переполнит приём, если буфер не кратен пакету, поэтому запас до 512 байт.
                val n = minOf(chunk, (len - p + 511) / 512 * 512)
                val r = bulk(epIn, n, timeoutMs)
                if (r < 0 && Native.getLastError() == ENOMEM && chunk > MIN) { chunk = MIN; continue }
                if (r < 0) throw IOException("чтение: ${error()}")
                mem.read(0, buf, off + p, minOf(r, len - p)); p += minOf(r, len - p)
                if (r < n) break
            }
            return p
        }

        override fun bootRequest(index: Int, buf: ByteArray, off: Int, len: Int) {
            mem.write(0, buf, off, len)
            val t = Memory(24); t.clear()
            t.setByte(0, 0x40); t.setByte(1, 0x0C); t.setShort(2, 0); t.setShort(4, index.toShort()); t.setShort(6, len.toShort()); t.setInt(8, 5000); t.setPointer(16, mem)
            if (call(CONTROL, t) != len) throw IOException("загрузка ${index.toString(16)}: ${error()}")
        }

        override fun resetPipes() {
            if (iface < 0) return
            for (e in intArrayOf(epIn, epOut)) call(CLEAR_HALT, Memory(4).apply { setInt(0, e) })
        }

        override fun close() {
            if (closed) return
            closed = true
            if (iface >= 0) call(RELEASE, Memory(4).apply { setInt(0, iface) })
            c.close(fd)
        }
    }

    private companion object {
        const val CHUNK = 256 * 1024; const val MIN = 16 * 1024; const val ENOMEM = 12
        const val CONTROL = 0xC0185500L; const val BULK = 0xC0185502L; const val CLAIM = 0x8004550FL; const val RELEASE = 0x80045510L; const val CLEAR_HALT = 0x80045515L
    }
}
