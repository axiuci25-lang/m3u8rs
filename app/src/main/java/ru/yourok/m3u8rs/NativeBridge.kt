package ru.yourok.m3u8rs

import android.util.Log

/**
 * JNI surface of the Rust engine (core/src/jni.rs).
 * Symbols are Java_ru_yourok_m3u8rs_NativeBridge_native*.
 */
object NativeBridge {
    private const val TAG = "M3U8RS"
    private const val LIB = "m3u8rs"

    val available: Boolean by lazy {
        try {
            System.loadLibrary(LIB)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "loadLibrary(" + LIB + ") failed", t)
            false
        }
    }

    external fun nativeInit(cacheDir: String)
    external fun nativeSetFfmpegPath(path: String)
    external fun nativeParse(url: String, headersJson: String): String
    external fun nativeStart(configJson: String): Long
    external fun nativeStatus(taskId: Long): String
    external fun nativeList(): String
    external fun nativeStop(taskId: Long)
    external fun nativeRemove(taskId: Long)
    external fun nativeClearFinished()
    external fun nativeRemuxToMp4(taskId: Long): String
    external fun nativeLastError(): String
    external fun nativeSegments(taskId: Long): String
    external fun nativeVersion(): String
}
