package com.liqradar.v30

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: PrefsStore

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = PrefsStore(this)

        if (Build.VERSION.SDK_INT >= 33) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        val svc = Intent(this, MonitorService::class.java)
        ContextCompat.startForegroundService(this, svc)

        val webView = WebView(this)
        setContentView(webView)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            allowUniversalAccessFromFileURLs = true
        }
        webView.webViewClient = WebViewClient()
        webView.addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        webView.loadUrl("file:///android_asset/liqradar_v33.html")
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun getStatusJson(): String = prefs.lastStatusJson

        @JavascriptInterface
        fun saveTelegram(token: String, chatId: String) {
            prefs.tgToken = token
            prefs.tgChatId = chatId
        }

        @JavascriptInterface
        fun testTelegram(token: String, chatId: String): Boolean {
            prefs.tgToken = token
            prefs.tgChatId = chatId
            return ExchangeClient.sendTelegram(token, chatId, "✅ <b>LiqRadar v33 Pro</b>: зв'язок з Telegram працює!")
        }

        @JavascriptInterface
        fun getTgToken(): String = prefs.tgToken

        @JavascriptInterface
        fun getTgChatId(): String = prefs.tgChatId

        @JavascriptInterface
        fun setStopHunt(enabled: Boolean) {
            prefs.stopHuntEnabled = enabled
        }
    }
}
