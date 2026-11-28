package ru.yourok.m3u8rs

import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.max

/**
 * 本地 HLS 流服务器：把下载内核（libm3u8rs.so）已经落地到磁盘的 ts 切片，
 * 用一个极简的 HTTP/1.1 服务暴露成 index.m3u8 + s/{n}.ts，供 ExoPlayer 边下边看。
 *
 * 只绑定 127.0.0.1，不对外暴露；纯 JDK 实现，不引入任何新依赖。
 */
object LocalStreamServer {

    private const val TAG = "M3U8Stream"

    /** 请求行最大长度，超过直接断开 */
    private const val MAX_REQUEST_LINE = 8 * 1024

    /** 单次读写的 Socket 超时 */
    private const val IO_TIMEOUT_MS = 10_000

    /** 流式写 ts 的缓冲大小 */
    private const val BUF_SIZE = 64 * 1024

    /** 工作线程数量 */
    private const val WORKER_COUNT = 4

    private val lock = Any()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var listenPort = 0

    @Volatile
    private var pool: ExecutorService? = null

    /** /t/{id}/index.m3u8 */
    private val indexPattern = Regex("^/t/([0-9]{1,19})/index\\.m3u8$")

    /** /t/{id}/s/{n}.ts */
    private val segmentPattern = Regex("^/t/([0-9]{1,19})/s/([0-9]{1,9})\\.ts$")

    // ------------------------------------------------------------------ 公开 API

    /**
     * 启动服务器并返回监听端口；已启动则直接返回现有端口。
     * 启动失败返回 0（不抛异常，调用方按 0 处理即可）。
     */
    fun start(): Int = synchronized(lock) {
        val existing = serverSocket
        if (existing != null && !existing.isClosed && listenPort > 0) {
            return listenPort
        }
        try {
            val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
            socket.reuseAddress = true
            val workers = Executors.newFixedThreadPool(WORKER_COUNT, object : ThreadFactory {
                private val counter = AtomicInteger(1)

                override fun newThread(r: Runnable): Thread {
                    val thread = Thread(r, "m3u8-stream-worker-" + counter.getAndIncrement())
                    thread.isDaemon = true
                    return thread
                }
            })
            serverSocket = socket
            pool = workers
            listenPort = socket.localPort
            val thread = Thread({ acceptLoop(socket) }, "m3u8-stream-accept")
            thread.isDaemon = true
            acceptThread = thread
            thread.start()
            Log.i(TAG, "本地流服务已启动: http://127.0.0.1:" + listenPort)
            return listenPort
        } catch (e: Exception) {
            Log.w(TAG, "启动本地流服务失败", e)
            releaseAll()
            return 0
        }
    }

    /** 当前端口，0 表示未启动 */
    fun port(): Int = listenPort

    /** 某个任务的播放地址 */
    fun url(taskId: Long): String {
        val p = listenPort
        return "http://127.0.0.1:" + p + "/t/" + taskId + "/index.m3u8"
    }

    /** 关闭服务器与线程池，可重复调用 */
    fun stop() {
        synchronized(lock) {
            releaseAll()
        }
        Log.i(TAG, "本地流服务已停止")
    }

    // ------------------------------------------------------------------ 内部实现

    private fun releaseAll() {
        val socket = serverSocket
        serverSocket = null
        listenPort = 0
        try {
            socket?.close()
        } catch (e: Exception) {
            Log.w(TAG, "关闭 ServerSocket 失败", e)
        }
        acceptThread?.interrupt()
        acceptThread = null
        val workers = pool
        pool = null
        try {
            workers?.shutdownNow()
        } catch (e: Exception) {
            Log.w(TAG, "关闭线程池失败", e)
        }
    }

