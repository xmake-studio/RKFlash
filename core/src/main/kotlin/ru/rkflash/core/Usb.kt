package ru.rkflash.core

import java.io.Closeable
import java.io.IOException

enum class DeviceMode(val title: String) {
    MASKROM("Maskrom"),
    LOADER("Loader"),
    /** Система загружена, доступна отладка (ADB) — прошивать нельзя, но можно перезагрузить в Loader. */
    ANDROID("Система загружена"),
    UNKNOWN("Неизвестный режим"),
}

/** Что мешает работать с найденным устройством. */
enum class Blocker { NO_DRIVER, NO_PERMISSION }

data class UsbDevice(
    /** Системный путь: меняется после каждого переподключения. */
    val path: String,
    /** Физический USB-порт: по нему устройство находится после переподключения. */
    val port: String,
    val pid: Int,
    val mode: DeviceMode,
    val serial: String? = null,
    /** bcdDevice из дескриптора; у чистого Maskrom это 1.00. */
    val revision: Int = 0,
    val blocker: Blocker? = null,
) {
    val chip: String? get() = Chips.byPid(pid)
    val flashable get() = (mode == DeviceMode.MASKROM || mode == DeviceMode.LOADER)
}

const val ROCKCHIP_VID = 0x2207

/** Открытое соединение. Любая ошибка обмена — [IOException]. */
interface UsbLink : Closeable {
    fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int)
    /** Возвращает число принятых байт (может быть меньше [len], если устройство ответило коротким пакетом). */
    fun read(buf: ByteArray, off: Int, len: Int, timeoutMs: Int): Int
    /** Управляющий запрос загрузки кода в Maskrom: [index] = 0x471 или 0x472, не больше 4096 байт. */
    fun bootRequest(index: Int, buf: ByteArray, off: Int, len: Int)
    fun resetPipes()
}

/** Доступ к USB конкретной ОС. */
interface UsbBackend {
    fun list(): List<UsbDevice>
    fun open(d: UsbDevice): UsbLink
    /** Просит у пользователя доступ к устройству и ждёт ответа. Нужен на Android после каждого переподключения. */
    fun requestAccess(d: UsbDevice): Boolean = false
}

object Chips {
    private val pids = mapOf(
        0x281A to "RK2818", 0x290A to "RK2918", 0x292A to "RK2928", 0x292C to "RK3026", 0x300A to "RK3066", 0x300B to "RK3168",
        0x301A to "RK3036", 0x310A to "RK3066B", 0x310B to "RK3188", 0x310C to "RK3126/RK3128", 0x310D to "RK3126", 0x320A to "RK3288",
        0x320B to "RK3228/RK3229", 0x320C to "RK3328", 0x330A to "RK3368", 0x330C to "RK3399", 0x330D to "PX30/RK3326", 0x330E to "RK3308",
        0x350A to "RK3566/RK3568", 0x350B to "RK3588", 0x350C to "RK3528", 0x350D to "RK3562", 0x350E to "RK3576", 0x350F to "RK3506",
        0x110A to "RV1108", 0x110B to "RV1126/RV1109", 0x110C to "RV1106/RV1103", 0x180A to "RK1808",
    )
    fun byPid(pid: Int) = pids[pid]
    fun title(code: String) = if (code.isEmpty()) "неизвестен" else if (code[0].isDigit()) "RK$code" else code

    /** Коды внутри прошивок, под которыми выходят совместимые чипы: «3566» в USB-таблице против «3568» в образе. */
    fun mismatch(firmware: String, pid: Int): Boolean {
        val known = byPid(pid) ?: return false
        // Сверяем только новые серии: у старых чипов коды в прошивках не совпадают с названиями.
        if (pid !in 0x3500..0x35FF || firmware.length != 4 || !firmware.all { it.isDigit() }) return false
        return firmware !in known
    }
}
