package ru.rkflash.android

import android.hardware.usb.*
import android.os.Build
import ru.rkflash.core.*
import ru.rkflash.core.UsbDevice as RkDevice
import java.io.IOException

/** Android: штатный USB Host API. Root и драйверы не нужны, только разрешение пользователя. */
class AndroidUsb(private val manager: UsbManager, private val permit: (String) -> Boolean) : UsbBackend {
    override fun requestAccess(d: RkDevice) = permit(d.path)

    /** bcdUSB есть только в «сырых» дескрипторах, поэтому устройство приходится открывать; ответ запоминаем. */
    private val modes = HashMap<String, Pair<Int, Int>>()

    fun find(path: String): UsbDevice? = manager.deviceList[path]

    override fun list(): List<RkDevice> = synchronized(modes) {
        val all = manager.deviceList.values.filter { it.vendorId == ROCKCHIP_VID }
        modes.keys.retainAll(all.map { it.deviceName }.toSet())
        all.map { d ->
            val allowed = manager.hasPermission(d)
            val v = if (allowed) modes[d.deviceName] ?: read(d)?.also { modes[d.deviceName] = it } else null
            val mode = when { d.productId < 0x100 -> DeviceMode.ANDROID; v == null -> DeviceMode.MASKROM.takeIf { !allowed } ?: DeviceMode.UNKNOWN; v.first and 1 == 1 -> DeviceMode.LOADER; else -> DeviceMode.MASKROM }
            RkDevice(d.deviceName, port(d), d.productId, mode, if (allowed) runCatching { d.serialNumber }.getOrNull() else null, v?.second ?: 0,
                Blocker.NO_PERMISSION.takeIf { !allowed && mode != DeviceMode.ANDROID })
        }
    }

    /** Android не сообщает номер порта. Имя узла меняется при переподключении, шина и чип — нет. */
    private fun port(d: UsbDevice) = "USB ${d.deviceName.substringBeforeLast('/').substringAfterLast('/')}, %04X".format(d.productId)

    private fun read(d: UsbDevice): Pair<Int, Int>? {
        val c = manager.openDevice(d) ?: return null
        try { val r = c.rawDescriptors ?: return null; return if (r.size < 18) null else (at(r, 2) to at(r, 12)) } finally { c.close() }
    }
    private fun at(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    override fun open(d: RkDevice): UsbLink {
        val dev = find(d.path) ?: throw IOException("устройство отключено")
        if (!manager.hasPermission(dev)) throw IOException("нет разрешения на доступ к USB")
        return Link(dev, manager.openDevice(dev) ?: throw IOException("не удалось открыть USB"))
    }

    private class Link(private val dev: UsbDevice, private val c: UsbDeviceConnection) : UsbLink {
        private var iface: UsbInterface? = null
        private lateinit var epIn: UsbEndpoint
        private lateinit var epOut: UsbEndpoint
        // До Android 9 система молча обрезала передачу до 16 КБ.
        private val chunk = if (Build.VERSION.SDK_INT >= 28) 128 * 1024 else 16 * 1024

        private fun claim() {
            if (iface != null) return
            val all = (0 until dev.interfaceCount).map(dev::getInterface)
            val i = all.firstOrNull { it.interfaceClass == 0xFF && it.interfaceSubclass == 6 && it.interfaceProtocol == 5 } ?: all.firstOrNull { it.interfaceClass == 0xFF } ?: throw IOException("нет интерфейса Rockusb")
            val eps = (0 until i.endpointCount).map(i::getEndpoint).filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }
            epIn = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } ?: throw IOException("нет канала приёма")
            epOut = eps.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } ?: throw IOException("нет канала передачи")
            if (!c.claimInterface(i, true)) throw IOException("интерфейс занят")
            iface = i
        }

        override fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) {
            claim()
            var p = 0
            while (p < len) {
                val n = minOf(chunk, len - p)
                if (c.bulkTransfer(epOut, buf, off + p, n, timeoutMs) != n) throw IOException("запись: устройство не отвечает")
                p += n
            }
        }

        override fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
            claim()
            val tail = ByteArray(512)
            var p = 0
            while (p < len) {
                // Приём должен быть кратен пакету, поэтому неполный хвост читаем во временный буфер.
                val n = minOf(chunk, (len - p) / 512 * 512)
                val r = if (n > 0) c.bulkTransfer(epIn, buf, off + p, n, timeoutMs) else c.bulkTransfer(epIn, tail, 0, 512, timeoutMs)
                if (r < 0) throw IOException("чтение: устройство не отвечает")
                if (n == 0) { val k = minOf(r, len - p); tail.copyInto(buf, off + p, 0, k); return p + k }
                p += r
                if (r < n) break
            }
            return p
        }

        override fun bootRequest(index: Int, buf: ByteArray, off: Int, len: Int) {
            if (c.controlTransfer(0x40, 0x0C, 0, index, buf, off, len, 5000) != len) throw IOException("загрузка ${index.toString(16)}: чип не ответил")
        }

        override fun resetPipes() {
            if (iface == null) return
            for (e in listOf(epIn, epOut)) c.controlTransfer(0x02, 0x01, 0, e.address, null, 0, 1000)
        }

        override fun close() { iface?.let(c::releaseInterface); c.close() }
    }
}
