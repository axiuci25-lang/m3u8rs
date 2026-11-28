package ru.yourok.m3u8rs

import org.json.JSONArray
import org.json.JSONObject

data class HeaderCfg(
    val userAgent: String = "",
    val referer: String = "",
    val cookie: String = "",
    val origin: String = "",
    val proxy: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("userAgent", userAgent)
        put("referer", referer)
        put("cookie", cookie)
        put("origin", origin)
        put("proxy", proxy)
        put("insecureTls", false)
    }
}

data class VariantDto(
    val title: String,
    val uri: String,
    val bandwidth: Long,
    val resolution: String,
    val segments: Int,
    val durationSecs: Double,
    val encrypted: Boolean,
    val keyUri: String,
    val totalBytes: Long,
    val isLive: Boolean,
) {
    val label: String
        get() {
            val parts = ArrayList<String>()
            if (resolution.isNotBlank()) parts.add(resolution)
            if (title.isNotBlank()) parts.add(title)
            if (bandwidth > 0) parts.add((bandwidth / 1000).toString() + " kbps")
            if (isLive) parts.add("LIVE")
            if (encrypted) parts.add("AES-128")
            return if (parts.isEmpty()) "默认清晰度" else parts.joinToString(" · ")
        }

    val detail: String
        get() {
            val parts = ArrayList<String>()
            if (segments > 0) parts.add(segments.toString() + " 片")
            if (durationSecs > 0) {
                val total = durationSecs.toInt()
                val m = total / 60
                val s = total % 60
                parts.add(m.toString() + ":" + (if (s < 10) "0" + s else s.toString()))
            }
            return parts.joinToString(" · ")
        }
}

data class ParseResultDto(
    val ok: Boolean,
    val error: String,
    val isMaster: Boolean,
    val url: String,
    val variants: List<VariantDto>,
)

data class TaskDto(
    val id: Long,
    val state: String,
    val title: String,
    val url: String,
    val filePath: String,
    val segments: Int,
    val segmentsDone: Int,
    val bytesTotal: Long,
    val bytesDone: Long,
    /** 输出文件在盘上的实际大小；0 = 文件不在了（被删/被系统清理）。 */
    val diskBytes: Long,
    val speedBps: Long,
    val etaSecs: Long,
    val error: String,
    val startedAt: Long,
    val finishedAt: Long,
    val isLive: Boolean,
) {
    val running: Boolean get() = state == "queued" || state == "parsing" || state == "downloading" || state == "merging"

    val progress: Float?
        get() = when {
            bytesTotal > 0 -> (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
            segments > 0 -> (segmentsDone.toFloat() / segments).coerceIn(0f, 1f)
            else -> null
        }

    val stateText: String
        get() = when (state) {
            "queued" -> "排队中"
            "parsing" -> "解析中"
            "downloading" -> "下载中"
            "merging" -> "合并中"
            "done" -> "已完成"
            "error" -> "失败"
            "stopped" -> "已停止"
            else -> state
        }
}

fun parseResult(json: String): ParseResultDto {
    if (json.isBlank()) return ParseResultDto(false, "空响应", false, "", emptyList())
    return try {
        val o = JSONObject(json)
        val arr = o.optJSONArray("variants") ?: JSONArray()
        val list = ArrayList<VariantDto>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.optJSONObject(i) ?: continue
            list.add(
                VariantDto(
                    title = v.optString("title"),
                    uri = v.optString("uri"),
                    bandwidth = v.optLong("bandwidth"),
                    resolution = v.optString("resolution"),
                    segments = v.optInt("segments"),
                    durationSecs = v.optDouble("durationSecs", 0.0),
                    encrypted = v.optBoolean("encrypted"),
                    keyUri = v.optString("keyUri"),
                    totalBytes = v.optLong("totalBytes"),
                    isLive = v.optBoolean("isLive"),
                )
            )
        }
        ParseResultDto(
            ok = o.optBoolean("ok"),
            error = o.optString("error"),
            isMaster = o.optBoolean("isMaster"),
            url = o.optString("url"),
            variants = list,
        )
    } catch (t: Throwable) {
        ParseResultDto(false, t.message ?: "解析失败", false, "", emptyList())
    }
}

fun parseTaskList(json: String): List<TaskDto> {
    if (json.isBlank()) return emptyList()
    return try {
        val arr = JSONArray(json)
        val out = ArrayList<TaskDto>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                TaskDto(
                    id = o.optLong("id"),
                    state = o.optString("state"),
                    title = o.optString("title"),
                    url = o.optString("url"),
                    filePath = o.optString("filePath"),
                    segments = o.optInt("segments"),
                    segmentsDone = o.optInt("segmentsDone"),
                    bytesTotal = o.optLong("bytesTotal"),
                    bytesDone = o.optLong("bytesDone"),
                    diskBytes = o.optLong("diskBytes"),
                    speedBps = o.optLong("speedBps"),
                    etaSecs = o.optLong("etaSecs"),
                    error = o.optString("error"),
                    startedAt = o.optLong("startedAt"),
                    finishedAt = o.optLong("finishedAt"),
                    isLive = o.optBoolean("isLive"),
                )
            )
        }
        out
    } catch (t: Throwable) {
        emptyList()
    }
}

fun parseTask(json: String): TaskDto? = parseTaskList("[" + json + "]").firstOrNull()

// ---- watch-while-downloading (segment level state from the Rust engine) ----

data class SegDto(
    val index: Int,
    val duration: Double,
    val complete: Boolean,
    val bytes: Long,
    val file: String,
)

data class SegmentsDto(
    val ok: Boolean,
    val taskId: Long,
    val state: String,
    val title: String,
    val workDir: String,
    val filePath: String,
    val allDone: Boolean,
    val segments: List<SegDto>,
) {
    val completed: Int get() = segments.count { it.complete }

    /** Segments playable in order: stops at the first gap. */
    val playable: List<SegDto>
        get() {
            val out = ArrayList<SegDto>(segments.size)
            for (s in segments) {
                if (!s.complete) break
                out.add(s)
            }
            return out
        }

    val playableSeconds: Double get() = playable.sumOf { it.duration }
}

fun parseSegments(json: String): SegmentsDto? {
    if (json.isBlank()) return null
    return try {
        val o = JSONObject(json)
        val arr = o.optJSONArray("segments") ?: JSONArray()
        val list = ArrayList<SegDto>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            list.add(
                SegDto(
                    index = s.optInt("index"),
                    duration = s.optDouble("duration", 0.0),
                    complete = s.optBoolean("complete"),
                    bytes = s.optLong("bytes"),
                    file = s.optString("file"),
                )
            )
        }
        SegmentsDto(
            ok = o.optBoolean("ok"),
            taskId = o.optLong("taskId"),
            state = o.optString("state"),
            title = o.optString("title"),
            workDir = o.optString("workDir"),
            filePath = o.optString("filePath"),
            allDone = o.optBoolean("allDone"),
            segments = list,
        )
    } catch (t: Throwable) {
        null
    }
}


/** 转封装结果：warning 非空表示成了但丢了音轨之类。 */
data class RemuxDto(
    val ok: Boolean,
    val filePath: String,
    val error: String,
    val warning: String,
)
