package ru.rkflash.ui

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import ru.rkflash.core.*
import java.text.SimpleDateFormat
import java.util.Date

enum class Page(val title: String) { FLASH("Прошивка"), PARTS("Разделы"), TOOLS("Инструменты"), LOG("Журнал") }

sealed interface Checksum {
    data object None : Checksum
    data class Running(val done: Float) : Checksum
    data object Ok : Checksum
    data object Bad : Checksum
    data object Skipped : Checksum
}

/** Выполняемая или только что завершённая операция. */
class JobUi(val title: String, val kind: Kind, val steps: List<Stage>) {
    enum class Kind { FLASH, OTHER }
    var stage by mutableStateOf(Stage.CONNECT)
    var item by mutableStateOf("")
    var done by mutableStateOf(0L)
    var total by mutableStateOf(0L)
    /** Байт в секунду за последние секунды. */
    var speed by mutableStateOf(0L)
    var cancelling by mutableStateOf(false)
    var result by mutableStateOf<Result?>(null)
    var elapsed by mutableStateOf(0L)
    val fraction get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    val etaSeconds get() = if (speed > 0) (total - done) / speed else null

    sealed interface Result {
        data class Ok(val text: String) : Result
        data class Failed(val message: String, val hint: String?) : Result
        data object Cancelled : Result
    }
}

class PartRow(name: String, lba: Long?, val sectors: Long?, source: Source? = null) {
    var name by mutableStateOf(name)
    var address by mutableStateOf(lba?.hex() ?: "")
    var source by mutableStateOf(source)
    var selected by mutableStateOf(source != null)
    val lba: Long? get() = parseNumber(address)
}

/** Число в десятичном или шестнадцатеричном (0x…) виде. */
fun parseNumber(s: String): Long? = s.trim().let { t ->
    (if (t.startsWith("0x", true)) t.drop(2).toLongOrNull(16) else t.toLongOrNull())?.takeIf { it in 0..0xFFFFFFFFL }
}

class DeviceFacts(val rows: List<Pair<String, String>>)

class AppState(val platform: Platform, private val scope: CoroutineScope) {
    var page by mutableStateOf(Page.FLASH)
    var devices by mutableStateOf(emptyList<UsbDevice>()); private set
    private var chosenPort by mutableStateOf<String?>(null)
    val device: UsbDevice? get() = devices.firstOrNull { it.port == chosenPort } ?: devices.firstOrNull { it.flashable } ?: devices.firstOrNull()

    var firmware by mutableStateOf<Firmware?>(null); private set
    var checksum by mutableStateOf<Checksum>(Checksum.None); private set
    var opening by mutableStateOf(false); private set
    /** Отдельно выбранный загрузчик; если его нет, берётся загрузчик из прошивки. */
    var customLoader by mutableStateOf<Pair<String, Loader>?>(null); private set
    val loader: Loader? get() = customLoader?.second ?: firmware?.loader

    var verify by mutableStateOf(platform.getPref("verify") == "1")
    var reboot by mutableStateOf(platform.getPref("reboot") != "0")
    /** null — как в системе. */
    var dark by mutableStateOf(platform.getPref("dark")?.let { it == "1" })

    var job by mutableStateOf<JobUi?>(null); private set
    val busy get() = job != null && job!!.result == null
    var message by mutableStateOf<Pair<String, String?>?>(null)
    var working by mutableStateOf<String?>(null); private set
    val log = mutableStateListOf<String>()
    val rows = mutableStateListOf<PartRow>()
    var rowsFrom by mutableStateOf<String?>(null); private set
    private var rowsLayout by mutableStateOf<Parameter?>(null)
    val layout: Parameter? get() = rowsLayout
    var facts by mutableStateOf<DeviceFacts?>(null); private set

    private var md5Job: Job? = null
    @Volatile private var cancelFlag = false

