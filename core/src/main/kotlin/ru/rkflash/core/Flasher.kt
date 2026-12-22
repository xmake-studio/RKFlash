package ru.rkflash.core

import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

enum class Stage(val title: String) {
    CONNECT("Подключение"), LOADER("Загрузчик"), WRITE("Запись"), VERIFY("Проверка"), REBOOT("Перезагрузка"), READ("Чтение"), ERASE("Очистка")
}

/** Сообщает о ходе работы. Все вызовы приходят из рабочего потока. */
interface Monitor {
    val cancelled: Boolean
    fun log(line: String)
    fun stage(stage: Stage)
    /** [done] и [total] — байты на текущем этапе, [item] — раздел, который сейчас обрабатывается. */
    fun progress(item: String, done: Long, total: Long)
}

/** Один образ для записи. [maxSectors] — размер раздела, если известен. */
class WriteItem(val name: String, val lba: Long, val maxSectors: Long?, val source: Source)

/** Работа с одним подключённым устройством. */
class Session(private val usb: UsbBackend, private var device: UsbDevice, private val mon: Monitor, private val bootPauseMs: Long = 50) : Closeable {
    private var link: UsbLink? = null
    private lateinit var rk: Rockusb
    private var band = 32

    val io: Rockusb get() = rk
    lateinit var flash: FlashInfo private set
    lateinit var capability: Capability private set
    var storageName = ""; private set

    private fun check() { if (mon.cancelled) throw CancelledException() }

    // ---------- Подключение ----------

    /** Приводит устройство в состояние, когда оно принимает команды. В режиме Maskrom для этого нужен [loader]. */
    fun connect(loader: Loader?) {
        mon.stage(Stage.CONNECT)
        usb.list().firstOrNull { it.port == device.port }?.let { device = it }
        mon.log("Устройство: ${device.chip ?: "PID %04X".format(device.pid)}, режим ${device.mode.title}, порт ${device.port}")
        when (device.mode) {
            DeviceMode.LOADER -> attach()
            DeviceMode.MASKROM -> if (!alreadyBooted()) boot(loader ?: throw RkException(
                "Устройство в режиме Maskrom — сначала нужен загрузчик", "Выберите файл прошивки или загрузчик MiniLoaderAll.bin для этого чипа."))
            else -> throw RkException("Устройство не в режиме прошивки", "Переведите его в режим Loader или Maskrom.")
        }
        band = rk.transferSectors()
        // Старые загрузчики этой команды не знают — тогда работаем с базовым набором.
        capability = try { rk.capability() } catch (e: RkException) { rk.testReady(tries = 2); Capability(ByteArray(8)) }
        mon.log("Возможности: ${capability.describe()}; блок передачи ${band / 2} КБ")
    }

    private fun attach() {
        link?.close()
        val l = openRetry()
        link = l; rk = Rockusb(l, mon::log)
        rk.testReady(tries = 2)
    }

    private fun openRetry(): UsbLink {
        var last: Exception? = null
        repeat(4) {
            // Список в интерфейсе мог устареть: путь меняется при каждом переподключении, порт — нет.
            usb.list().firstOrNull { it.port == device.port }?.let { device = it }
            try { return usb.open(device) } catch (e: IOException) { last = e; Thread.sleep(500) }
        }
        throw RkException("Не удалось открыть устройство", "Закройте другие программы для прошивки (RKDevTool) и переподключите кабель.", last)
    }

    /** После прошлой операции в памяти чипа мог остаться рабочий загрузчик — второй раз его отправлять нельзя. */
    private fun alreadyBooted(): Boolean {
        if (device.serial == null && device.revision <= 0x100) return false
        return try { attach(); mon.log("Загрузчик уже запущен"); true } catch (e: RkException) { link?.close(); link = null; false }
    }

    private fun boot(loader: Loader) {
        if (Chips.mismatch(loader.chip, device.pid)) throw RkException(
            "Загрузчик для ${Chips.title(loader.chip)}, а подключён ${device.chip}", "Выберите прошивку именно для вашего устройства.")
        mon.log("Запускаю загрузчик ${loader.version} (${Chips.title(loader.chip)})")
        val l = openRetry()
        val parts = loader.boot471.map { 0x471 to it } + loader.boot472.map { 0x472 to it }
        val total = parts.sumOf { it.second.size.toLong() }
        var done = 0L
        try {
            for ((index, e) in parts) {
                check()
                mon.progress(if (index == 0x471) "Настройка памяти" else "Запуск загрузчика", done, total)
                Rockusb.sendBoot(l, index, loader.data(e), loader.crcOff, bootPauseMs)
                Thread.sleep(e.delayMs.toLong())
                done += e.size
            }
        } catch (e: IOException) {
            throw RkException("Чип не принял загрузчик", "Отключите устройство, снова войдите в режим Maskrom и повторите. Если не помогает — прошивка не от этого чипа или неисправна память DDR.", e)
        } finally { l.close() }
        Thread.sleep(1000)
        awaitDevice(30_000)
    }

