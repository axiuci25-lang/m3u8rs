package ru.yourok.m3u8rs

import android.content.Context

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("m3u8rs", Context.MODE_PRIVATE)

    var concurrency: Int
        get() = sp.getInt("concurrency", 8).coerceIn(1, 32)
        set(value) { sp.edit().putInt("concurrency", value.coerceIn(1, 32)).apply() }

    var retries: Int
        get() = sp.getInt("retries", 3).coerceIn(0, 10)
        set(value) { sp.edit().putInt("retries", value.coerceIn(0, 10)).apply() }

    var userAgent: String
        get() = sp.getString("ua", DEFAULT_UA) ?: DEFAULT_UA
        set(value) { sp.edit().putString("ua", value).apply() }

    var referer: String
        get() = sp.getString("referer", "") ?: ""
        set(value) { sp.edit().putString("referer", value).apply() }

    var cookie: String
        get() = sp.getString("cookie", "") ?: ""
        set(value) { sp.edit().putString("cookie", value).apply() }

    var origin: String
        get() = sp.getString("origin", "") ?: ""
        set(value) { sp.edit().putString("origin", value).apply() }

    var proxy: String
        get() = sp.getString("proxy", "") ?: ""
        set(value) { sp.edit().putString("proxy", value).apply() }

    var animLevel: Int
        get() = sp.getInt("animLevel", 2).coerceIn(0, 3)
        set(value) { sp.edit().putInt("animLevel", value.coerceIn(0, 3)).apply() }

    var playerSpeed: Float
        get() = sp.getFloat("playerSpeed", 1f).coerceIn(0.25f, 3f)
        set(value) { sp.edit().putFloat("playerSpeed", value.coerceIn(0.25f, 3f)).apply() }

    var mergeToMp4: Boolean
        get() = sp.getBoolean("mp4", false)
        set(value) { sp.edit().putBoolean("mp4", value).apply() }

    var keepTs: Boolean
        get() = sp.getBoolean("keepTs", true)
        set(value) { sp.edit().putBoolean("keepTs", value).apply() }

    fun headers(): HeaderCfg = HeaderCfg(
        userAgent = userAgent,
        referer = referer,
        cookie = cookie,
        origin = origin,
        proxy = proxy,
    )

    companion object {
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    }
}
