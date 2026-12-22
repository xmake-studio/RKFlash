package ru.rkflash.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import ru.rkflash.core.*
import ru.rkflash.ui.*
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.io.File
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import javax.swing.JFileChooser
import javax.swing.UIManager

class DesktopPlatform : Platform {
    var frame: Frame? = null
    override val usb: UsbBackend = if (isWindows) WindowsUsb() else LinuxUsb()
    override val isAndroid = false
    private val prefs = Preferences.userRoot().node("rkflash")

    private fun dialog(title: String, mode: Int, name: String? = null): File? = FileDialog(frame, title, mode).run {
        file = name; isVisible = true
        if (file == null) null else File(directory, file)
    }
    override suspend fun pickFile(title: String) = dialog(title, FileDialog.LOAD)?.let(::fileSource)
    override suspend fun pickSave(name: String) = dialog("Сохранить", FileDialog.SAVE, name)?.let { f -> Target(f.name) { f.outputStream() } }
    override suspend fun pickFolder(title: String): Folder? = JFileChooser().run {
        dialogTitle = title; fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; approveButtonText = "Выбрать"
        if (showOpenDialog(frame) == JFileChooser.APPROVE_OPTION) selectedFile.let { d -> Folder(d.name) { File(d, it).outputStream() } } else null
    }

    override fun fixLabel(d: UsbDevice) = if (!isWindows) "Разрешить доступ" else if (DriverSetup.bundled) "Установить драйвер" else "Как установить драйвер"
    override fun fixAccess(d: UsbDevice) = if (isWindows) DriverSetup.install() else LinuxSetup.install()
    override fun rebootToLoader(d: UsbDevice) = Adb.rebootToLoader(d.serial)

    private var awake: Process? = null
    override fun setBusy(busy: Boolean, text: String) {
        if (isWindows) { SleepLock.set(busy); return }
        if (busy) awake = runCatching { ProcessBuilder("systemd-inhibit", "--what=sleep:idle", "--who=RKFlash", "--why=$text", "sleep", "7200").start() }.getOrNull()
        else { awake?.destroy(); awake = null }
    }

    override fun getPref(key: String): String? = prefs.get(key, null)
    override fun putPref(key: String, value: String) = prefs.put(key, value)
}

/** Запрещает Windows засыпать, пока идёт прошивка. */
private object SleepLock {
    @Suppress("FunctionName")
    private interface K : com.sun.jna.win32.StdCallLibrary { fun SetThreadExecutionState(flags: Int): Int }
    private val k by lazy { com.sun.jna.Native.load("kernel32", K::class.java) }
    fun set(on: Boolean) { k.SetThreadExecutionState(Int.MIN_VALUE or if (on) 1 else 0) }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    if (args.firstOrNull() == "--cli") return cli(args.drop(1))
    runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
    val platform = DesktopPlatform()
    val state = AppState(platform, CoroutineScope(SupervisorJob() + Dispatchers.Main))
    args.firstOrNull()?.let(::File)?.takeIf { it.isFile }?.let { state.openFirmware(fileSource(it)) }
    val icon = object {}.javaClass.getResourceAsStream("/icon.png")!!.use { BitmapPainter(ImageIO.read(it).toComposeImageBitmap()) }
    application(exitProcessOnExit = true) {
        var ask by remember { mutableStateOf(false) }
        Window({ if (state.busy) ask = true else exitApplication() }, rememberWindowState(width = 1000.dp, height = 780.dp, position = WindowPosition(androidx.compose.ui.Alignment.Center)), title = "RKFlash", icon = icon) {
            LaunchedEffect(Unit) { platform.frame = window; window.minimumSize = Dimension(420, 520) }
            val drop = remember {
                object : DragAndDropTarget {
                    override fun onDrop(event: DragAndDropEvent): Boolean {
                        val t = event.awtTransferable
                        if (!t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false
                        val f = (t.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).firstOrNull() as? File ?: return false
                        if (!f.isFile || state.busy) return false
                        state.page = Page.FLASH; state.openFirmware(fileSource(f)); return true
                    }
                }
            }
            Box(Modifier.fillMaxSize().dragAndDropTarget({ true }, drop)) {
                App(state)
                if (ask) RkTheme(state.dark) { Confirm("Прервать и выйти?", "Идёт работа с устройством. Если закрыть программу сейчас, оно может не включиться до повторной прошивки.", "Выйти", true, { ask = false }) { exitApplication() } }
            }
        }
    }
}