    init {
        scope.launch {
            var seen: Set<String> = emptySet()
            while (true) {
                if (!busy) {
                    val now = withContext(Dispatchers.IO) { runCatching { platform.usb.list() }.getOrElse { emptyList() } }
                    if (now != devices) {
                        val keys = now.map { "${it.port}|${it.mode}" }.toSet()
                        now.filter { "${it.port}|${it.mode}" !in seen }.forEach { addLog("Подключено: ${deviceTitle(it)}, ${it.mode.title}") }
                        if (now.isEmpty() && devices.isNotEmpty()) addLog("Устройство отключено")
                        // Путь меняется и после запуска загрузчика, а устройство остаётся тем же.
                        if (keys != seen) facts = null
                        seen = keys; devices = now
                    }
                }
                delay(800)
            }
        }
    }

    fun choose(d: UsbDevice) { chosenPort = d.port; facts = null }

    fun setVerifyPref(v: Boolean) { verify = v; platform.putPref("verify", if (v) "1" else "0") }
    fun setRebootPref(v: Boolean) { reboot = v; platform.putPref("reboot", if (v) "1" else "0") }
    fun setDarkPref(v: Boolean) { dark = v; platform.putPref("dark", if (v) "1" else "0") }

    fun addLog(line: String) {
        val t = SimpleDateFormat("HH:mm:ss").format(Date())
        scope.launch { log += "$t  $line"; if (log.size > 2000) log.removeRange(0, 500) }
    }

    private fun fail(e: Throwable) {
        val (m, h) = explain(e)
        addLog("Ошибка: $m"); message = m to h
    }

    private fun explain(e: Throwable): Pair<String, String?> {
        generateSequence(e.cause) { it.cause }.lastOrNull()?.let { addLog("Причина: ${it.message ?: it.javaClass.simpleName}") }
        return if (e is RkException) e.message!! to e.hint else (e.message ?: e.javaClass.simpleName) to null
    }

    // ---------- Файлы ----------

    fun pickFirmware() = scope.launch { try { platform.pickFile("Выберите прошивку")?.let { openFirmware(it) } } catch (e: Exception) { fail(e) } }

    fun openFirmware(src: Source) {
        if (busy) return
        scope.launch {
            opening = true
            try {
                val fw = withContext(Dispatchers.IO) { Firmware.open(src) }
                md5Job?.cancelAndJoin()
                if (rowsFrom == FROM_FILE) clearRows()
                firmware?.close()
                firmware = fw
                addLog("Прошивка ${fw.fileName}: ${Chips.title(fw.chip)}, версия ${fw.version}, ${sizeText(fw.fileSize)}")
                startChecksum(fw)
            } catch (e: Exception) { src.close(); fail(e) } finally { opening = false }
        }
    }

    private fun startChecksum(fw: Firmware) {
        checksum = if (fw.hasChecksum) Checksum.Running(0f) else Checksum.None
        if (!fw.hasChecksum) return
        md5Job = scope.launch {
            val me = coroutineContext.job
            try {
                val ok = withContext(Dispatchers.IO) {
                    var shown = 0f
                    fw.verifyChecksum({ !me.isActive }) { p -> if (p - shown > 0.01f) { shown = p; scope.launch { if (checksum is Checksum.Running) checksum = Checksum.Running(p) } } }
                }
                checksum = if (ok) Checksum.Ok else Checksum.Bad
                addLog(if (ok) "Контрольная сумма прошивки совпала" else "Контрольная сумма прошивки НЕ совпала")
            } catch (_: CancellationException) { checksum = Checksum.Skipped
            } catch (_: CancelledException) { checksum = Checksum.Skipped
            } catch (e: Exception) { checksum = Checksum.Bad; addLog("Не удалось проверить файл: ${e.message}") }
        }
    }

    fun pickLoader() = scope.launch {
        try {
            platform.pickFile("Выберите загрузчик")?.use { s -> customLoader = s.name to withContext(Dispatchers.IO) { Loader.parse(s) } }
        } catch (e: Exception) { fail(e) }
    }
    fun resetLoader() { customLoader = null }

