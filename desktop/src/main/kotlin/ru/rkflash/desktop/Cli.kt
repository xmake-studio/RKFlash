package ru.rkflash.desktop

import ru.rkflash.core.*
import java.io.File
import kotlin.system.exitProcess

/** Работа без окна: RKFlash --cli list | flash <update.img> [--verify] [--no-reboot] | read <сектор> <количество> <файл>. */
internal fun cli(args: List<String>) {
    val out = java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true, if (isWindows) (System.getProperty("stdout.encoding") ?: System.getProperty("native.encoding")) else "UTF-8")
    val usb: UsbBackend = if (isWindows) WindowsUsb(if ("--all" in args) null else ROCKCHIP_VID) else LinuxUsb()
    val mon = object : Monitor {
        var last = -1
        override val cancelled = false
        override fun log(line: String) = out.println(line)
        override fun stage(stage: Stage) { last = -1; out.println("[${stage.title}]") }
        override fun progress(item: String, done: Long, total: Long) { val p = if (total > 0) (done * 100 / total).toInt() else 0; if (p / 10 != last) { last = p / 10; out.println("  $p% $item") } }
    }
    fun device() = usb.list().firstOrNull { it.flashable && it.blocker == null } ?: throw RkException("Устройство в режиме прошивки не найдено")
    try {
        when (args.firstOrNull()) {
            "list" -> usb.list().ifEmpty { out.println("Устройств Rockchip нет"); emptyList() }.forEach { out.println("${it.chip ?: "PID %04X".format(it.pid)}  ${it.mode.title}  rev=%04X  serial=${it.serial}  порт=${it.port}  ${it.blocker ?: ""}".format(it.revision)) }
            "flash" -> Firmware.open(fileSource(File(args[1]))).use { fw ->
                val t = System.nanoTime()
                Session(usb, device(), mon).use { it.flashFirmware(fw, "--verify" in args, "--no-reboot" !in args) }
                out.println("Готово за ${(System.nanoTime() - t) / 1_000_000_000} с")
            }
            "read" -> Session(usb, device(), mon).use { s -> s.connect(null); s.inspect(); File(args[3]).outputStream().use { s.readTo("участок", args[1].toLong(), args[2].toLong(), it) } }
            else -> out.println("Команды: list | flash <update.img> [--verify] [--no-reboot] | read <сектор> <количество> <файл>")
        }
    } catch (e: RkException) {
        out.println("Ошибка: ${e.message}"); e.hint?.let(out::println); generateSequence(e.cause) { it.cause }.forEach { out.println("  причина: $it") }
        exitProcess(1)
    }
    exitProcess(0)
}
