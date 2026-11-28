package ru.yourok.m3u8rs

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.init(applicationContext)
        maybeAskNotifications()
        incoming = extractUrl(intent).orEmpty()
        setContent {
            App(
                ctx = applicationContext,
                incomingUrl = incoming,
                onConsumeIncoming = { incoming = "" },
            )
        }
    }

    private fun maybeAskNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = extractUrl(intent)
        if (!url.isNullOrBlank()) incoming = url
    }

    private fun extractUrl(intent: Intent?): String? {
        if (intent == null) return null
        intent.dataString?.let { if (looksLikeUrl(it)) return it }
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        if (!text.isNullOrBlank()) {
            val m = Regex("https?://[^\\s\"'<>]+").find(text)
            if (m != null) return m.value
        }
        val clip = intent.clipData
        if (clip != null && clip.itemCount > 0) {
            val t = clip.getItemAt(0).coerceToText(this)?.toString()
            if (!t.isNullOrBlank()) {
                val m = Regex("https?://[^\\s\"'<>]+").find(t)
                if (m != null) return m.value
            }
        }
        return null
    }

    private fun looksLikeUrl(s: String): Boolean =
        s.startsWith("http://") || s.startsWith("https://")
}
