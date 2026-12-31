package com.kistebaki.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (messages.isEmpty()) return

        // Concatenate multi-part SMS from same sender
        val bySender = linkedMapOf<String, StringBuilder>()
        var postTime = System.currentTimeMillis()
        for (msg in messages) {
            val sender = msg.displayOriginatingAddress ?: msg.originatingAddress ?: ""
            val body = msg.messageBody ?: ""
            if (body.isBlank()) continue
            bySender.getOrPut(sender) { StringBuilder() }.append(body)
            if (msg.timestampMillis > 0) postTime = msg.timestampMillis
        }

        val otpRegex = Regex("\\b(otp|verification code|verify|security code|one[- ]?time password|pin code)\\b", RegexOption.IGNORE_CASE)
        val moneyRegex = Regex("(etb|birr|\\bbr\\b|ብር|usd|eur|gbp|sar|aed|qar|kwd|kes|usdt|btc|\\$|debited|credited|transferred|received|paid|purchase|balance|withdrawn|deposit|ተቀብለዋል|ተከፍሏል|ገቢ|ወጪ)", RegexOption.IGNORE_CASE)

        val prefs = context.getSharedPreferences("kis_tebaki_prefs", Context.MODE_PRIVATE)
        val filterRaw = prefs.getString("selected_banks", "[]") ?: "[]"
        val filters = mutableListOf<String>()
        try {
            val arr = JSONArray(filterRaw)
            for (i in 0 until arr.length()) {
                val kw = arr.optString(i).lowercase().trim()
                if (kw.isNotEmpty()) filters.add(kw)
            }
        } catch (_: Exception) {}

        val queueRaw = prefs.getString("pending_alerts", "[]") ?: "[]"
        val queue = try { JSONArray(queueRaw) } catch (_: Exception) { JSONArray() }
        var added = 0

        for ((sender, sb) in bySender) {
            val body = sb.toString().trim()
            val combined = "$sender $body".lowercase()
            if (otpRegex.containsMatchIn(combined)) continue
            if (!moneyRegex.containsMatchIn(combined)) continue
            if (filters.isNotEmpty() && filters.none { kw -> combined.contains(kw) }) continue

            val item = JSONObject().apply {
                put("sender", sender)
                put("body", body)
                put("dateMs", postTime)
                put("source", "sms_live")
            }
            queue.put(item)
            added++
            MainActivity.deliverLiveAlert(item.toString())
        }

        if (added > 0) {
            val trimmed = JSONArray()
            val start = if (queue.length() > 300) queue.length() - 300 else 0
            for (i in start until queue.length()) trimmed.put(queue.get(i))
            prefs.edit().putString("pending_alerts", trimmed.toString()).apply()
        }
    }
}
