package ru.rkflash.ui

import ru.rkflash.core.Source
import ru.rkflash.core.UsbBackend
import ru.rkflash.core.UsbDevice
import java.io.OutputStream

/** Место, куда сохраняется файл. */
class Target(val name: String, val open: () -> OutputStream)

/** Папка, в которой можно создавать файлы. */
class Folder(val name: String, val create: (String) -> OutputStream)

/** Всё, что зависит от операционной системы. */
interface Platform {
    val usb: UsbBackend
    val isAndroid: Boolean
    /** Перетаскивание файлов в окно. */
    val canDrop: Boolean get() = !isAndroid
    /** Можно ли из программы перевести работающую систему в режим прошивки. */
    val canRebootToLoader: Boolean get() = !isAndroid

    suspend fun pickFile(title: String): Source?
    suspend fun pickSave(name: String): Target?
    suspend fun pickFolder(title: String): Folder?

    /** Текст кнопки, которая устраняет проблему с доступом к устройству. */
    fun fixLabel(d: UsbDevice): String
    /** Ставит драйвер, правило доступа или запрашивает разрешение. Вызывается не из потока интерфейса. */
    fun fixAccess(d: UsbDevice)
    fun rebootToLoader(d: UsbDevice)

    /** Не даёт системе уснуть или остановить программу во время прошивки. */
    fun setBusy(busy: Boolean, text: String = "")

    fun getPref(key: String): String?
    fun putPref(key: String, value: String)
}
