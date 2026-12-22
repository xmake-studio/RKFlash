package ru.rkflash.desktop

import java.io.File
import java.util.concurrent.TimeUnit

internal val isWindows = System.getProperty("os.name").startsWith("Windows")

/** Папка с файлами рядом с программой (драйвер, adb, правило udev). */
internal fun resource(name: String): File? {
    val dirs = listOfNotNull(System.getProperty("compose.application.resources.dir"), System.getProperty("rkflash.resources"))
    return dirs.map { File(it, name) }.firstOrNull { it.exists() }
}

internal fun run(vararg cmd: String, seconds: Long = 30): Pair<Int, String> {
    val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
    p.outputStream.close()
    // Сервер adb остаётся в фоне и держит вывод открытым, поэтому читаем в отдельном потоке.
    val out = StringBuffer()
    val t = Thread { try { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } } catch (_: Exception) {} }.apply { isDaemon = true; start() }
    if (!p.waitFor(seconds, TimeUnit.SECONDS)) { p.destroyForcibly(); return -1 to "программа не ответила за $seconds с" }
    t.join(500)
    return p.exitValue() to out.toString().trim()
}

/** Перезагрузка работающей системы в режим прошивки. */
object Adb {
    private fun binary(): String {
        val exe = if (isWindows) "adb.exe" else "adb"
        val sdk = listOfNotNull(System.getenv("ANDROID_HOME"), System.getenv("ANDROID_SDK_ROOT"), System.getenv("LOCALAPPDATA")?.let { "$it\\Android\\Sdk" })
        return (sdk.map { File(it, "platform-tools/$exe") } + System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, exe) } + listOfNotNull(resource("adb/$exe")))
            .firstOrNull { it.isFile }?.path ?: throw ru.rkflash.core.RkException("Программа adb не найдена", if (isWindows) "Установите Android Platform Tools." else "Установите её: sudo apt install adb")
    }

    /** Windows отдаёт серийный номер заглавными буквами. Если он известен, но не найден, другое устройство брать нельзя: это может быть телефон. */
    internal fun pick(ids: List<String>, serial: String?) = if (serial != null) ids.firstOrNull { it.equals(serial, true) } else ids.singleOrNull()

    fun rebootToLoader(serial: String?) {
        val adb = binary()
        val list = run(adb, "devices").second.lines().map { it.split('\t') }.filter { it.size == 2 }
        val dev = pick(list.map { it[0] }, serial)?.let { id -> list.first { it[0] == id } }
            ?: throw ru.rkflash.core.RkException("Отладка по USB недоступна", "Включите на устройстве «Отладку по USB» или войдите в режим прошивки кнопкой Recovery/Maskrom.")
        if (dev[1] == "unauthorized") throw ru.rkflash.core.RkException("Устройство ждёт разрешения", "Подтвердите отладку по USB на экране устройства и повторите.")
        val (code, text) = run(adb, "-s", dev[0], "reboot", "loader")
        if (code != 0) throw ru.rkflash.core.RkException("Не удалось перезагрузить устройство", text)
    }
}

object DriverSetup {
    /** Драйвер проприетарный, поэтому в публичных сборках его нет: см. README. */
    val bundled get() = resource("driver/rockusb.inf") != null

    /** Ставит драйвер из комплекта; Windows спросит подтверждение администратора. */
    fun install() {
        val inf = resource("driver/rockusb.inf") ?: throw ru.rkflash.core.RkException("Нужен драйвер Rockchip", "Скачайте Rockchip DriverAssistant у производителя платы, запустите DriverInstall.exe, нажмите «Install Driver» и переподключите устройство.")
        val ps = "\$p = Start-Process pnputil.exe -ArgumentList '/add-driver','\"${inf.path.replace("'", "''")}\"','/install' -Verb RunAs -Wait -PassThru -WindowStyle Hidden; exit \$p.ExitCode"
        val (code, text) = run("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps, seconds = 180)
        // 259 — драйвер уже установлен и новее, 3010 — нужна перезагрузка.
        if (code !in setOf(0, 259, 3010)) throw ru.rkflash.core.RkException("Драйвер не установлен", "Разрешите запуск от имени администратора. ${text.lines().firstOrNull().orEmpty()}")
    }
}

object LinuxSetup {
    const val RULE = "SUBSYSTEM==\"usb\", ATTR{idVendor}==\"2207\", MODE=\"0666\", TAG+=\"uaccess\"\n"
    private const val PATH = "/etc/udev/rules.d/60-rkflash.rules"

    /** Разрешает доступ к устройствам Rockchip без root; пароль спросит pkexec. */
    fun install() {
        val script = "printf '%s' '${RULE}' > $PATH && udevadm control --reload && udevadm trigger --subsystem-match=usb --attr-match=idVendor=2207"
        val (code, text) = try { run("pkexec", "sh", "-c", script, seconds = 180) } catch (e: java.io.IOException) { -1 to (e.message ?: "") }
        if (code != 0) throw ru.rkflash.core.RkException("Правило доступа не установлено", "Выполните в терминале:\necho '${RULE.trim()}' | sudo tee $PATH && sudo udevadm control --reload && sudo udevadm trigger\n$text".trim())
    }
}
