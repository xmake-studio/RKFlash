package ru.rkflash.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import ru.rkflash.core.*
import ru.rkflash.ui.*
import java.io.File
import java.util.concurrent.Executors

private class FakePlatform(override val usb: UsbBackend, override val isAndroid: Boolean = false) : Platform {
    val prefs = HashMap<String, String>(); var busyCalls = 0; var next: Source? = null; val saved = HashMap<String, java.io.ByteArrayOutputStream>()
    override suspend fun pickFile(title: String) = next
    override suspend fun pickSave(name: String) = Target(name) { java.io.ByteArrayOutputStream().also { saved[name] = it } }
    override suspend fun pickFolder(title: String) = Folder("out") { n -> java.io.ByteArrayOutputStream().also { saved[n] = it } }
    override fun fixLabel(d: UsbDevice) = "Установить драйвер"
    override fun fixAccess(d: UsbDevice) {}
    override fun rebootToLoader(d: UsbDevice) {}
    override fun setBusy(busy: Boolean, text: String) { busyCalls++ }
    override fun getPref(key: String) = prefs[key]
    override fun putPref(key: String, value: String) { prefs[key] = value }
}

private class ListUsb(private val l: List<UsbDevice>) : UsbBackend { override fun list() = l; override fun open(d: UsbDevice) = error("не открывается") }

/** Экраны рисуются без окна; снимки складываются в build/shots. */
class UiTest {
    private val dir = File(System.getProperty("rkflash.shots")).apply { mkdirs() }

    private fun ui(platform: Platform, block: suspend (AppState) -> Unit) {
        val ex = Executors.newSingleThreadExecutor(); val main = ex.asCoroutineDispatcher()
        try { runBlocking(main) { val job = SupervisorJob(); val s = AppState(platform, CoroutineScope(main + job)); block(s); job.cancel() } } finally { ex.shutdownNow() }
    }

    private suspend fun until(what: String, ok: () -> Boolean) { repeat(400) { if (ok()) return; delay(20) }; fail("не дождались: $what") }

    private fun shot(name: String, s: AppState, w: Int = 1000, h: Int = 780, dark: Boolean = false) {
        s.dark = dark
        val scene = ImageComposeScene(w, h, Density(1f)) { App(s) }
        try { scene.render(0); scene.render(500_000_000L); File(dir, "$name.png").writeBytes(scene.render(900_000_000L).encodeToData()!!.bytes) } finally { scene.close() }
    }

    @Test fun `прошивка через интерфейс`() = ui(FakePlatform(FakeDevice())) { s ->
        until("устройство") { s.device != null }
        s.openFirmware(BytesSource("update.img", Build.firmware()))
        until("контрольная сумма") { s.checksum == Checksum.Ok }
        shot("1-готово", s); shot("1-готово-тёмная", s, dark = true); shot("1-телефон", s, 400, 800)
        s.setVerifyPref(true); s.flash(); assertTrue(s.busy)
        until("итог") { s.job?.result != null }
        assertTrue("${s.job!!.result}", s.job!!.result is JobUi.Result.Ok)
        shot("3-успех", s); s.closeJob()
        s.page = Page.TOOLS; s.readFacts(); until("сведения") { s.facts != null }; shot("5-инструменты", s, h = 1500)
        s.page = Page.PARTS; s.rowsFromDevice(); until("разделы") { s.rows.size == 4 }; s.readPart("boot", 0x6000, 0x2000); until("чтение") { s.job?.result != null }
        s.closeJob(); s.rowsFromFirmware(); s.rows[0].selected = true; shot("4-разделы", s, h = 1250); shot("4-разделы-телефон", s, 400, 1500)
        s.unpack(); until("распаковка") { s.job?.result != null }; assertTrue(s.job!!.result is JobUi.Result.Ok)
        s.closeJob(); s.page = Page.LOG; delay(50); shot("6-журнал", s)
    }

    @Test fun `ошибки и ожидание`() {
        ui(FakePlatform(ListUsb(emptyList()))) { s -> delay(100); shot("0-пусто", s) }
        val d = UsbDevice("x", "1", 0x350E, DeviceMode.MASKROM, blocker = Blocker.NO_DRIVER)
        ui(FakePlatform(ListUsb(listOf(d)))) { s -> until("устройство") { s.device != null }; shot("0-нет-драйвера", s) }
        ui(FakePlatform(ListUsb(listOf(d.copy(blocker = null), UsbDevice("y", "2", 6, DeviceMode.ANDROID, "ABC"))))) { s ->
            until("устройство") { s.devices.size == 2 }; s.choose(s.devices[1]); shot("0-два-устройства", s) }
        ui(FakePlatform(FakeDevice(DeviceMode.LOADER, chip = "3588", pid = 0x350B))) { s ->
            until("устройство") { s.device != null }; s.openFirmware(BytesSource("update.img", Build.firmware())); until("файл") { s.firmware != null }; shot("2-чужая", s)
            s.flash(); until("итог") { s.job?.result != null }
            assertTrue((s.job!!.result as JobUi.Result.Failed).message.startsWith("Прошивка для RK3576")); shot("3-ошибка", s)
        }
    }

    @Test fun `adb не трогает чужие устройства`() {
        assertEquals("0a40", Adb.pick(listOf("phone", "0a40"), "0A40"))
        assertNull(Adb.pick(listOf("phone"), "0A40"))
        assertNull(Adb.pick(listOf("phone", "x"), null))
    }

    @Test fun `ход прошивки`() = ui(FakePlatform(FakeDevice())) { s ->
        until("устройство") { s.device != null }
        s.openFirmware(BytesSource("update.img", Build.firmware())); until("файл") { s.firmware != null }
        s.flash()
        s.job!!.apply { stage = Stage.WRITE; item = "rootfs"; done = 2_710_000_000; total = 6_576_398_848; speed = 30_400_000 }
        shot("2-ход", s); shot("2-ход-тёмная", s, dark = true); s.cancel(); until("итог") { s.job?.result != null }
    }
}
