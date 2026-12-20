package com.slyd.companion

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class SlydActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_COPY) {
            val text = intent.getStringExtra(EXTRA_TEXT) ?: return
            DownloadSaver.copyTextToClipboard(context, text)
        }
    }

    companion object {
        const val ACTION_COPY = "com.slyd.companion.ACTION_COPY"
        const val EXTRA_TEXT = "extra_text"
    }
}
