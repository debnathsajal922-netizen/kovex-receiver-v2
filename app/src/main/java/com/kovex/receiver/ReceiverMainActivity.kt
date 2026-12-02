package com.kovex.receiver

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.kovex.receiver.core.ReceiverPrefs
import com.kovex.receiver.core.ReceiverStateHolder
import com.kovex.receiver.service.KovexAccessibilityService
import com.kovex.receiver.service.KovexReceiverService
import kotlinx.coroutines.launch
import org.json.JSONObject

class ReceiverMainActivity : AppCompatActivity() {

    private var rxService: KovexReceiverService? = null
    private var isBound = false
    private lateinit var prefs: ReceiverPrefs

    private lateinit var tvBtStatus: TextView
    private lateinit var tvWifiIp: TextView
    private lateinit var tvCloudStatus: TextView
    private lateinit var tvPermBadges: TextView
    private lateinit var tvRoomId: TextView
    private lateinit var tvPin: TextView
    private lateinit var ivQrCode: ImageView
    private lateinit var switchInternet: SwitchMaterial

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            rxService = (service as KovexReceiverService.LocalBinder).getService()
            isBound = true
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            rxService = null; isBound = false
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { startAndBind() }

    private val screenCapLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            rxService?.startMediaProjection(res.resultCode, res.data!!)
            Toast.makeText(this, "Live Screen Ready!", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = ReceiverPrefs(this)
        setContentView(R.layout.activity_receiver_main)

        tvBtStatus = findViewById(R.id.tvBtStatus)
        tvWifiIp = findViewById(R.id.tvWifiIp)
        tvCloudStatus = findViewById(R.id.tvCloudStatus)
        tvPermBadges = findViewById(R.id.tvPermBadges)
        tvRoomId = findViewById(R.id.tvRoomId)
        tvPin = findViewById(R.id.tvPin)
        ivQrCode = findViewById(R.id.ivQrCode)
        switchInternet = findViewById(R.id.switchInternetMode)

        switchInternet.isChecked = prefs.internetModeEnabled
        val boxInternet = findViewById<View>(R.id.boxInternetSwitch)
        boxInternet.setOnClickListener {
            val next = !switchInternet.isChecked
            switchInternet.isChecked = next
            rxService?.setInternetMode(next)
        }
        switchInternet.setOnCheckedChangeListener { _, checked ->
            rxService?.setInternetMode(checked)
        }

        // Smooth scale animation on TV remote focus so selection is unmistakable!
        val focusableIds = listOf(
            R.id.boxInternetSwitch, R.id.btnNewCode, R.id.btnMakeDiscoverable,
            R.id.btnEnableAccessibility, R.id.btnEnableOverlay,
            R.id.btnEnableScreenShare, R.id.btnEnableUsage, R.id.btnLanguage
        )
        focusableIds.forEach { id ->
            findViewById<View>(id).setOnFocusChangeListener { v, hasFocus ->
                v.animate().scaleX(if (hasFocus) 1.03f else 1.0f).scaleY(if (hasFocus) 1.03f else 1.0f).setDuration(120).start()
            }
        }

        findViewById<View>(R.id.btnNewCode).setOnClickListener {
            rxService?.regenerateRoomCredentials() ?: prefs.regenerateCode()
            renderQr()
        }
        findViewById<View>(R.id.btnMakeDiscoverable).setOnClickListener {
            try { startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)) } catch (_: Exception) {}
        }
        findViewById<View>(R.id.btnEnableAccessibility).setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) {
                Toast.makeText(this, "Open Device Settings > Accessibility", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<View>(R.id.btnEnableOverlay).setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
        }
        findViewById<View>(R.id.btnEnableScreenShare).setOnClickListener {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCapLauncher.launch(mpm.createScreenCaptureIntent())
        }
        findViewById<View>(R.id.btnEnableUsage).setOnClickListener {
            try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Exception) {}
        }
        findViewById<View>(R.id.btnLanguage).setOnClickListener { showLanguageDialog() }

        // Give initial bright TV focus glow to the first action button!
        boxInternet.requestFocus()

        observeState()
        requestPerms()
        renderQr()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionBadges()
    }

    override fun onStart() { super.onStart(); startAndBind() }
    override fun onStop() { super.onStop(); if (isBound) { unbindService(conn); isBound = false } }

    private fun refreshPermissionBadges(screenOn: Boolean = ReceiverStateHolder.state.value.screenCaptureActive) {
        val accOn = KovexAccessibilityService.instance != null
        val ovOn = Settings.canDrawOverlays(this)
        val txt = "Control: ${if (accOn) "✓ ON" else "✗ OFF"}  •  Overlay: ${if (ovOn) "✓ ON" else "✗ OFF"}  •  Screen: ${if (screenOn) "✓ ON" else "✗ OFF"}"
        tvPermBadges.text = txt
        tvPermBadges.setTextColor(ContextCompat.getColor(this, if (accOn && ovOn) R.color.status_green else R.color.status_amber))
    }

    private fun observeState() {
        lifecycleScope.launch {
            ReceiverStateHolder.state.collect { s ->
                tvBtStatus.text = when {
                    s.btClientName.isNotBlank() -> "Bluetooth: Connected (${s.btClientName})"
                    s.btRunning -> "Bluetooth: Ready (Offline)"
                    else -> "Bluetooth: Turn ON Bluetooth"
                }
                tvWifiIp.text = if (s.wifiIp.isNotBlank()) "Wi-Fi / LAN: ${s.wifiIp}:${KovexReceiverService.WIFI_TCP_PORT}" else "Wi-Fi: Offline"
                tvCloudStatus.text = when {
                    !s.internetEnabled -> "Internet Mode: OFF"
                    s.internetConnected -> "Internet Mode: Online (Encrypted)"
                    else -> "Internet Mode: Connecting..."
                }
                tvRoomId.text = "Room ID: ${s.roomId.ifBlank { prefs.roomId }}"
                tvPin.text = "PIN: ${s.pin.ifBlank { prefs.pin }}"
                refreshPermissionBadges(s.screenCaptureActive)
                renderQr(s.wifiIp)
            }
        }
    }

    private fun renderQr(ip: String = "") {
        try {
            val payload = JSONObject().put("room", prefs.roomId).put("pin", prefs.pin).put("ip", ip).put("name", Build.MODEL).toString()
            val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 320, 320)
            val bmp = Bitmap.createBitmap(320, 320, Bitmap.Config.RGB_565)
            for (x in 0 until 320) for (y in 0 until 320) bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            ivQrCode.setImageBitmap(bmp)
        } catch (_: Exception) {}
    }

    private fun showLanguageDialog() {
        val labels = arrayOf(
            "English", "हिन्दी", "বাংলা", "मराठी", "తెలుగు", "தமிழ்",
            "中文", "Español", "العربية", "Français", "Português", "Русский",
            "اردو", "Indonesia", "Deutsch", "日本語", "한국어", "Türkçe", "Italiano", "Tiếng Việt"
        )
        val codes = arrayOf(
            "en", "hi", "bn", "mr", "te", "ta",
            "zh", "es", "ar", "fr", "pt", "ru",
            "ur", "id", "de", "ja", "ko", "tr", "it", "vi"
        )
        AlertDialog.Builder(this).setTitle(getString(R.string.choose_language)).setItems(labels) { _, w ->
            prefs.languageCode = codes[w]
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(codes[w]))
        }.show()
    }

    private fun requestPerms() {
        val list = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list.add(Manifest.permission.BLUETOOTH_CONNECT)
            list.add(Manifest.permission.BLUETOOTH_ADVERTISE)
            list.add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) list.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = list.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray()) else startAndBind()
    }

    private fun startAndBind() {
        val i = Intent(this, KovexReceiverService::class.java)
        ContextCompat.startForegroundService(this, i)
        if (!isBound) bindService(i, conn, Context.BIND_AUTO_CREATE)
    }
}
