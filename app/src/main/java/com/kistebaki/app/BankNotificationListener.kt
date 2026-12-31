package com.kistebaki.app

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

class BankNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val n = sbn.notification ?: return
        // Skip Android summary notifications to prevent duplicate transactions
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val text = if (bigText.isNotBlank()) bigText else extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (text.isBlank()) return

        val combined = "$title $text".trim()
        val lower = combined.lowercase()

        // Always ignore OTP / login verification messages
        if (Regex("\\b(otp|verification code|verify|security code|one[- ]?time password|pin code)\\b").containsMatchIn(lower)) return

        // Must look like a financial transaction alert
        val moneySignal = Regex("(etb|birr|usd|eur|gbp|sar|aed|qar|kwd|kes|usdt|btc|\\$|debited|credited|transferred|received|paid|purchase|balance|withdrawn|deposit)").containsMatchIn(lower)
        if (!moneySignal) return

        val prefs = getSharedPreferences("kis_tebaki_prefs", Context.MODE_PRIVATE)
        val filterRaw = prefs.getString("selected_banks", "[]") ?: "[]"
        try {
            val selected = JSONArray(filterRaw)
            if (selected.length() > 0) {
                var matched = false
                for (i in 0 until selected.length()) {
                    val kw = selected.optString(i).lowercase().trim()
                    if (kw.isNotEmpty() && lower.contains(kw)) {
                        matched = true
                        break
                    }
                }
                if (!matched) return
            }
        } catch (_: Exception) {}

        val item = JSONObject().apply {
            put("sender", title.ifBlank { sbn.packageName })
            put("body", text)
            put("dateMs", sbn.postTime)
            put("source", "notification")
        }

        // Queue persistently so nothing is missed if app is closed
        val queueRaw = prefs.getString("pending_alerts", "[]") ?: "[]"
        val queue = try { JSONArray(queueRaw) } catch (_: Exception) { JSONArray() }
        queue.put(item)
        // Keep last 200 queued alerts
        val trimmed = JSONArray()
        val start = if (queue.length() > 200) queue.length() - 200 else 0
        for (i in start until queue.length()) trimmed.put(queue.get(i))
        prefs.edit().putString("pending_alerts", trimmed.toString()).apply()

        // Forward immediately if WebView is open
        MainActivity.deliverLiveAlert(item.toString())
    }
}