    private fun awaitDevice(timeoutMs: Long) {
        var until = System.nanoTime() + timeoutMs * 1_000_000
        var asked: String? = null
        var last: Exception? = null
        while (System.nanoTime() < until) {
            check()
            val found = usb.list().firstOrNull { it.port == device.port && it.flashable }
            if (found?.blocker == Blocker.NO_PERMISSION && asked != found.path) {
                asked = found.path
                mon.progress("Подтвердите доступ к USB", 0, 0)
                if (usb.requestAccess(found)) until = System.nanoTime() + timeoutMs * 1_000_000
                continue
            }
            if (found != null && found.blocker == null) {
                try {
                    val l = usb.open(found)
                    try {
                        val r = Rockusb(l, {})
                        r.testReady(timeout = 2000)
                        link = l; rk = Rockusb(l, mon::log); device = found
                        mon.log("Загрузчик запущен")
                        return
                    } catch (e: Exception) { l.close(); throw e }
                } catch (e: IOException) { last = e } catch (e: RkException) { last = e }
            }
            Thread.sleep(300)
        }
        if (asked != null && last == null) throw RkException("Нет доступа к устройству после запуска загрузчика", "Повторите прошивку и подтвердите повторный запрос доступа к USB.")
        throw RkException("Загрузчик не запустился", "Отключите питание, снова войдите в режим Maskrom и повторите. Проверьте, что прошивка подходит к вашей плате.", last)
    }

    /** Определяет накопитель; нужен перед любой операцией с памятью. */
    fun inspect() {
        flash = rk.flashInfo()
        if (flash.sectors == 0L) throw RkException("Память устройства не определяется", "Накопитель (eMMC/UFS/SPI) не отвечает: проверьте его или выберите другой на вкладке «Инструменты».")
        val id = rk.flashId()
        storageName = when {
            id.ascii(0, 4) == "EMMC" -> "eMMC"
            id.ascii(0, 3) == "NOR" -> "SPI NOR"
            flash.lb == 8 -> "UFS"
            else -> (if (capability.switchStorage) runCatching { rk.currentStorage() }.getOrNull()?.title else null) ?: "память"
        }
        mon.log("Накопитель: $storageName, ${"%.1f".format(flash.bytes / 1e9)} ГБ" + if (flash.lb > 1) ", блоки ${flash.lb * SECTOR} байт" else "")
    }

    // ---------- Полная прошивка ----------

    fun flashFirmware(fw: Firmware, verify: Boolean, reboot: Boolean) {
        val loader = fw.loader ?: throw RkException("В прошивке нет загрузчика", "Файл собран неполностью — нужна другая прошивка.")
        connect(loader)
        checkChip(fw.chip)
        inspect()

        // Все проверки — до первой записи, чтобы неподходящий файл не испортил устройство.
        if (fw.parameter == null && !fw.isEnv) throw RkException("В прошивке нет таблицы разделов (parameter)", "Файл собран неполностью — нужна другая прошивка.")
        val gpt = fw.parameter?.takeIf { it.isGpt && !fw.isEnv }?.let { Gpt.build(it, flash.sectors, flash.lb) }
        val shift = if (fw.isEnv) 0L else legacyShift(fw.parameter)
        val items = fw.flashItems.map { WriteItem(it.name, it.lba!! + shift, it.partSectors, fw.open(it)) }
        val tail = fw.parameter?.takeIf { gpt != null }?.let { Gpt.tailSectors(it, flash.lb) } ?: 0
        items.forEach { checkFits(it, tail) }
        check()

        if (!fw.isEnv) writeIdb(loader)

        mon.stage(Stage.WRITE)
        val erase = eraseWorks()
        val total = items.sumOf { payload(it, erase) }
        if (gpt != null) {
            mon.log("Таблица разделов (GPT)")
            mon.progress("Таблица разделов", 0, total)
            writeGpt(gpt)
        } else fw.parameter?.takeIf { !fw.isEnv }?.let { writeParameter(it, shift) }
        var done = 0L
        for (it in items) { writeImage(it, done, total, erase); done += payload(it, erase) }

        if (verify) {
            mon.stage(Stage.VERIFY)
            if (gpt != null) verifyGpt(gpt)
            done = 0
            for (it in items) { verifyImage(it, done, total, erase); done += payload(it, erase) }
        }
        if (reboot) reboot()
    }

