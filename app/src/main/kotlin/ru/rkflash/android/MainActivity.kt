package ru.rkflash.android

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.*
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.*
import ru.rkflash.core.*
import ru.rkflash.ui.*
import java.io.FileInputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Состояние живёт вместе с процессом: поворот экрана и перезапуск окна не прерывают прошивку. */
class Host(private val app: Context) : Platform {
    var activity: MainActivity? = null
    private val manager = app.getSystemService(UsbManager::class.java)
    private val android = AndroidUsb(manager, ::permit)
    override val usb: UsbBackend = android
    override val isAndroid = true
    private val prefs = app.getSharedPreferences("rkflash", Context.MODE_PRIVATE)
    var pending: CompletableDeferred<Uri?>? = null

    private suspend fun ask(start: MainActivity.() -> Unit): Uri? {
        val a = activity ?: return null
        pending?.complete(null)
        val d = CompletableDeferred<Uri?>(); pending = d
        a.start()
        return d.await()
    }

    override suspend fun pickFile(title: String): Source? = ask { pickOpen.launch(arrayOf("*/*")) }?.let { uri ->
        withContext(Dispatchers.IO) {
            val pfd = try { app.contentResolver.openFileDescriptor(uri, "r") } catch (e: Exception) { null } ?: throw RkException("Не удалось открыть файл", "Скопируйте его в память планшета или на SD-карту.")
            val s = FileInputStream(pfd.fileDescriptor)
            try { s.channel.position(0); ChannelSource(displayName(uri), s.channel) { s.close(); pfd.close() } } catch (e: java.io.IOException) {
                pfd.close(); throw RkException("Файл из этого источника нельзя прошить напрямую", "Скачайте его в память планшета и выберите снова.", e)
            }
        }
    }

    private fun displayName(uri: Uri) = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "файл"
    private fun out(uri: Uri): OutputStream = app.contentResolver.openOutputStream(uri, "wt") ?: throw RkException("Не удалось создать файл")

    override suspend fun pickSave(name: String) = ask { pickCreate.launch(name) }?.let { Target(displayName(it)) { out(it) } }
    override suspend fun pickFolder(title: String) = ask { pickTree.launch(null) }?.let { tree ->
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        Folder(displayName(dir)) { n -> out(DocumentsContract.createDocument(app.contentResolver, dir, "application/octet-stream", n) ?: throw RkException("Не удалось создать файл $n")) }
    }

    override fun fixLabel(d: UsbDevice) = "Разрешить доступ"

    /** После запуска загрузчика устройство подключается заново, и Android спрашивает разрешение ещё раз. */
    override fun fixAccess(d: UsbDevice) { if (!permit(d.path)) throw RkException("Доступ к устройству не разрешён", "Нажмите «Разрешить доступ» и подтвердите запрос системы.") }

    fun permit(path: String): Boolean {
        val dev = android.find(path) ?: return false
        if (manager.hasPermission(dev)) return true
        val done = CountDownLatch(1); var ok = false
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { ok = manager.hasPermission(dev); done.countDown() } }
        val filter = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED) else @Suppress("UnspecifiedRegisterReceiverFlag") app.registerReceiver(r, filter)
        try {
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            manager.requestPermission(dev, PendingIntent.getBroadcast(app, 0, Intent(ACTION).setPackage(app.packageName), flags))
            done.await(60, TimeUnit.SECONDS)
        } finally { app.unregisterReceiver(r) }
        return ok
    }

    override val canRebootToLoader = false
    override fun rebootToLoader(d: UsbDevice) = throw RkException("С планшета это недоступно", "Войдите в режим прошивки кнопкой на устройстве.")

    override fun setBusy(busy: Boolean, text: String) {
        activity?.runOnUiThread { activity?.keepScreen(busy) }
        val i = Intent(app, FlashService::class.java).putExtra("text", text)
        // Служба не даёт Android остановить прошивку, если пользователь свернёт приложение.
        if (busy) runCatching { app.startForegroundService(i) } else app.stopService(i)
    }

    override fun getPref(key: String): String? = prefs.getString(key, null)
    override fun putPref(key: String, value: String) = prefs.edit().putString(key, value).apply()

    companion object {
        private const val ACTION = "ru.rkflash.USB_PERMISSION"
        lateinit var host: Host; lateinit var state: AppState
        fun get(c: Context): AppState { if (!::state.isInitialized) { host = Host(c.applicationContext); state = AppState(host, CoroutineScope(SupervisorJob() + Dispatchers.Main)) }; return state }
    }
}

class MainActivity : ComponentActivity() {
    private fun got(u: Uri?) { Host.host.pending?.complete(u); Host.host.pending = null }
    val pickOpen = registerForActivityResult(ActivityResultContracts.OpenDocument(), ::got)
    val pickCreate = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream"), ::got)
    val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree(), ::got)
    private val notify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val state = Host.get(this)
        Host.host.activity = this
        keepScreen(state.busy)
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null) notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        setContent { App(state) }
    }
    override fun onDestroy() { if (Host.host.activity === this) Host.host.activity = null; super.onDestroy() }
    fun keepScreen(on: Boolean) { if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
}

class FlashService : Service() {
    private var lock: PowerManager.WakeLock? = null
    override fun onBind(i: Intent?) = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("work", "Ход прошивки", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_note).setContentTitle(i?.getStringExtra("text") ?: "RKFlash").setContentText("Не отключайте кабель").setOngoing(true).setContentIntent(open).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) else startForeground(1, n)
        if (lock == null) lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rkflash:work").apply { acquire(3 * 3600_000L) }
        return START_NOT_STICKY
    }
    override fun onDestroy() { lock?.release(); lock = null; super.onDestroy() }
}