    // ---------- Операции ----------

    /** Запускает [body] с подключённым устройством и показывает ход работы. */
    private fun start(title: String, kind: JobUi.Kind, steps: List<Stage>, okText: String, after: () -> Unit = {}, body: (Session) -> Unit) {
        val d = device
        if (busy || d == null) return
        val ui = JobUi(title, kind, steps)
        job = ui; cancelFlag = false
        val mon = UiMonitor(ui)
        scope.launch {
            md5Job?.cancelAndJoin()
            addLog("— $title —")
            platform.setBusy(true, title)
            val t0 = System.nanoTime()
            ui.result = try {
                withContext(Dispatchers.IO) { Session(platform.usb, d, mon).use(body) }
                addLog(okText); JobUi.Result.Ok(okText)
            } catch (_: CancelledException) { addLog("Отменено"); JobUi.Result.Cancelled
            } catch (e: Exception) { val (m, h) = explain(e); addLog("Ошибка: $m"); JobUi.Result.Failed(m, h) }
            ui.elapsed = (System.nanoTime() - t0) / 1_000_000_000
            platform.setBusy(false)
            if (ui.result is JobUi.Result.Ok) after()
        }
    }

    private inner class UiMonitor(private val ui: JobUi) : Monitor {
        private val points = ArrayDeque<Pair<Long, Long>>()
        private var shown = 0L
        private var item = ""
        override val cancelled get() = cancelFlag
        override fun log(line: String) = addLog(line)
        override fun stage(stage: Stage) { points.clear(); shown = 0; scope.launch { ui.stage = stage; ui.item = ""; ui.done = 0; ui.total = 0; ui.speed = 0 } }
        override fun progress(item: String, done: Long, total: Long) {
            val now = System.nanoTime()
            points.addLast(now to done)
            while (points.size > 2 && now - points.first().first > 4_000_000_000) points.removeFirst()
            if (now - shown < 100_000_000 && done != total && item == this.item) return
            shown = now; this.item = item
            val (t, b) = points.first()
            val speed = if (now - t > 500_000_000) (done - b) * 1_000_000_000 / (now - t) else 0
            scope.launch { ui.item = item; ui.done = done; ui.total = total; if (speed > 0) ui.speed = speed }
        }
    }

    fun cancel() { cancelFlag = true; job?.cancelling = true }
    fun closeJob() { if (!busy) job = null }

    fun flash() {
        val fw = firmware ?: return
        val v = verify; val r = reboot
        start("Прошивка устройства", JobUi.Kind.FLASH, listOfNotNull(Stage.CONNECT, Stage.LOADER, Stage.WRITE, Stage.VERIFY.takeIf { v }, Stage.REBOOT.takeIf { r }),
            if (r) "Прошивка записана, устройство перезагружается" else "Прошивка записана") { it.flashFirmware(fw, v, r) }
    }

    fun fixAccess(d: UsbDevice) = background("Настраиваю доступ…") { platform.fixAccess(d) }
    fun rebootToLoader(d: UsbDevice) = background("Перевожу в режим прошивки…") { platform.rebootToLoader(d); addLog("Команда перезагрузки в режим прошивки отправлена") }

    private fun background(text: String, body: () -> Unit) {
        if (working != null || busy) return
        scope.launch {
            working = text
            try { withContext(Dispatchers.IO) { body() } } catch (e: Exception) { fail(e) } finally { working = null }
        }
    }

    // ---------- Разделы ----------

    fun clearRows() { rows.clear(); rowsFrom = null; rowsLayout = null }