    private fun checkChip(chip: String) {
        val real = chipTag(rk.chipInfo(), 0)
        mon.log("Чип устройства: ${Chips.title(real)}, прошивка для ${Chips.title(chip)}")
        if (real.length == 4 && chip.length == 4 && real.all { it.isDigit() } && chip.all { it.isDigit() } && real != chip) throw RkException(
            "Прошивка для ${Chips.title(chip)}, а устройство на ${Chips.title(real)}", "Выберите прошивку именно для вашего устройства. Ничего записано не было.")
    }

    private fun checkFits(it: WriteItem, tail: Long) {
        val size = Sparse.open(it.source)?.expandedSize ?: it.source.size
        val limit = minOf(it.maxSectors ?: Long.MAX_VALUE, flash.sectors - tail - it.lba)
        if (limit <= 0 || ceilDiv(size, SECTOR.toLong()) > limit) throw RkException(
            "Образ «${it.name}» не помещается: нужно ${size / 1_000_000} МБ, есть ${maxOf(0, limit) * SECTOR / 1_000_000} МБ",
            "Прошивка не подходит к объёму памяти или разметке этого устройства.")
        if (it.lba % flash.lb != 0L) throw RkException("Раздел «${it.name}» не выровнен по блоку накопителя", "Эта прошивка не рассчитана на накопители UFS.")
    }

    fun writeLoader(loader: Loader) = writeIdb(loader)

    /** Сдвиг адресов для разметки без GPT на чипах, где первые 4 МБ открыты для записи. */
    private fun legacyShift(p: Parameter?) = if (p == null || p.isGpt || !capability.first4m) 0L else 0x2000L

    fun writeTable(p: Parameter) {
        mon.stage(Stage.WRITE)
        mon.log("Таблица разделов")
        if (p.isGpt) writeGpt(Gpt.build(p, flash.sectors, flash.lb)) else writeParameter(p, legacyShift(p))
    }

    private fun writeIdb(loader: Loader) {
        mon.stage(Stage.LOADER)
        if (!loader.hasNewIdb) {
            // Старый формат (RK3399, RK3288…) не поддерживаем: ошибка в нём оставит устройство без загрузки.
            if (device.mode == DeviceMode.LOADER) { mon.log("Загрузчик старого формата: оставляю тот, что уже на устройстве"); return }
            throw RkException("Загрузчик старого формата пока не поддерживается", "Переведите устройство в режим Loader: тогда программа обновит разделы, а загрузчик оставит прежним.")
        }
        val idb = loader.buildIdb()
        var base = 64L
        var size = ceilDiv(idb.size.toLong(), SECTOR.toLong())
        var step = maxOf(1024L, ceilDiv(size, 1024) * 1024)
        if (capability.idbByBlocks && flash.blockSectors > 0) {
            base = flash.blockSectors.toLong(); size = ceilDiv(size, base) * base; step = size
        }
        if (storageName == "SPI NOR") step = maxOf(0x280L, ceilDiv(base + step, 0x80) * 0x80) - base
        val data = idb.copyOf((size * SECTOR).toInt())
        mon.log("Загрузчик ${loader.version}: ${data.size / 1024} КБ, 2 копии")
        val total = data.size * 2L
        for (copy in 0..1) for (o in data.indices step band * SECTOR) {
            val n = minOf(band * SECTOR, data.size - o)
            mon.progress("Загрузчик", copy * data.size.toLong() + o, total)
            rk.writeLba(base + copy * step + o / SECTOR, n / SECTOR, data, o)
        }
        mon.progress("Загрузчик", total, total)
    }

    private fun gptBackupLba(g: Gpt.Image) = ceilDiv(flash.sectors, flash.lb.toLong()) * flash.lb - g.backup.size / SECTOR

    private fun writeGpt(g: Gpt.Image) {
        rk.writeLba(0, g.primary.size / SECTOR, g.primary)
        rk.writeLba(gptBackupLba(g), g.backup.size / SECTOR, g.backup)
    }

