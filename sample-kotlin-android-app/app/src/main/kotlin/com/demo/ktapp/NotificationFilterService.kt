package com.demo.ktapp

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.regex.Pattern

class NotificationFilterService : NotificationListenerService() {

    // Hot Android callback: constant arrayOf + Regex should be promoted to companion object
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val spamWords = arrayOf("promo", "discount", "sale")
        val filterRegex = Regex("promo|discount|sale")

        val message = sbn.packageName
        if (filterRegex.containsMatchIn(message) || isSpamPayload(message, spamWords[0])) {
            Log.d("FilterService", "Blocked spam notification from $message")
            JavaAnalyticsBridge.trackFilteredNotification(message)
        }
    }

    // 1-hop helper called directly by onNotificationPosted -> Pattern.compile should also hoist!
    private fun isSpamPayload(text: String, keyword: String): Boolean {
        val promoUrlPattern = Pattern.compile("https?://promo\\..*")
        return text.contains(keyword) || promoUrlPattern.matcher(text).find()
    }

    // Coroutine suspend function: conservatively protected as safe root
    suspend fun syncFilterRulesAsync(): Int {
        return 100 + 25
    }
}