    fun rowsFromFirmware() {
        val fw = firmware ?: return
        clearRows()
        rowsFrom = FROM_FILE; rowsLayout = fw.parameter
        val images = fw.flashItems
        val parts = fw.parameter?.partitions.orEmpty()
        parts.mapTo(rows) { p -> PartRow(p.name, p.lba, p.sectors, images.firstOrNull { it.lba == p.lba }?.let(fw::open)) }
        images.filter { i -> parts.none { it.lba == i.lba } }.mapTo(rows) { PartRow(it.name, it.lba, it.partSectors, fw.open(it)) }
        rows.forEach { it.selected = false }
    }

    fun rowsFromDevice() {
        var got = emptyList<Partition>()
        start("Чтение таблицы разделов", JobUi.Kind.OTHER, emptyList(), "Таблица разделов прочитана",
            after = { clearRows(); rowsFrom = "с устройства"; got.mapTo(rows) { PartRow(it.name, it.lba, it.sectors) }; job = null }) { s -> s.connect(loader); s.inspect(); got = s.partitions() }
    }

    /** parameter.txt или config.cfg от RKDevTool. */
    fun rowsFromFile() = scope.launch {
        try {
            val src = platform.pickFile("Выберите parameter.txt или config.cfg") ?: return@launch
            src.use {
                if (it.size > 1 shl 20) throw RkException("Это не файл разметки", "Нужен parameter.txt или config.cfg.")
                val b = withContext(Dispatchers.IO) { it.bytes(0, it.size.toInt()) }
                if (b.size > 3 && String(b, 0, 3) == "CFG") {
                    val list = ToolConfig.parse(b).filter { r -> r.name.lowercase() !in setOf("loader", "parameter") }
                    clearRows(); rowsFrom = "из ${it.name}"; list.mapTo(rows) { r -> PartRow(r.name, r.lba, null) }
                } else {
                    val p = Parameter.parse(b)
                    clearRows(); rowsFrom = "из ${it.name}"; rowsLayout = p; p.partitions.mapTo(rows) { r -> PartRow(r.name, r.lba, r.sectors) }
                }
            }
        } catch (e: Exception) { fail(e) }
    }

    fun addRow() { if (rowsFrom == null) rowsFrom = "вручную"; rows += PartRow("образ ${rows.size + 1}", null, null) }

    fun pickImage(r: PartRow) = scope.launch { try { platform.pickFile("Образ для раздела ${r.name}")?.let { r.source = it; r.selected = true } } catch (e: Exception) { fail(e) } }

    fun writeRows(withLoader: Boolean, withTable: Boolean) {
        val items = rows.filter { it.selected && it.source != null }.map { r ->
            WriteItem(r.name, r.lba ?: run { message = "Неверный адрес раздела «${r.name}»" to "Укажите номер сектора, например 0x4000."; return }, r.sectors, r.source!!)
        }
        val ld = loader; val table = rowsLayout.takeIf { withTable }; val lay = rowsLayout; val v = verify
        if (items.isEmpty() && !withLoader && table == null) return
        start("Запись разделов", JobUi.Kind.OTHER, emptyList(), "Выбранные разделы записаны") { s ->
            s.connect(ld); s.inspect()
            if (withLoader) s.writeLoader(ld ?: throw RkException("Загрузчик не выбран"))
            if (table != null) s.writeTable(table)
            if (items.isNotEmpty()) s.writeImages(items, v, lay)
        }
    }

    fun readPart(name: String, lba: Long, sectors: Long?) = scope.launch {
        val t = platform.pickSave("$name.img") ?: return@launch
        start("Сохранение «$name»", JobUi.Kind.OTHER, emptyList(), "Сохранено в файл ${t.name}") { s ->
            s.connect(loader); s.inspect()
            t.open().buffered(1 shl 20).use { s.readTo(name, lba, sectors ?: (s.flash.sectors - lba), it) }
        }
    }

    fun erasePart(name: String, lba: Long, sectors: Long?) =
        start("Очистка «$name»", JobUi.Kind.OTHER, emptyList(), "«$name»: данные стёрты") { s -> s.connect(loader); s.inspect(); s.erase(name, lba, sectors ?: (s.flash.sectors - lba)) }

