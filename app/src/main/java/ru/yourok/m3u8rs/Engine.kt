package ru.yourok.m3u8rs

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/** Thin Kotlin wrapper around the Rust engine. */
object Engine {
    private const val TAG = "M3U8RS"
    @Volatile private var inited = false

    fun init(ctx: Context) {
        if (inited || !NativeBridge.available) return
        try {
            NativeBridge.nativeInit(ctx.filesDir.absolutePath)
            // 内置 ffmpeg：AGP 会把 jniLibs 里的 libffmpeg.so 解包到 nativeLibraryDir，
            // 那里是 app 数据目录下唯一允许 exec 的位置（Android 10+ 的 W^X）。
            val bundled = File(ctx.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            if (bundled.isFile) {
                try {
                    NativeBridge.nativeSetFfmpegPath(bundled.absolutePath)
                    Log.i(TAG, "bundled ffmpeg: " + bundled.absolutePath)
                } catch (t: Throwable) {
                    Log.w(TAG, "set ffmpeg path failed", t)
                }
            }
            inited = true
            Log.i(TAG, "engine " + NativeBridge.nativeVersion())
        } catch (t: Throwable) {
            Log.e(TAG, "init failed", t)
        }
    }

    fun version(): String = try {
        NativeBridge.nativeVersion()
    } catch (t: Throwable) {
        "?"
    }

    fun parse(url: String, headers: HeaderCfg): ParseResultDto {
        if (!NativeBridge.available) return ParseResultDto(false, "Rust 引擎未加载（libm3u8rs.so 缺失）", false, url, emptyList())
        return try {
            parseResult(NativeBridge.nativeParse(url, headers.toJson().toString()))
        } catch (t: Throwable) {
            ParseResultDto(false, t.message ?: "解析异常", false, url, emptyList())
        }
    }

    fun start(
        url: String,
        title: String,
        outDir: File,
        fileName: String,
        headers: HeaderCfg,
        concurrency: Int,
        retries: Int,
        mergeToMp4: Boolean,
        keepTs: Boolean,
        subtitlesUrl: String,
    ): Long {
        if (!NativeBridge.available) return 0L
        val cfg = JSONObject().apply {
            put("url", url)
            put("title", title)
            put("outDir", outDir.absolutePath)
            put("fileName", fileName)
            put("headers", headers.toJson())
            put("concurrency", concurrency)
            put("retries", retries)
            put("mergeToMp4", mergeToMp4)
            put("keepTs", keepTs)
            put("subtitlesUrl", subtitlesUrl)
            put("rangeFrom", 0)
            put("rangeTo", -1)
            put("maxLiveRounds", 240)
        }
        val id = try {
            NativeBridge.nativeStart(cfg.toString())
        } catch (t: Throwable) {
            Log.e(TAG, "start threw", t)
            0L
        }
        if (id == 0L) Log.e(TAG, "start failed: " + lastError())
        return id
    }

    fun list(): List<TaskDto> = try {
        parseTaskList(NativeBridge.nativeList())
    } catch (t: Throwable) {
        emptyList()
    }

    fun status(id: Long): TaskDto? = try {
        parseTask(NativeBridge.nativeStatus(id))
    } catch (t: Throwable) {
        null
    }

    fun stop(id: Long) { try { NativeBridge.nativeStop(id) } catch (t: Throwable) {} }

    fun remove(id: Long) { try { NativeBridge.nativeRemove(id) } catch (t: Throwable) {} }

    fun clearFinished() { try { NativeBridge.nativeClearFinished() } catch (t: Throwable) {} }

    /** .ts -> .mp4（ffmpeg copy 封装）。 */
    fun remuxToMp4(id: Long): RemuxDto {
        return try {
            val o = JSONObject(NativeBridge.nativeRemuxToMp4(id))
            RemuxDto(
                ok = o.optBoolean("ok"),
                filePath = o.optString("filePath"),
                error = o.optString("error"),
                warning = o.optString("warning"),
            )
        } catch (t: Throwable) {
            RemuxDto(false, "", t.message ?: "转换失败", "")
        }
    }


    fun segments(id: Long): SegmentsDto? = try {
        parseSegments(NativeBridge.nativeSegments(id))
    } catch (t: Throwable) {
        null
    }

    fun lastError(): String = try {
        NativeBridge.nativeLastError()
    } catch (t: Throwable) {
        ""
    }
}
