package com.kistebaki.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

    companion object {
        private const val REQ_SMS = 1001
        private var instance: MainActivity? = null

        fun deliverLiveAlert(json: String) {
            val act = instance ?: return
            act.runOnUiThread {
                val safe = JSONObject.quote(json)
                act.webView.evaluateJavascript("window.onKisLiveAlert && window.onKisLiveAlert($safe);", null)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        instance = this

        webView = WebView(this)
        setContentView(webView)

        val ws = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.databaseEnabled = true
        ws.cacheMode = WebSettings.LOAD_DEFAULT
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

        webView.webChromeClient = WebChromeClient()
        val liveUrl = "https://techtrektimeline-stack.github.io/kis_tebaki.html/"
        val localFallback = "file:///android_asset/www/index.html"
        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                if (failingUrl == liveUrl) {
                    view?.loadUrl(localFallback)
                }
            }
        }
        webView.addJavascriptInterface(KisBridge(this), "KisAndroid")
        webView.clearCache(false)
        webView.loadUrl(liveUrl)
    }

    override fun onResume() {
        super.onResume()
        instance = this
        webView.evaluateJavascript("window.onKisResume && window.onKisResume();", null)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_SMS) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            webView.evaluateJavascript("window.onKisPermissionResult && window.onKisPermissionResult($granted);", null)
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    inner class KisBridge(private val ctx: Context) {

        @JavascriptInterface
        fun isAndroid(): Boolean = true

        @JavascriptInterface
        fun hasSmsPermission(): Boolean {
            return ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        }

        @JavascriptInterface
        fun requestSmsPermission() {
            runOnUiThread {
                val perms = mutableListOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
                if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                ActivityCompat.requestPermissions(this@MainActivity, perms.toTypedArray(), REQ_SMS)
            }
        }

        @JavascriptInterface
        fun hasNotificationAccess(): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            val cn = ComponentName(ctx, BankNotificationListener::class.java).flattenToString()
            return flat.contains(cn)
        }

        @JavascriptInterface
        fun openNotificationAccessSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun getSelectedBanks(): String {
            val prefs = ctx.getSharedPreferences("kis_tebaki_prefs", Context.MODE_PRIVATE)
            return prefs.getString("selected_banks", "[]") ?: "[]"
        }

        @JavascriptInterface
        fun setSelectedBanks(jsonArrayStr: String) {
            val prefs = ctx.getSharedPreferences("kis_tebaki_prefs", Context.MODE_PRIVATE)
            prefs.edit().putString("selected_banks", jsonArrayStr).apply()
        }

        @JavascriptInterface
        fun drainPendingNotifications(): String {
            val prefs = ctx.getSharedPreferences("kis_tebaki_prefs", Context.MODE_PRIVATE)
            val data = prefs.getString("pending_alerts", "[]") ?: "[]"
            prefs.edit().putString("pending_alerts", "[]").apply()
            return data
        }

        @JavascriptInterface
        fun scanSmsInbox(limit: Int): String {
            if (!hasSmsPermission()) return "[]"
            val results = JSONArray()
            val moneyRegex = Regex("(etb|birr|\\bbr\\b|ብር|usd|eur|gbp|sar|aed|qar|kwd|kes|usdt|btc|\\$|debited|credited|transferred|received|paid|purchase|balance|withdrawn|deposit|ተቀብለዋል|ተከፍሏል|ገቢ|ወጪ)", RegexOption.IGNORE_CASE)
            val otpRegex = Regex("\\b(otp|verification code|verify|security code|one[- ]?time password)\\b", RegexOption.IGNORE_CASE)

            val prefs = ctx.getSharedPreferences("kis_tebaki_prefs", Context.MODE_PRIVATE)
            val filterRaw = prefs.getString("selected_banks", "[]") ?: "[]"
            val filters = mutableListOf<String>()
            try {
                val arr = JSONArray(filterRaw)
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).lowercase().trim()
                    if (v.isNotEmpty()) filters.add(v)
                }
            } catch (_: Exception) {}

            try {
                val uri = Uri.parse("content://sms/inbox")
                val projection = arrayOf("address", "body", "date")
                val cursor = ctx.contentResolver.query(uri, projection, null, null, "date DESC")
                cursor?.use {
                    val idxAddr = it.getColumnIndexOrThrow("address")
                    val idxBody = it.getColumnIndexOrThrow("body")
                    val idxDate = it.getColumnIndexOrThrow("date")
                    var count = 0
                    val maxScan = if (limit > 0) limit else 150
                    while (it.moveToNext() && count < maxScan) {
                        val addr = it.getString(idxAddr) ?: ""
                        val body = it.getString(idxBody) ?: ""
                        val dt = it.getLong(idxDate)
                        val combined = "$addr $body".lowercase()
                        if (otpRegex.containsMatchIn(combined)) continue
                        if (!moneyRegex.containsMatchIn(combined)) continue
                        if (filters.isNotEmpty() && filters.none { kw -> combined.contains(kw) }) continue
                        results.put(JSONObject().apply {
                            put("sender", addr)
                            put("body", body)
                            put("dateMs", dt)
                            put("source", "sms_inbox")
                        })
                        count++
                    }
                }
            } catch (_: Exception) {}
            return results.toString()
        }
    }
}
