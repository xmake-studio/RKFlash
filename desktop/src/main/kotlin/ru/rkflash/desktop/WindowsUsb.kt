package ru.rkflash.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import ru.rkflash.core.*
import java.io.IOException

/**
 * Windows: работа через штатный драйвер Rockchip (rockusb.sys), тот же, что у RKDevTool.
 * Каналы драйвера: `<устройство>\PIPE00` — приём, `<устройство>\PIPE01` — передача,
 * код для Maskrom уходит через IOCTL 0x8000A000 (471) и 0x8000A004 (472).
 */
class WindowsUsb(private val vidFilter: Int? = ROCKCHIP_VID) : UsbBackend {
    @Suppress("FunctionName")
    private interface SetupApi : StdCallLibrary {
        fun SetupDiGetClassDevsW(guid: Pointer, enumerator: WString?, wnd: Pointer?, flags: Int): Pointer
        fun SetupDiEnumDeviceInterfaces(set: Pointer, info: Pointer?, guid: Pointer, index: Int, data: Pointer): Boolean
        fun SetupDiGetDeviceInterfaceDetailW(set: Pointer, data: Pointer, detail: Pointer?, size: Int, need: IntByReference?, info: Pointer?): Boolean
        fun SetupDiGetDeviceRegistryPropertyW(set: Pointer, info: Pointer, prop: Int, type: IntByReference?, buf: Pointer, size: Int, need: IntByReference?): Boolean
        fun SetupDiDestroyDeviceInfoList(set: Pointer): Boolean
        fun CM_Get_Parent(out: IntByReference, node: Int, flags: Int): Int
        fun CM_Get_Device_IDW(node: Int, buf: Pointer, len: Int, flags: Int): Int
    }

    @Suppress("FunctionName")
    private interface Kernel : StdCallLibrary {
        fun CreateFileW(name: WString, access: Int, share: Int, sec: Pointer?, disposition: Int, flags: Int, template: Pointer?): Pointer
        fun CloseHandle(h: Pointer): Boolean
        fun ReadFile(h: Pointer, buf: Pointer, len: Int, done: IntByReference?, ov: Pointer?): Boolean
        fun WriteFile(h: Pointer, buf: Pointer, len: Int, done: IntByReference?, ov: Pointer?): Boolean
        fun DeviceIoControl(h: Pointer, code: Int, inp: Pointer?, inLen: Int, out: Pointer?, outLen: Int, done: IntByReference?, ov: Pointer?): Boolean
        fun CreateEventW(sec: Pointer?, manual: Boolean, initial: Boolean, name: WString?): Pointer
        fun ResetEvent(h: Pointer): Boolean
        fun WaitForSingleObject(h: Pointer, ms: Int): Int
        fun CancelIoEx(h: Pointer, ov: Pointer?): Boolean
        fun GetOverlappedResult(h: Pointer, ov: Pointer, done: IntByReference, wait: Boolean): Boolean
    }

    private val setup = Native.load("setupapi", SetupApi::class.java)
    private val k = Native.load("kernel32", Kernel::class.java)
    private val invalid = Pointer.createConstant(-1)

    override fun list(): List<UsbDevice> {
        val set = setup.SetupDiGetClassDevsW(USB_DEVICE, null, null, 0x02 or 0x10)
        if (set == invalid) return emptyList()
        val out = ArrayList<UsbDevice>()
        try {
            val iface = Memory(32); val info = Memory(32); val detail = Memory(2048); val buf = Memory(1024)
            var i = 0
            while (true) {
                iface.clear(); iface.setInt(0, 32)
                if (!setup.SetupDiEnumDeviceInterfaces(set, null, USB_DEVICE, i++, iface)) break
                info.clear(); info.setInt(0, 32); detail.setInt(0, 8)
                if (!setup.SetupDiGetDeviceInterfaceDetailW(set, iface, detail, 2048, null, info)) continue
                val path = detail.getWideString(4)
                val m = ID.find(path) ?: continue
                val vid = m.groupValues[1].toInt(16); val pid = m.groupValues[2].toInt(16)
                if (vidFilter != null && vid != vidFilter) continue
                fun prop(id: Int): Boolean { buf.clear(); return setup.SetupDiGetDeviceRegistryPropertyW(set, info, id, null, buf, 1024, null) }
                val service = if (prop(4)) buf.getWideString(0) else ""
                val port = if (prop(0x1C)) buf.getInt(0) else 0
                val parent = IntByReference()
                val hub = if (setup.CM_Get_Parent(parent, info.getInt(20), 0) == 0 && setup.CM_Get_Device_IDW(parent.value, buf, 500, 0) == 0) buf.getWideString(0) else ""
                val desc = if (hub.isNotEmpty() && port > 0) descriptor(hub, port) else null
                val inst = path.split('#').getOrNull(2).orEmpty()
                out += describe(path, "$hub/$port", pid, inst.takeIf { '&' !in it && it.isNotEmpty() }, desc?.first, desc?.second ?: 0,
                    if (service.equals("rockusb", true)) null else Blocker.NO_DRIVER)
            }
        } finally { setup.SetupDiDestroyDeviceInfoList(set) }
        return out
    }