    private fun verifyGpt(g: Gpt.Image) {
        for ((lba, want) in listOf(0L to g.primary, gptBackupLba(g) to g.backup)) {
            val got = ByteArray(want.size)
            rk.readLba(lba, want.size / SECTOR, got)
            if (!got.contentEquals(want)) throw differs("таблица разделов")
        }
    }

    /** Разметка старых устройств: восемь копий parameter внутри своего раздела (8192 сектора). */
    private fun writeParameter(p: Parameter, shift: Long) {
        mon.log("Таблица разделов (parameter)")
        val bin = p.toBinary()
        val data = bin.copyOf(ceilDiv(bin.size.toLong(), SECTOR.toLong()).toInt() * SECTOR)
        for (i in 0L..7) rk.writeLba(shift + i * 0x400, data.size / SECTOR, data)
    }

    // ---------- Образы ----------

    private var eraseOk: Boolean? = null
    /** Умеет ли загрузчик стирать секторы. От этого зависит, нужно ли писать нули в «дыры» sparse-образов. */
    private fun eraseWorks() = eraseOk ?: (storageName == "eMMC").also { eraseOk = it }

    private fun payload(it: WriteItem, erase: Boolean) = Sparse.open(it.source)?.payload(!erase) ?: it.source.size

    /** Пишет отдельные образы. [layout] — разметка, из которой взяты адреса, если они взяты из файла. */
    fun writeImages(images: List<WriteItem>, verify: Boolean, layout: Parameter? = null) {
        val shift = legacyShift(layout)
        val items = images.map { WriteItem(it.name, it.lba + shift, it.maxSectors, it.source) }
        items.forEach { checkFits(it, 0) }
        mon.stage(Stage.WRITE)
        val erase = eraseWorks()
        val total = items.sumOf { payload(it, erase) }
        var done = 0L
        for (it in items) { writeImage(it, done, total, erase); done += payload(it, erase) }
        if (verify) {
            mon.stage(Stage.VERIFY); done = 0
            for (it in items) { verifyImage(it, done, total, erase); done += payload(it, erase) }
        }
    }

    private fun writeImage(it: WriteItem, base: Long, total: Long, erase: Boolean) {
        val sparse = Sparse.open(it.source)
        mon.log("Раздел ${it.name}: сектор ${it.lba.hex()}, ${sizeText(payload(it, erase))}")
        if (sparse != null && erase) eraseRange(it.lba, ceilDiv(sparse.expandedSize, SECTOR.toLong()))
        var done = 0L
        chunks(it, sparse, !erase) { pos, buf, len ->
            check()
            rk.writeLba(it.lba + pos / SECTOR, padded(buf, len), buf)
            done += len
            mon.progress(it.name, base + done, total)
        }
    }

    private fun verifyImage(it: WriteItem, base: Long, total: Long, erase: Boolean) {
        val back = ByteArray(band * SECTOR)
        var done = 0L
        chunks(it, Sparse.open(it.source), !erase) { pos, buf, len ->
            check()
            rk.readLba(it.lba + pos / SECTOR, padded(buf, len), back)
            for (i in 0 until len) if (back[i] != buf[i]) throw differs("раздел «${it.name}», смещение ${(pos + i).hex()}")
            done += len
            mon.progress(it.name, base + done, total)
        }
        mon.log("Раздел ${it.name}: совпадает")
    }

    private fun differs(what: String) = RkException("Проверка не пройдена: $what", "Данные на устройстве отличаются от файла. Повторите прошивку с другим кабелем; если ошибка останется — память устройства изношена.")

    /** Число секторов с учётом выравнивания; хвост буфера обнуляется. */
    private fun padded(buf: ByteArray, len: Int): Int {
        val unit = flash.lb * SECTOR
        val full = (len + unit - 1) / unit * unit
        if (full != len) buf.fill(0, len, full)
        return full / SECTOR
    }

