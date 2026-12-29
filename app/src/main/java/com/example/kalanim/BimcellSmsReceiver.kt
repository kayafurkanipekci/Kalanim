package com.example.kalanim

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

class BimcellSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (KalanStorage.isQuerying(context)) return

        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val sender = msgs.firstOrNull()?.displayOriginatingAddress
            ?: msgs.firstOrNull()?.originatingAddress
            ?: ""
        val body = msgs.joinToString("") { it.messageBody ?: "" }
        if (body.isBlank()) return

        val parsed = Parser.parseMessage(body, sender)
        val hasBalance = parsed.balanceTl != null
        val hasMainPackage = parsed.pkg != null && !parsed.pkg.isGift
        if (!hasBalance && !hasMainPackage) return

        val status = Parser.aggregate(listOf(parsed))
        KalanStorage.saveStatus(context, status)
        WidgetUpdater.updateAllWidgets(context)
    }
}
