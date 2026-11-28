package ru.yourok.m3u8rs

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File

object Storage {
    fun downloadDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        return File(base, "downloads").apply { mkdirs() }
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4" -> "video/mp4"
        "ts" -> "video/mp2t"
        "m4v" -> "video/x-m4v"
        "srt" -> "application/x-subrip"
        else -> "application/octet-stream"
    }

    /**
     * Copy a finished file into public Download/M3U8Loader (API 29+ via MediaStore).
     *
     * 同名文件自动加 " (n)" 后缀：MediaStore 对同名 insert 会把旧记录标成已回收（.trashed-*），
     * 用户看到的成品会凭空“消失”。所以先查重、再用唯一名插入。
     */
    fun exportToDownloads(ctx: Context, src: File): String? {
        if (!src.exists()) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = ctx.contentResolver
        val relPath = Environment.DIRECTORY_DOWNLOADS + "/M3U8Loader/"
        val name = uniqueName(resolver, relPath, src.name)
        var uri: Uri? = null
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mimeOf(name))
                put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                src.inputStream().use { input -> input.copyTo(out, 1 shl 16) }
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            "Download/M3U8Loader/" + name
        } catch (t: Throwable) {
            // 失败时删掉 pending 记录，别在下载目录留下看不见的半截文件
            try {
                val u = uri
                if (u != null) resolver.delete(u, null, null)
            } catch (_: Throwable) {
            }
            null
        }
    }

    /** 在 Download/M3U8Loader 里找第一个没被占用的名字：name.ext、name (2).ext … */
    private fun uniqueName(resolver: android.content.ContentResolver, relPath: String, name: String): String {
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var candidate = name
        var n = 1
        while (existsInDownloads(resolver, relPath, candidate)) {
            n++
            candidate = base + " (" + n + ")" + ext
        }
        return candidate
    }

    private fun existsInDownloads(resolver: android.content.ContentResolver, relPath: String, name: String): Boolean {
        var sel = MediaStore.Downloads.RELATIVE_PATH + "=? AND " + MediaStore.Downloads.DISPLAY_NAME + "=?"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            sel += " AND " + MediaStore.MediaColumns.IS_TRASHED + "=0"
        }
        return try {
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads._ID),
                sel, arrayOf(relPath, name), null,
            )?.use { it.count > 0 } ?: false
        } catch (t: Throwable) {
            false
        }
    }

    fun viewIntent(ctx: Context, file: File): Intent? {
        if (!file.exists()) return null
        return try {
            val uri: Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", file)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeOf(file.name))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } catch (t: Throwable) {
            null
        }
    }

    fun formatBytes(b: Long): String = when {
        b <= 0 -> "0 B"
        b < 1024 -> b.toString() + " B"
        b < 1048576 -> String.format("%.1f KB", b / 1024.0)
        b < 1073741824L -> String.format("%.1f MB", b / 1048576.0)
        else -> String.format("%.2f GB", b / 1073741824.0)
    }

    /** 秒级时间戳 -> 本地「MM-dd HH:mm」；同一天省略日期，只显示时刻。 */
    fun formatTime(epochSecs: Long): String {
        if (epochSecs <= 0) return "--"
        val cal = java.util.Calendar.getInstance()
        val now = java.util.Calendar.getInstance()
        cal.timeInMillis = epochSecs * 1000
        val sameDay = cal.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR) &&
            cal.get(java.util.Calendar.DAY_OF_YEAR) == now.get(java.util.Calendar.DAY_OF_YEAR)
        val fmt = if (sameDay) "HH:mm" else "MM-dd HH:mm"
        return java.text.SimpleDateFormat(fmt, java.util.Locale.getDefault()).format(cal.time)
    }

    fun formatEta(secs: Long): String {
        if (secs <= 0) return "--"
        val m = secs / 60
        val s = secs % 60
        return if (m > 0) m.toString() + ":" + (if (s < 10) "0" + s else s.toString()) else s.toString() + "s"
    }
}