    private fun chunks(it: WriteItem, sparse: Sparse?, zeroHoles: Boolean, sink: (Long, ByteArray, Int) -> Unit) {
        val step = band * SECTOR
        if (sparse != null) return sparse.forEach(step, zeroHoles, sink)
        // Файл читаем заранее в соседнем потоке, чтобы USB не ждал диск.
        class Piece(val pos: Long, val buf: ByteArray, val len: Int, val error: Throwable? = null)
        val ready = ArrayBlockingQueue<Piece>(3)
        val free = ArrayBlockingQueue<ByteArray>(5).also { q -> repeat(5) { q.put(ByteArray(step)) } }
        val reader = Thread({
            try {
                var p = 0L
                while (p < it.source.size) {
                    val b = free.take()
                    val n = minOf(step.toLong(), it.source.size - p).toInt()
                    it.source.read(p, b, 0, n)
                    ready.put(Piece(p, b, n)); p += n
                }
            } catch (_: InterruptedException) {
            } catch (e: Throwable) { try { ready.put(Piece(0, ByteArray(0), 0, e)) } catch (_: InterruptedException) {} }
        }, "rk-reader").apply { isDaemon = true; start() }
        try {
            var p = 0L
            while (p < it.source.size) {
                val x = ready.poll(60, TimeUnit.SECONDS) ?: throw RkException("Файл «${it.source.name}» не читается", "Скопируйте прошивку на внутренний диск и повторите.")
                x.error?.let { e -> throw e as? RkException ?: RkException("Ошибка чтения файла «${it.source.name}»", "Скопируйте прошивку на внутренний диск и повторите.", e) }
                sink(x.pos, x.buf, x.len); p += x.len
                free.put(x.buf)
            }
        } finally { reader.interrupt(); reader.join(2000) }
    }

    // ---------- Чтение, стирание, служебное ----------

    fun partitions(): List<Partition> {
        val head = ByteArray(64 * SECTOR)
        rk.readLba(0, 64, head)
        Gpt.parse(head)?.let { return it }
        // Без GPT ищем parameter: на устройствах с доступом к первым 4 МБ он сдвинут на 0x2000.
        for (at in longArrayOf(0x2000, 0)) {
            rk.readLba(at, 64, head)
            if (head.ascii(0, 4) == "PARM") return Parameter.parse(head).partitions.map { it.copy(lba = it.lba + at) }
        }
        throw RkException("На устройстве нет таблицы разделов", "Память пуста или повреждена. Прошейте устройство целиком файлом update.img.")
    }

    fun readTo(name: String, lba: Long, sectors: Long, out: OutputStream) {
        if (sectors <= 0 || lba + sectors > flash.sectors) throw RkException("Участок выходит за пределы памяти устройства")
        mon.stage(Stage.READ)
        mon.log("Читаю $name: сектор ${lba.hex()}, ${sizeText(sectors * SECTOR)}")
        val buf = ByteArray(band * SECTOR)
        var p = 0L
        while (p < sectors) {
            check()
            val want = minOf(band.toLong(), sectors - p)
            val n = minOf(ceilDiv(want, flash.lb.toLong()) * flash.lb, flash.sectors - lba - p).toInt()
            rk.readLba(lba + p, n, buf)
            out.write(buf, 0, (want * SECTOR).toInt())
            p += want
            mon.progress(name, p * SECTOR, sectors * SECTOR)
        }
    }

    fun erase(name: String, lba: Long, sectors: Long) {
        if (sectors <= 0 || lba + sectors > flash.sectors) throw RkException("Участок выходит за пределы памяти устройства")
        mon.stage(Stage.ERASE)
        mon.log("Стираю $name: сектор ${lba.hex()}, ${sizeText(sectors * SECTOR)}")
        eraseRange(lba, sectors) { mon.progress(name, it * SECTOR, sectors * SECTOR) }
    }

    private fun eraseRange(lba: Long, sectors: Long, tick: (Long) -> Unit = {}) {
        var p = 0L
        while (p < sectors) {
            check()
            val n = minOf(0x8000L, sectors - p)
            rk.eraseLba(lba + p, n.toInt()); p += n; tick(p)
        }
    }

    fun reboot(kind: Reset = Reset.NORMAL) {
        mon.stage(Stage.REBOOT)
        // Устройство может пропасть с шины раньше, чем ответит, — это не ошибка.
        try { rk.reset(kind) } catch (_: RkException) {}
        close()
    }

    override fun close() { link?.close(); link = null }
}

fun sizeText(b: Long) = when {
    b >= 1_000_000_000 -> "%.2f\u00A0ГБ".format(b / 1e9)
    b >= 1_000_000 -> "%.1f\u00A0МБ".format(b / 1e6)
    b >= 1000 -> "${b / 1000}\u00A0КБ"
    else -> "$b\u00A0Б"
}