    /** accept 循环：任何异常都不允许把线程打死 */
    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                val workers = pool
                if (workers == null || workers.isShutdown) {
                    closeQuietly(client)
                    continue
                }
                try {
                    workers.execute { handle(client) }
                } catch (e: Exception) {
                    Log.w(TAG, "提交连接任务失败", e)
                    closeQuietly(client)
                }
            } catch (e: Exception) {
                if (socket.isClosed) {
                    break
                }
                Log.w(TAG, "accept 失败", e)
                try {
                    Thread.sleep(50)
                } catch (interrupted: InterruptedException) {
                    break
                }
            }
        }
    }

    /** 单连接处理：读请求 -> 路由 -> 响应 */
    private fun handle(client: Socket) {
        var output: OutputStream? = null
        try {
            client.soTimeout = IO_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream(), 8192)
            val out = BufferedOutputStream(client.getOutputStream(), BUF_SIZE)
            output = out
            val requestLine = readLineLimited(input, MAX_REQUEST_LINE)
            if (requestLine == null || requestLine.isEmpty()) {
                writeText(out, 400, "Bad Request", "请求行不合法");
                return
            }
            // 读完请求头，顺手取出 Range
            var rangeHeader: String? = null
            var guard = 64
            while (guard-- > 0) {
                val line = readLineLimited(input, MAX_REQUEST_LINE) ?: break
                if (line.isEmpty()) {
                    break
                }
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val name = line.substring(0, colon).trim()
                    if (name.equals("Range", ignoreCase = true)) {
                        rangeHeader = line.substring(colon + 1).trim()
                    }
                }
            }
            val parts = requestLine.trim().split(' ').filter { it.isNotEmpty() }
            if (parts.size < 2) {
                writeText(out, 400, "Bad Request", "请求行不合法");
                return
            }
            val method = parts[0]
            val rawPath = parts[1]
            val path = rawPath.substringBefore('?');
            if (!method.equals("GET", ignoreCase = true)) {
                writeText(out, 405, "Method Not Allowed", "只支持 GET", listOf("Allow: GET"));
                return
            }
            if (path.length > MAX_REQUEST_LINE) {
                writeText(out, 404, "Not Found", "路径过长");
                return
            }
            val indexMatch = indexPattern.find(path)
            if (indexMatch != null) {
                servePlaylist(out, indexMatch.groupValues[1].toLong())
                return
            }
            val segmentMatch = segmentPattern.find(path)
            if (segmentMatch != null) {
                serveSegment(out, segmentMatch.groupValues[1].toLong(), segmentMatch.groupValues[2].toInt(), rangeHeader)
                return
            }
            writeText(out, 404, "Not Found", "未知路径");
        } catch (e: IOException) {
            // 客户端提前断开是常态，直接忽略
            Log.w(TAG, "客户端连接中断，忽略: " + e.message)
        } catch (e: Exception) {
            Log.w(TAG, "处理请求失败", e)
            val out = output
            if (out != null) {
                try {
                    writeText(out, 500, "Internal Server Error", "服务器内部错误");
                } catch (ignored: Exception) {
                    Log.w(TAG, "写 500 响应失败", ignored)
                }
            }
        } finally {
            closeQuietly(client)
        }
    }

    /** 生成并返回 EVENT 型 HLS 播放列表；每次请求都重新向内核要一份最新切片状态 */
    private fun servePlaylist(out: OutputStream, taskId: Long) {
        val dto = Engine.segments(taskId)
        val playable = dto?.playable
        if (dto == null || playable == null || playable.isEmpty()) {
            writeText(out, 404, "Not Found", "该任务暂无可播放切片");
            return
        }
        var maxDuration = 0.0
        for (seg in playable) {
            if (seg.duration > maxDuration) {
                maxDuration = seg.duration
            }
        }
        val target = max(1, ceil(maxDuration).toInt())
        val body = StringBuilder(256)
        body.append("#EXTM3U\n")
        body.append("#EXT-X-VERSION:3\n")
        body.append("#EXT-X-TARGETDURATION:")
        body.append(target)
        body.append("\n")
        body.append("#EXT-X-MEDIA-SEQUENCE:0\n")
        body.append("#EXT-X-PLAYLIST-TYPE:EVENT\n")
        for (seg in playable) {
            body.append("#EXTINF:")
            body.append(formatSeconds(seg.duration))
            body.append(",\n")
            body.append("s/")
            body.append(seg.index)
            body.append(".ts\n")
        }
        if (dto.allDone) {
            // 全部下完才是点播，未下完时保持 EVENT 列表，让播放器按 TARGETDURATION 自动重载
            body.append("#EXT-X-ENDLIST\n")
        }
        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        writeHeader(out, 200, "OK", bytes.size.toLong(), "application/vnd.apple.mpegurl", emptyList())
        out.write(bytes)
        out.flush()
    }

    /** 返回单个 ts 切片，支持 Range */
    private fun serveSegment(out: OutputStream, taskId: Long, wanted: Int, rangeHeader: String?) {
        val dto = Engine.segments(taskId)
        if (dto == null) {
            writeText(out, 404, "Not Found", "该任务不存在");
            return
        }
        val slice = dto.segments.firstOrNull { it.index == wanted && it.complete }
        if (slice == null) {
            writeText(out, 404, "Not Found", "切片尚未下载完成");
            return
        }
        val workDir = File(dto.workDir)
        val basePath = try {
            workDir.canonicalPath
        } catch (e: IOException) {
            Log.w(TAG, "解析工作目录失败", e)
            writeText(out, 500, "Internal Server Error", "工作目录不可用");
            return
        }
        val file = File(workDir, slice.file)
        val canonical = try {
            file.canonicalPath
        } catch (e: IOException) {
            Log.w(TAG, "解析切片路径失败", e)
            writeText(out, 404, "Not Found", "切片路径不可用");
            return
        }
        // 防目录穿越：必须落在工作目录内
        if (canonical != basePath && !canonical.startsWith(basePath + File.separator)) {
            Log.w(TAG, "拒绝越界路径: " + canonical)
            writeText(out, 404, "Not Found", "切片路径非法");
            return
        }
        if (!file.isFile) {
            writeText(out, 404, "Not Found", "切片文件不存在");
            return
        }
        val total = file.length()
        if (total <= 0L) {
            writeText(out, 404, "Not Found", "切片文件为空");
            return
        }
        var start = 0L
        var end = total - 1L
        var partial = false
        val range = rangeHeader
        if (range != null && range.startsWith("bytes=", ignoreCase = true)) {
            val spec = range.substring(6).trim()
            val dash = spec.indexOf('-')
            if (dash > 0 || (dash == 0 && spec.length > 1)) {
                val startText = spec.substring(0, if (dash > 0) dash else 0).trim()
                val endText = spec.substring(if (dash > 0) dash + 1 else 1).trim()
                if (startText.isNotEmpty()) {
                    start = startText.toLongOrNull() ?: -1L
                    end = if (endText.isNotEmpty()) (endText.toLongOrNull() ?: -1L) else total - 1L
                } else {
                    // bytes=-N 表示末尾 N 字节
                    val suffix = endText.toLongOrNull() ?: 0L
                    start = if (suffix >= total) 0L else total - suffix
                    end = total - 1L
                }
                if (start < 0L || end < 0L || start >= total || start > end) {
                    val headers = listOf("Content-Range: bytes */" + total)
                    writeHeader(out, 416, "Range Not Satisfiable", 0L, "text/plain; charset=utf-8", headers)
                    out.flush()
                    return
                }
                if (end > total - 1L) {
                    end = total - 1L
                }
                partial = true
            }
        }
        val length = end - start + 1L
        val headers = ArrayList<String>(2)
        headers.add("Accept-Ranges: bytes")
        if (partial) {
            headers.add("Content-Range: bytes " + start + "-" + end + "/" + total)
        }
        val code = if (partial) 206 else 200
        val reason = if (partial) "Partial Content" else "OK"
        val contentType = "video/mp2t"
        Log.d(TAG, "发送切片: " + slice.file + " 区间 " + start + "-" + end + "/" + total)
        writeHeader(out, code, reason, length, contentType, headers)
        val stream = FileInputStream(file)
        try {
            if (start > 0L) {
                stream.channel.position(start)
            }
            val buffer = ByteArray(BUF_SIZE)
            var remaining = length
            while (remaining > 0L) {
                val want = if (remaining > buffer.size) buffer.size else remaining.toInt()
                val read = stream.read(buffer, 0, want)
                if (read < 0) {
                    break
                }
                out.write(buffer, 0, read)
                remaining -= read.toLong()
            }
            out.flush()
        } finally {
            try {
                stream.close()
            } catch (e: IOException) {
                Log.w(TAG, "关闭切片文件失败", e)
            }
        }
    }

    // ------------------------------------------------------------------ HTTP 工具

    /** 写响应头 */
    private fun writeHeader(
        out: OutputStream,
        code: Int,
        reason: String,
        contentLength: Long,
        contentType: String?,
        extraHeaders: List<String>
    ) {
        val sb = StringBuilder(256)
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        if (contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n")
        }
        sb.append("Content-Length: ").append(contentLength).append("\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("Access-Control-Allow-Origin: *\r\n")
        for (header in extraHeaders) {
            sb.append(header).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.UTF_8))
        out.flush()
    }

    /** 写一个纯文本响应 */
    private fun writeText(out: OutputStream, code: Int, reason: String, message: String, extraHeaders: List<String> = emptyList()) {
        val bytes = message.toByteArray(StandardCharsets.UTF_8)
        writeHeader(out, code, reason, bytes.size.toLong(), "text/plain; charset=utf-8", extraHeaders)
        out.write(bytes)
        out.flush()
    }

    /** 逐字节读一行，超长返回 null */
    private fun readLineLimited(input: InputStream, limit: Int): String? {
        val sb = StringBuilder(128)
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (b == '\n'.code) {
                return sb.toString()
            }
            if (b == '\r'.code) {
                continue
            }
            sb.append(b.toChar())
            if (sb.length > limit) {
                return null
            }
        }
    }

    /** duration 保留 3 位小数，避免出现科学计数法 */
    private fun formatSeconds(value: Double): String {
        val safe = if (value.isNaN() || value < 0.0) 0.0 else value
        val thousandths = Math.round(safe * 1000.0)
        val whole = thousandths / 1000L
        val fraction = thousandths % 1000L
        return whole.toString() + "." + fraction.toString().padStart(3, '0')
    }

    private fun closeQuietly(socket: Socket?) {
        try {
            socket?.close()
        } catch (e: IOException) {
            // 忽略
        }
    }
}
