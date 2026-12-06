package com.liqradar.v30

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var btnBgToggle: Button
    private lateinit var txtBgStatus: TextView
    private val uiHandler = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newSingleThreadExecutor()

    private val syncRunnable = object : Runnable {
        override fun run() {
            pullWebViewStateToNative()
            refreshHeaderStatus()
            uiHandler.postDelayed(this, 6000L)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#050811"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#0C1428"))
            setPadding(16, 10, 16, 10)
            gravity = Gravity.CENTER_VERTICAL
        }

        txtBgStatus = TextView(this).apply {
            text = "Фон 24/7..."
            setTextColor(Color.parseColor("#6EE7B7"))
            textSize = 11.5f
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        btnBgToggle = makeBarBtn("● Фон ON", "#10B981") {
            if (MonitorService.isRunning || PrefsStore.isBgEnabled(this)) {
                stopBgService()
            } else {
                startBgService()
            }
            refreshHeaderStatus()
        }

        val btnCfg = makeBarBtn("⚙️ Фон/TG", "#3B82F6") {
            openNativeSettingsDialog()
        }

        val btnBat = makeBarBtn("🔋", "#F59E0B") {
            requestIgnoreBatteryOptimization()
        }

        bar.addView(txtBgStatus)
        bar.addView(btnBgToggle)
        bar.addView(btnCfg)
        bar.addView(btnBat)

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#050811"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            addJavascriptInterface(NativeSyncBridge(), "LiqRadarNative")
            webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("LiqRadar v30")
                        .setMessage(message ?: "")
                        .setPositiveButton("OK") { _, _ -> result?.confirm() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }
                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Підтвердження")
                        .setMessage(message ?: "")
                        .setPositiveButton("Так") { _, _ -> result?.confirm() }
                        .setNegativeButton("Ні") { _, _ -> result?.cancel() }
                        .setOnCancelListener { result?.cancel() }
                        .show()
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pushNativeTgIntoWebViewIfEmpty()
                    pullWebViewStateToNative()
                }
            }
        }

        root.addView(bar)
        root.addView(webView)
        setContentView(root)

        webView.loadUrl("file:///android_asset/liqradar_v30.html")

        requestNotificationPermissionIfNeeded()
        if (PrefsStore.isBgEnabled(this)) {
            startBgService()
        }
        refreshHeaderStatus()
    }

    private fun makeBarBtn(label: String, hexColor: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 10.5f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(hexColor))
            setPadding(18, 6, 18, 6)
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(8, 0, 0, 0) }
            setOnClickListener { onClick() }
        }
    }

    private fun startBgService() {
        PrefsStore.setBgEnabled(this, true)
        val i = Intent(this, MonitorService::class.java).apply { action = MonitorService.ACTION_START }
        ContextCompat.startForegroundService(this, i)
        Toast.makeText(this, "Фоновий сервіс 24/7 запущено", Toast.LENGTH_SHORT).show()
    }

    private fun stopBgService() {
        PrefsStore.setBgEnabled(this, false)
        val i = Intent(this, MonitorService::class.java).apply { action = MonitorService.ACTION_STOP }
        startService(i)
        Toast.makeText(this, "Фоновий сервіс зупинено", Toast.LENGTH_SHORT).show()
    }

    private fun refreshHeaderStatus() {
        val on = MonitorService.isRunning || PrefsStore.isBgEnabled(this)
        btnBgToggle.text = if (on) "● Фон ON" else "○ Фон OFF"
        btnBgToggle.setBackgroundColor(Color.parseColor(if (on) "#10B981" else "#EF4444"))
        txtBgStatus.text = if (on) PrefsStore.getLastStatus(this) else "Фоновий сервіс вимкнено"
    }

    private fun pullWebViewStateToNative() {
        val js = """
            (function(){
              try {
                if (window.LiqRadarNative) {
                  window.LiqRadarNative.syncState(
                    localStorage.getItem('liqradar_tg_v12') || '',
                    localStorage.getItem('liqradar_quant_brain_v30') || '',
                    localStorage.getItem('liqradar_risk_cfg_v30') || '',
                    (typeof state !== 'undefined' && state.tf) ? state.tf : '1h'
                  );
                }
              } catch(e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun pushNativeTgIntoWebViewIfEmpty() {
        val tok = PrefsStore.getTgToken(this).replace("'", "")
        val cid = PrefsStore.getTgChatId(this).replace("'", "")
        if (tok.isBlank() || cid.isBlank()) return
        val js = """
            (function(){
              try {
                var cur = JSON.parse(localStorage.getItem('liqradar_tg_v12') || '{}');
                if (!cur.token || !cur.chatId) {
                  cur.token = '$tok';
                  cur.chatId = '$cid';
                  cur.onSignal = true; cur.onClose = true; cur.onBtcCrash = true;
                  localStorage.setItem('liqradar_tg_v12', JSON.stringify(cur));
                  if (typeof loadTgConfig === 'function') loadTgConfig();
                }
              } catch(e) {}
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    inner class NativeSyncBridge {
        @JavascriptInterface
        fun syncState(tgJson: String, brainJson: String, riskJson: String, tf: String) {
            PrefsStore.syncFromWebView(this@MainActivity, tgJson, brainJson, riskJson, tf)
        }
    }

    private fun openNativeSettingsDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(42, 24, 42, 10)
        }

        val info = TextView(this).apply {
            text = "Налаштування автоматично синхронізуються з HTML-панеллю. Тут можна швидко перевірити фоновий сервіс 24/7 та Telegram:"
            textSize = 12f
        }
        val etTok = EditText(this).apply {
            hint = "Telegram Bot Token"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(PrefsStore.getTgToken(this@MainActivity))
        }
        val etChat = EditText(this).apply {
            hint = "Telegram Chat ID"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(PrefsStore.getTgChatId(this@MainActivity))
        }
        val tfs = arrayOf("1h", "15m", "4h")
        val spTf = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, tfs)
            setSelection(tfs.indexOf(PrefsStore.getTimeframe(this@MainActivity)).coerceAtLeast(0))
        }
        val statusTxt = TextView(this).apply {
            text = "Останній скан: ${PrefsStore.getLastStatus(this@MainActivity)}"
            textSize = 11.5f
            setPadding(0, 14, 0, 6)
        }

        box.addView(info)
        box.addView(etTok)
        box.addView(etChat)
        box.addView(spTf)
        box.addView(statusTxt)

        AlertDialog.Builder(this)
            .setTitle("⚙️ Фоновий сервіс 24/7 та TG")
            .setView(box)
            .setPositiveButton("💾 Зберегти і скан") { _, _ ->
                val tok = etTok.text.toString().trim()
                val cid = etChat.text.toString().trim()
                val tf = tfs[spTf.selectedItemPosition]
                PrefsStore.saveTg(this, tok, cid)
                PrefsStore.setTimeframe(this, tf)
                pushNativeTgIntoWebViewIfEmpty()
                val i = Intent(this, MonitorService::class.java).apply { action = MonitorService.ACTION_SCAN_NOW }
                ContextCompat.startForegroundService(this, i)
                Toast.makeText(this, "Збережено! Запущено фоновий скан.", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("🔔 Тест TG") { _, _ ->
                val tok = etTok.text.toString().trim()
                val cid = etChat.text.toString().trim()
                PrefsStore.saveTg(this, tok, cid)
                ioExec.execute {
                    val (ok, msg) = ExchangeClient.sendTelegram(
                        tok, cid,
                        "✅ <b>LiqRadar v30 Android APK</b> підключено! Фоновий сервіс 24/7 готовий до роботи."
                    )
                    uiHandler.post {
                        Toast.makeText(this, if (ok) "✅ Telegram доставлено!" else "❌ $msg", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Закрити", null)
            .show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimization() {
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(i)
            } else {
                Toast.makeText(this, "✅ Обмеження батареї вже знято!", Toast.LENGTH_SHORT).show()
            }
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(syncRunnable)
    }

    override fun onPause() {
        super.onPause()
        pullWebViewStateToNative()
        uiHandler.removeCallbacks(syncRunnable)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