    // ---------- Инструменты ----------

    fun readFacts() {
        var got: DeviceFacts? = null
        start("Чтение сведений", JobUi.Kind.OTHER, emptyList(), "Сведения прочитаны", after = { facts = got; job = null }) { s ->
            s.connect(loader); s.inspect()
            fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }
            val chip = s.io.chipInfo()
            got = DeviceFacts(listOf(
                "Чип" to (device?.chip ?: "—"), "Накопитель" to s.storageName, "Объём" to "%.1f ГБ (%d секторов)".format(s.flash.bytes / 1e9, s.flash.sectors),
                "Код чипа" to hex(chip), "ID памяти" to hex(s.io.flashId()), "Возможности" to s.capability.describe(),
            ))
        }
    }

    fun rebootDevice(kind: Reset) = start(when (kind) { Reset.NORMAL -> "Перезагрузка"; Reset.MASKROM -> "Переход в Maskrom"; Reset.POWER_OFF -> "Выключение" },
        JobUi.Kind.OTHER, emptyList(), "Команда отправлена", after = { job = null }) { it.connect(loader); it.reboot(kind) }

    fun switchStorage(st: Storage) = start("Выбор накопителя", JobUi.Kind.OTHER, emptyList(), "Выбран накопитель: ${st.title}") { s ->
        s.connect(loader)
        if (!s.capability.switchStorage) throw RkException("Этот чип не умеет переключать накопители")
        s.io.switchStorage(st)
        if (s.io.currentStorage() != st) throw RkException("${st.title}: накопитель не подключён или не отвечает")
    }

    fun eraseAll() = start("Полная очистка памяти", JobUi.Kind.OTHER, emptyList(), "Память устройства очищена") { s -> s.connect(loader); s.inspect(); s.erase("вся память", 0, s.flash.sectors) }

    fun unpack() = scope.launch {
        val fw = firmware ?: return@launch
        val dir = try { platform.pickFolder("Куда распаковать прошивку") } catch (e: Exception) { fail(e); null } ?: return@launch
        if (busy) return@launch
        val ui = JobUi("Распаковка прошивки", JobUi.Kind.OTHER, emptyList()); job = ui; cancelFlag = false
        val mon = UiMonitor(ui)
        ui.stage = Stage.READ
        ui.result = try {
            withContext(Dispatchers.IO) {
                val list = fw.items.filter { it.size > 0 }
                val total = list.sumOf { it.size }; var done = 0L
                val buf = ByteArray(1 shl 20)
                for (i in list) {
                    // Имя берём из файла прошивки, поэтому пути из него отбрасываем.
                    val name = i.file.substringAfterLast('/').substringAfterLast('\\').ifEmpty { i.name }
                    val src = fw.open(i)
                    dir.create(name).use { out ->
                        var p = 0L
                        while (p < i.size) {
                            if (cancelFlag) throw CancelledException()
                            val n = minOf(buf.size.toLong(), i.size - p).toInt()
                            src.read(p, buf, 0, n); out.write(buf, 0, n); p += n; done += n
                            mon.progress(name, done, total)
                        }
                    }
                }
            }
            addLog("Прошивка распакована в ${dir.name}"); JobUi.Result.Ok("Файлы сохранены в папку «${dir.name}»")
        } catch (_: CancelledException) { JobUi.Result.Cancelled } catch (e: Exception) { val (m, h) = explain(e); JobUi.Result.Failed(m, h) }
    }

    fun saveLog() = scope.launch {
        try { platform.pickSave("rkflash-log.txt")?.open?.invoke()?.use { it.write(log.joinToString("\n").toByteArray()) } } catch (e: Exception) { fail(e) }
    }

    companion object { const val FROM_FILE = "из прошивки" }
}

fun deviceTitle(d: UsbDevice) = d.chip ?: if (d.mode == DeviceMode.ANDROID) "Устройство Rockchip" else "Rockchip (PID %04X)".format(d.pid)
