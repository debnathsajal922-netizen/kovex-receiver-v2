package com.kovex.receiver.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ImageReader
import android.media.RingtoneManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.StatFs
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.kovex.receiver.R
import com.kovex.receiver.ReceiverMainActivity
import com.kovex.receiver.core.KovexCrypto
import com.kovex.receiver.core.ReceiverPrefs
import com.kovex.receiver.core.ReceiverStateHolder
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class KovexReceiverService : Service() {

    companion object {
        val KOVEX_BT_UUID: UUID = UUID.fromString("8a9e2b10-4c5d-4e8a-9b3f-6c7d8e9f0a1b")
        val KOVEX_BLE_UUID: ParcelUuid = ParcelUuid.fromString("0000FE9F-0000-1000-8000-00805F9B34FB")
        const val WIFI_TCP_PORT = 48721
        const val UDP_DISCOVERY_PORT = 48722
        private const val MQTT_BROKER = "ssl://broker.hivemq.com:8883"
        private const val CHANNEL_ID = "kovex_receiver_v2_channel"
        private const val NOTIF_ID = 2002
    }

    inner class LocalBinder : Binder() {
        fun getService(): KovexReceiverService = this@KovexReceiverService
    }

    private val binder = LocalBinder()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newCachedThreadPool()

    private lateinit var prefs: ReceiverPrefs
    private lateinit var overlay: OverlayManager
    private lateinit var audioManager: AudioManager

    @Volatile private var running = true
    private var btServerSocket: BluetoothServerSocket? = null
    private var activeBtWriter: BufferedWriter? = null
    private var wifiServerSocket: ServerSocket? = null
    private var activeWifiWriter: BufferedWriter? = null
    private var udpSocket: DatagramSocket? = null
    private var mqttClient: MqttClient? = null
    private var bleAdvertiser: BluetoothLeAdvertiser? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    @Volatile private var livePreviewActive = false
    @Volatile private var livePreviewIntervalMs = 2000L

    private var sleepTimerRunnable: Runnable? = null
    private var audioTrack: AudioTrack? = null

    private var screenW = 1920
    private var screenH = 1080
    private var screenDensity = 320

    override fun onCreate() {
        super.onCreate()
        prefs = ReceiverPrefs(this)
        overlay = OverlayManager(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        detectScreenMetrics()

        createNotificationChannel()
        startForegroundCompat("Kovex Receiver v2.0 Active")

        ReceiverStateHolder.update {
            it.copy(roomId = prefs.roomId, pin = prefs.pin, internetEnabled = prefs.internetModeEnabled, wifiIp = getLocalIpv4())
        }

        startBluetoothServer()
        startBleBeacon()
        startWifiTcpServer()
        startUdpDiscoveryResponder()
        if (prefs.internetModeEnabled) connectMqtt()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        running = false
        stopLivePreview()
        stopBleBeacon()
        disconnectMqtt()
        try { btServerSocket?.close() } catch (_: Exception) {}
        try { wifiServerSocket?.close() } catch (_: Exception) {}
        try { udpSocket?.close() } catch (_: Exception) {}
        try { audioTrack?.release() } catch (_: Exception) {}
        overlay.destroyAll()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun detectScreenMetrics() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels.coerceAtLeast(720)
        screenH = dm.heightPixels.coerceAtLeast(480)
        screenDensity = dm.densityDpi.coerceAtLeast(160)
    }

    // ==================== 1. OFFLINE BLUETOOTH RFCOMM SERVER ====================

    @SuppressLint("MissingPermission")
    private fun startBluetoothServer() {
        thread(isDaemon = true, name = "KovexBTServer") {
            val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return@thread
            while (running) {
                try {
                    if (!adapter.isEnabled || !hasBtConnectPerm()) {
                        ReceiverStateHolder.update { it.copy(btRunning = false, btClientName = "") }
                        Thread.sleep(3000); continue
                    }
                    btServerSocket = adapter.listenUsingInsecureRfcommWithServiceRecord("KovexReceiver", KOVEX_BT_UUID)
                    ReceiverStateHolder.update { it.copy(btRunning = true) }
                    val socket: BluetoothSocket = btServerSocket?.accept() ?: continue
                    handleBtClient(socket)
                } catch (_: Exception) {
                    Thread.sleep(2000)
                } finally {
                    try { btServerSocket?.close() } catch (_: Exception) {}
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleBtClient(socket: BluetoothSocket) {
        val name = try { socket.remoteDevice?.name ?: socket.remoteDevice?.address ?: "Mobile" } catch (_: Exception) { "Mobile" }
        ReceiverStateHolder.update { it.copy(btClientName = name, lastAction = "BT Connected: $name") }
        try {
            val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
            activeBtWriter = writer
            while (running) {
                val line = reader.readLine() ?: break
                handleCommandJson(line)
            }
        } catch (_: Exception) {
        } finally {
            activeBtWriter = null
            try { socket.close() } catch (_: Exception) {}
            ReceiverStateHolder.update { it.copy(btClientName = "") }
        }
    }

    // ==================== 2. BLE BEACON ====================

    private val advCb = object : AdvertiseCallback() {}

    @SuppressLint("MissingPermission")
    private fun startBleBeacon() {
        try {
            val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter ?: return
            if (!adapter.isEnabled) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED
            ) return
            bleAdvertiser = adapter.bluetoothLeAdvertiser ?: return
            val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER).setConnectable(false).setTimeout(0).build()
            val data = AdvertiseData.Builder().setIncludeDeviceName(true).addServiceUuid(KOVEX_BLE_UUID).build()
            bleAdvertiser?.startAdvertising(settings, data, advCb)
        } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun stopBleBeacon() {
        try { bleAdvertiser?.stopAdvertising(advCb) } catch (_: Exception) {}
    }

    // ==================== 3. WI-FI TCP SERVER + UDP AUTO-DISCOVERY RESPONDER ====================

    private fun startUdpDiscoveryResponder() {
        thread(isDaemon = true, name = "KovexUdpResponder") {
            while (running) {
                try {
                    udpSocket = DatagramSocket(UDP_DISCOVERY_PORT).apply { broadcast = true }
                    val buf = ByteArray(256)
                    while (running) {
                        val pkt = DatagramPacket(buf, buf.size)
                        udpSocket?.receive(pkt) ?: break
                        val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        if (msg.contains("KOVEX_DISCOVER")) {
                            val reply = JSONObject().put("name", Build.MODEL).put("ip", getLocalIpv4()).toString().toByteArray(Charsets.UTF_8)
                            udpSocket?.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                        }
                    }
                } catch (_: Exception) {
                    Thread.sleep(3000)
                } finally {
                    try { udpSocket?.close() } catch (_: Exception) {}
                }
            }
        }
    }

    private fun startWifiTcpServer() {
        thread(isDaemon = true, name = "KovexWifiServer") {
            while (running) {
                try {
                    wifiServerSocket = ServerSocket(WIFI_TCP_PORT)
                    ReceiverStateHolder.update { it.copy(wifiIp = getLocalIpv4()) }
                    val client: Socket = wifiServerSocket?.accept() ?: continue
                    handleWifiClient(client)
                } catch (_: Exception) {
                    Thread.sleep(2000)
                } finally {
                    try { wifiServerSocket?.close() } catch (_: Exception) {}
                }
            }
        }
    }

    private fun handleWifiClient(socket: Socket) {
        ReceiverStateHolder.update { it.copy(wifiClientConnected = true, lastAction = "Wi-Fi Connected") }
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val writer = BufferedWriter(OutputStreamWriter(socket.outputStream, Charsets.UTF_8))
            activeWifiWriter = writer
            while (running) {
                val line = reader.readLine() ?: break
                handleCommandJson(line)
            }
        } catch (_: Exception) {
        } finally {
            activeWifiWriter = null
            try { socket.close() } catch (_: Exception) {}
            ReceiverStateHolder.update { it.copy(wifiClientConnected = false) }
        }
    }

    // ==================== 4. ENCRYPTED INTERNET MODE (MQTT TLS) ====================

    fun setInternetMode(enabled: Boolean) {
        prefs.internetModeEnabled = enabled
        ReceiverStateHolder.update { it.copy(internetEnabled = enabled) }
        if (enabled) connectMqtt() else disconnectMqtt()
    }

    fun regenerateRoomCredentials(): Pair<String, String> {
        val pair = prefs.regenerateCode()
        ReceiverStateHolder.update { it.copy(roomId = pair.first, pin = pair.second) }
        if (prefs.internetModeEnabled) { disconnectMqtt(); connectMqtt() }
        return pair
    }

    private fun connectMqtt() {
        ioExecutor.execute {
            try {
                disconnectMqtt()
                val cid = "kovex-rx-${prefs.roomId}-${System.currentTimeMillis() % 10000}"
                val client = MqttClient(MQTT_BROKER, cid, MemoryPersistence())
                val opts = MqttConnectOptions().apply {
                    isAutomaticReconnect = true; isCleanSession = true; connectionTimeout = 10; keepAliveInterval = 30
                }
                client.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        client.subscribe("kovex/v1/${prefs.roomId}/cmd", 0)
                        ReceiverStateHolder.update { it.copy(internetConnected = true, lastAction = "Cloud Online") }
                    }
                    override fun connectionLost(cause: Throwable?) {
                        ReceiverStateHolder.update { it.copy(internetConnected = false) }
                    }
                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        val enc = message?.payload?.toString(Charsets.UTF_8) ?: return
                        val dec = KovexCrypto.decrypt(enc, prefs.roomId, prefs.pin) ?: return
                        handleCommandJson(dec)
                    }
                    override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                })
                client.connect(opts)
                mqttClient = client
            } catch (_: Exception) {
                ReceiverStateHolder.update { it.copy(internetConnected = false) }
            }
        }
    }

    private fun disconnectMqtt() {
        try { mqttClient?.let { if (it.isConnected) it.disconnect(); it.close() } } catch (_: Exception) {}
        mqttClient = null
        ReceiverStateHolder.update { it.copy(internetConnected = false) }
    }

    private fun sendResponse(json: JSONObject) {
        val raw = json.toString()
        ioExecutor.execute {
            try { activeBtWriter?.let { synchronized(it) { it.write(raw); it.newLine(); it.flush() } } } catch (_: Exception) {}
            try { activeWifiWriter?.let { synchronized(it) { it.write(raw); it.newLine(); it.flush() } } } catch (_: Exception) {}
            try {
                val client = mqttClient
                if (prefs.internetModeEnabled && client != null && client.isConnected) {
                    val enc = KovexCrypto.encrypt(raw, prefs.roomId, prefs.pin)
                    client.publish("kovex/v1/${prefs.roomId}/resp", MqttMessage(enc.toByteArray(Charsets.UTF_8)))
                }
            } catch (_: Exception) {}
        }
    }

    // ==================== 5. COMMAND DISPATCHER ====================

    private fun handleCommandJson(raw: String) {
        try {
            val obj = JSONObject(raw)
            val cmd = obj.optString("cmd", "")
            ReceiverStateHolder.update { it.copy(lastAction = cmd) }
            when (cmd) {
                "PING" -> sendResponse(JSONObject().put("type", "PONG").put("device", Build.MODEL))
                "KEY" -> handleKey(obj.optString("key"))
                "SWIPE" -> KovexAccessibilityService.instance?.navigateDirection(obj.optString("dir"), screenW, screenH)
                "MOUSE_MOVE" -> overlay.moveCursor(obj.optDouble("dx", 0.0).toFloat(), obj.optDouble("dy", 0.0).toFloat(), screenW, screenH)
                "MOUSE_CLICK" -> KovexAccessibilityService.instance?.tapAt(overlay.cursorX, overlay.cursorY)
                "TAP_NORM" -> KovexAccessibilityService.instance?.tapAt(obj.optDouble("x", 0.5).toFloat() * screenW, obj.optDouble("y", 0.5).toFloat() * screenH)
                "TEXT" -> KovexAccessibilityService.instance?.insertTextIntoFocused(obj.optString("text", ""))
                "CLIPBOARD" -> mainHandler.post {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Kovex", obj.optString("text", "")))
                    overlay.showBannerMessage("Clipboard synced")
                }
                "VOL_UP" -> audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "VOL_DOWN" -> audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "MUTE" -> audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                "SET_MUTE" -> audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (obj.optBoolean("mute", true)) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
                "MEDIA" -> sendMediaKey(obj.optString("action"))
                "OPEN_URL" -> openUrl(obj.optString("url"))
                "LAUNCH_APP" -> launchApp(obj.optString("pkg"))
                "UNINSTALL_APP" -> uninstallApp(obj.optString("pkg"))
                "LIST_APPS" -> sendAppList()
                "DEVICE_INFO" -> sendDeviceInfo()
                "USAGE_HISTORY" -> sendUsageHistory()
                "CHILD_LOCK" -> overlay.setChildLock(obj.optBoolean("locked", false))
                "DIMMER" -> overlay.setDimmerLevel(obj.optInt("level", 0))
                "MESSAGE" -> overlay.showBannerMessage(obj.optString("text", ""))
                "SLEEP_TIMER" -> scheduleSleepTimer(obj.optInt("minutes", 0))
                "FIND_RING" -> playFindRing()
                "FILE_PUSH" -> handleIncomingFile(obj)
                "PHOTO_CLOSE" -> overlay.closePhotoViewer()
                "WB_STROKE" -> overlay.drawWhiteboardStroke(obj.optDouble("x1").toFloat(), obj.optDouble("y1").toFloat(), obj.optDouble("x2").toFloat(), obj.optDouble("y2").toFloat(), obj.optString("color", "#06B6D4"))
                "WB_CLEAR" -> overlay.clearWhiteboard(obj.optBoolean("close", false))
                "AUDIO_PCM" -> playWalkieTalkiePcm(obj.optString("data", ""))
                "LIVE_START" -> { livePreviewIntervalMs = (obj.optInt("sec", 2).coerceIn(1, 5)) * 1000L; startLivePreviewLoop() }
                "LIVE_STOP" -> livePreviewActive = false
                "SCREENSHOT_NOW" -> captureAndSendFrame("SCREENSHOT")
            }
        } catch (_: Exception) {}
    }

    private fun handleKey(key: String) {
        val acc = KovexAccessibilityService.instance
        if (acc == null) {
            overlay.showBannerMessage("Enable Accessibility in Kovex Receiver")
            return
        }
        when (key) {
            "BACK" -> acc.performBack()
            "HOME" -> acc.performHome()
            "MENU" -> acc.performRecents()
            "POWER" -> acc.performLockScreen()
            "UP", "DOWN", "LEFT", "RIGHT" -> acc.navigateDirection(key, screenW, screenH)
            "OK" -> acc.clickFocusedOrCenter(screenW, screenH)
        }
    }

    private fun sendMediaKey(action: String) {
        val code = when (action) {
            "PLAY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "NEXT" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "PREV" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return
        }
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    private fun openUrl(url: String) {
        if (url.isBlank()) return
        mainHandler.post { try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {} }
    }

    private fun launchApp(pkg: String) {
        if (pkg.isBlank()) return
        mainHandler.post {
            try {
                val i = packageManager.getLaunchIntentForPackage(pkg) ?: packageManager.getLeanbackLaunchIntentForPackage(pkg)
                i?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (i != null) startActivity(i)
            } catch (_: Exception) {}
        }
    }

    private fun uninstallApp(pkg: String) {
        if (pkg.isBlank()) return
        mainHandler.post { try { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {} }
    }

    private fun sendAppList() {
        val arr = JSONArray()
        val apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val seen = HashSet<String>()
        for (ri in apps) {
            val pkg = ri.activityInfo.packageName
            if (seen.add(pkg)) arr.put(JSONObject().put("name", ri.loadLabel(packageManager).toString()).put("pkg", pkg))
        }
        sendResponse(JSONObject().put("type", "APP_LIST").put("apps", arr))
    }

    private fun sendDeviceInfo() {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
        val stat = StatFs(Environment.getDataDirectory().path)
        sendResponse(
            JSONObject().put("type", "DEVICE_INFO").put("model", Build.MODEL)
                .put("freeRamMb", mi.availMem / (1024 * 1024)).put("totalRamMb", mi.totalMem / (1024 * 1024))
                .put("freeStorageMb", (stat.availableBlocksLong * stat.blockSizeLong) / (1024 * 1024))
                .put("totalStorageMb", (stat.blockCountLong * stat.blockSizeLong) / (1024 * 1024))
                .put("wifiIp", getLocalIpv4())
        )
    }

    private fun sendUsageHistory() {
        val arr = JSONArray()
        try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - 86_400_000L, end)
                ?.filter { it.totalTimeInForeground > 60_000L }?.sortedByDescending { it.totalTimeInForeground }?.take(10).orEmpty()
            for (u in stats) {
                val name = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(u.packageName, 0)).toString() } catch (_: Exception) { u.packageName }
                arr.put(JSONObject().put("name", name).put("minutes", u.totalTimeInForeground / 60_000L))
            }
        } catch (_: Exception) {}
        sendResponse(JSONObject().put("type", "USAGE_HISTORY").put("items", arr))
    }

    private fun scheduleSleepTimer(minutes: Int) {
        sleepTimerRunnable?.let { mainHandler.removeCallbacks(it) }
        if (minutes <= 0) { overlay.showBannerMessage("Sleep timer cancelled"); return }
        overlay.showBannerMessage("Sleep timer: $minutes min")
        val r = Runnable {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
            overlay.setChildLock(true, "Sleep Timer Finished")
        }
        sleepTimerRunnable = r
        mainHandler.postDelayed(r, minutes * 60_000L)
    }

    private fun playFindRing() {
        mainHandler.post {
            try {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                val ring = RingtoneManager.getRingtone(this, uri)
                ring?.play(); overlay.showBannerMessage("Find Device Ringing!")
                mainHandler.postDelayed({ try { ring?.stop() } catch (_: Exception) {} }, 5000L)
            } catch (_: Exception) {}
        }
    }

    private fun handleIncomingFile(obj: JSONObject) {
        val fileName = obj.optString("name", "file.bin")
        val mode = obj.optString("mode", "FILE")
        val b64 = obj.optString("data", "")
        if (b64.isBlank()) return
        try {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            if (mode == "PHOTO" || mode == "SLIDESHOW") {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
                if (mode == "SLIDESHOW") overlay.addSlideshowBitmap(bmp) else overlay.showPhotoBitmap(bmp)
                return
            }
            val outFile = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, fileName)
            FileOutputStream(outFile).use { it.write(bytes) }
            overlay.showBannerMessage("Saved: $fileName")
            if (mode == "APK" || fileName.endsWith(".apk", true)) {
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", outFile)
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        } catch (_: Exception) {}
    }

    private fun playWalkieTalkiePcm(b64: String) {
        if (b64.isBlank()) return
        try {
            val pcm = Base64.decode(b64, Base64.NO_WRAP)
            if (audioTrack == null) {
                val bufSize = AudioTrack.getMinBufferSize(8000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(8000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(bufSize.coerceAtLeast(pcm.size))
                    .build()
                audioTrack?.play()
            }
            audioTrack?.write(pcm, 0, pcm.size)
        } catch (_: Exception) {}
    }

    fun startMediaProjection(resultCode: Int, data: Intent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForegroundCompat("Kovex Receiver (Screen Share Active)", includeProjection = true)
            }
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, data)
            val capW = 480
            val capH = (480f * screenH / screenW).toInt().coerceAtLeast(270)
            imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mediaProjection?.createVirtualDisplay("KovexScreen", capW, capH, screenDensity, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader?.surface, null, null)
            ReceiverStateHolder.update { it.copy(screenCaptureActive = true, lastAction = "Screen Share Ready") }
        } catch (_: Exception) {}
    }

    fun stopLivePreview() {
        livePreviewActive = false
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
        virtualDisplay = null; imageReader = null; mediaProjection = null
        ReceiverStateHolder.update { it.copy(screenCaptureActive = false) }
    }

    private fun startLivePreviewLoop() {
        if (livePreviewActive) return
        livePreviewActive = true
        thread(isDaemon = true, name = "KovexLivePreview") {
            while (running && livePreviewActive) {
                captureAndSendFrame("LIVE_FRAME")
                Thread.sleep(livePreviewIntervalMs)
            }
        }
    }

    private fun captureAndSendFrame(respType: String) {
        val reader = imageReader ?: return
        val img = try { reader.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val plane = img.planes[0]
            val rowPadding = plane.rowStride - plane.pixelStride * img.width
            val fullBmp = Bitmap.createBitmap(img.width + rowPadding / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
            fullBmp.copyPixelsFromBuffer(plane.buffer)
            val cropped = Bitmap.createBitmap(fullBmp, 0, 0, img.width, img.height)
            val baos = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, if (respType == "SCREENSHOT") 80 else 45, baos)
            sendResponse(JSONObject().put("type", respType).put("data", Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)))
            fullBmp.recycle(); cropped.recycle()
        } catch (_: Exception) {
        } finally { img.close() }
    }

    private fun hasBtConnectPerm(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else true

    private fun getLocalIpv4(): String = try {
        var ip = ""
        for (iface in NetworkInterface.getNetworkInterfaces()) {
            for (addr in iface.inetAddresses) {
                if (!addr.isLoopbackAddress && addr is Inet4Address) { ip = addr.hostAddress ?: ""; break }
            }
            if (ip.isNotBlank()) break
        }
        ip
    } catch (_: Exception) { "" }

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "Kovex Receiver Service", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun startForegroundCompat(text: String, includeProjection: Boolean = false) {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, ReceiverMainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_kovex_receiver).setContentTitle("Kovex Receiver").setContentText(text)
            .setContentIntent(pi).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fgsType = if (includeProjection) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            else ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            startForeground(NOTIF_ID, notif, fgsType)
        } else startForeground(NOTIF_ID, notif)
    }
}