    /** Возвращает (bcdUSB, bcdDevice): младший бит bcdUSB отличает Loader от Maskrom. */
    private fun descriptor(hub: String, port: Int): Pair<Int, Int>? {
        val h = k.CreateFileW(WString("\\\\?\\" + hub.replace('\\', '#') + "#{f18a0e88-c30c-11d0-8815-00a0c906bed8}"), 0x40000000, 2, null, 3, 0, null)
        if (h == invalid) return null
        try {
            val b = Memory(1024); b.clear(); b.setInt(0, port)
            if (!k.DeviceIoControl(h, 0x220448, b, 1024, b, 1024, IntByReference(), null)) return null
            return (b.getShort(6).toInt() and 0xFFFF) to (b.getShort(16).toInt() and 0xFFFF)
        } finally { k.CloseHandle(h) }
    }

    override fun open(d: UsbDevice): UsbLink = Link(d.path)

    private inner class Link(private val path: String) : UsbLink {
        private val event = k.CreateEventW(null, true, false, null)
        private val ov = Memory(32)
        private var mem = Memory(1 shl 20)
        private val ctrl = file(path, RW, 3)
        // Каналы открываются при первом обмене: у чистого Maskrom их использовать нельзя.
        private var inPipe: Pointer? = null
        private var outPipe: Pointer? = null
        private var closed = false

        private fun file(name: String, access: Int, share: Int): Pointer {
            val h = k.CreateFileW(WString(name), access, share, null, 3, 0x40000000, null)
            if (h == invalid) { val e = Native.getLastError(); if (name == path) k.CloseHandle(event); throw IOException("CreateFile: ошибка Windows $e") }
            return h
        }

        private fun buffer(len: Int): Memory { if (mem.size() < len) mem = Memory(len.toLong()); return mem }

        private fun io(h: Pointer, timeout: Int, what: String, start: () -> Boolean): Int {
            ov.clear(); ov.setPointer(24, event); k.ResetEvent(event)
            val done = IntByReference()
            if (!start()) {
                val e = Native.getLastError()
                if (e != 997) throw IOException("$what: ошибка Windows $e")
                if (k.WaitForSingleObject(event, timeout) != 0) {
                    k.CancelIoEx(h, ov); k.GetOverlappedResult(h, ov, done, true)
                    throw IOException("$what: устройство не отвечает")
                }
            }
            if (!k.GetOverlappedResult(h, ov, done, true)) throw IOException("$what: ошибка Windows ${Native.getLastError()}")
            return done.value
        }

        override fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) {
            val h = outPipe ?: file("$path\\PIPE01", 0x40000000, 2).also { outPipe = it }
            val m = buffer(len); m.write(0, buf, off, len)
            val n = io(h, timeoutMs, "Запись") { k.WriteFile(h, m, len, null, ov) }
            if (n != len) throw IOException("Запись: передано $n из $len")
        }

        override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
            val h = inPipe ?: file("$path\\PIPE00", Int.MIN_VALUE, 1).also { inPipe = it }
            val m = buffer(len)
            val n = io(h, timeoutMs, "Чтение") { k.ReadFile(h, m, len, null, ov) }
            m.read(0, buf, off, n)
            return n
        }

        private fun ioctl(code: Int, m: Memory, len: Int, what: String) = io(ctrl, 10_000, what) { k.DeviceIoControl(ctrl, code, m, len, null, 0, null, ov) }

        override fun bootRequest(index: Int, buf: ByteArray, off: Int, len: Int) {
            val m = buffer(len); m.write(0, buf, off, len)
            val n = ioctl(if (index == 0x471) 0x8000A000.toInt() else 0x8000A004.toInt(), m, len, "Загрузка ${index.toString(16)}")
            if (n != len) throw IOException("Загрузка ${index.toString(16)}: передано $n из $len")
        }

        override fun resetPipes() { try { ioctl(0x8000A008.toInt(), buffer(1).apply { setByte(0, 2) }, 1, "Сброс каналов") } catch (_: IOException) {} }

        override fun close() {
            if (closed) return
            closed = true
            inPipe?.let(k::CloseHandle); outPipe?.let(k::CloseHandle); k.CloseHandle(ctrl); k.CloseHandle(event)
        }
    }

    private companion object {
        const val RW = 0xC0000000.toInt()
        val ID = Regex("""vid_([0-9a-f]{4})&pid_([0-9a-f]{4})""", RegexOption.IGNORE_CASE)
        /** GUID_DEVINTERFACE_USB_DEVICE {A5DCBF10-6530-11D2-901F-00C04FB951ED}. */
        val USB_DEVICE = Memory(16).apply {
            setInt(0, 0xA5DCBF10.toInt()); setShort(4, 0x6530); setShort(6, 0x11D2)
            write(8, byteArrayOf(0x90.toByte(), 0x1F, 0, 0xC0.toByte(), 0x4F, 0xB9.toByte(), 0x51, 0xED.toByte()), 0, 8)
        }
    }
}

/** Общие правила: PID до 0x0100 — загруженная система, младший бит bcdUSB — признак Loader. */
internal fun describe(path: String, port: String, pid: Int, serial: String?, bcdUsb: Int?, bcdDevice: Int, blocker: Blocker?): UsbDevice {
    val mode = when {
        pid < 0x100 -> DeviceMode.ANDROID
        bcdUsb == null -> DeviceMode.UNKNOWN
        bcdUsb and 1 == 1 -> DeviceMode.LOADER
        else -> DeviceMode.MASKROM
    }
    return UsbDevice(path, port, pid, mode, serial, bcdDevice, blocker.takeIf { mode != DeviceMode.ANDROID })
}
