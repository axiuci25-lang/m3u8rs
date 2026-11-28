@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package ru.yourok.m3u8rs

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/**
 * 边下边看：把已完成切片通过本地 HLS 服务喂给 ExoPlayer。
 * playlist 是 EVENT 类型、未完成时没有 ENDLIST，播放器会按 TARGETDURATION 自动重载，
 * 所以下载越往后，可播放时长会自动变长。下载完成后自动切到最终合并文件。
 *
 * 画面按视频真实比例铺满宽度，不再用整屏黑底 + FIT（那样上下会留下大黑边）。
 */
@Composable
fun PlayerScreen(task: TaskDto, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MiuixTheme.colorScheme
    var segs by remember { mutableStateOf<SegmentsDto?>(null) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf("") }
    var switched by remember { mutableStateOf(false) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var retries by remember { mutableIntStateOf(0) }
    // 当前在播的本地文件（.ts 播放失败时要用它判断能否"转 MP4 后重播"）。
    var localFile by remember { mutableStateOf<File?>(null) }
    var remuxing by remember { mutableStateOf(false) }

    val exo = remember {
        ExoPlayer.Builder(ctx).build().apply { playWhenReady = true }
    }
    val scope = rememberCoroutineScope()

    /**
     * 播放本地文件。必须显式给 MIME 和 extractor 工厂：只丢一个 file:// 进去时
     * 媒体类型靠嗅探，.ts 很可能被判成未知容器直接 ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED。
     */
    fun playLocalFile(f: File) {
        val ext = f.extension.lowercase()
        val mime = when (ext) {
            "ts", "m2ts" -> MimeTypes.VIDEO_MP2T
            "mp4", "m4v" -> MimeTypes.VIDEO_MP4
            "mkv" -> MimeTypes.VIDEO_MATROSKA
            "webm" -> MimeTypes.VIDEO_WEBM
            else -> null
        }
        val item = MediaItem.Builder()
            .setUri(Uri.fromFile(f))
            .apply { if (mime != null) setMimeType(mime) }
            .build()
        val factory = DefaultMediaSourceFactory(ctx, DefaultExtractorsFactory())
        localFile = f
        err = ""
        exo.setMediaSource(factory.createMediaSource(item))
        exo.prepare()
        exo.playWhenReady = true
    }

    fun playStream() {
        LocalStreamServer.start()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("m3u8rs-player")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
        val src = HlsMediaSource.Factory(http)
            .setAllowChunklessPreparation(false)
            .createMediaSource(MediaItem.fromUri(LocalStreamServer.url(task.id)))
        exo.setMediaSource(src)
        exo.prepare()
        exo.playWhenReady = true
    }

    DisposableEffect(Unit) {
        try {
            val done = File(task.filePath)
            if (task.state == "done" && task.filePath.isNotBlank() && done.exists() && done.length() > 0) {
                playLocalFile(done)
                switched = true
            } else {
                playStream()
            }
        } catch (t: Throwable) {
            err = t.message ?: "播放器初始化失败"
        }
        onDispose {
            exo.release()
            if (!switched) LocalStreamServer.stop()
        }
    }

    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val r = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                    if (r > 0.2f && r < 5f) aspect = r
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                // 任何一次成功进入 READY 都清掉旧错误，避免"已恢复但仍显示播放失败"
                if (state == Player.STATE_READY) err = ""
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val code = error.errorCodeName
                // 合并阶段内核会删掉切片目录，边下边看的 EVENT 列表会短暂 404；
                // 这里自动重试，等切到最终文件就自然恢复，不把瞬时错误暴露给用户。
                if (!switched && retries < 8) {
                    retries++
                    err = ""
                    buffering = true
                    scope.launch {
                        delay(800L * retries)
                        if (!switched) {
                            try {
                                playStream()
                            } catch (t: Throwable) {
                                err = t.message ?: "重试失败"
                            }
                        }
                    }
                } else {
                    err = code + ": " + (error.message ?: "")
                }
            }
        }
        exo.addListener(listener)
        onDispose { exo.removeListener(listener) }
    }

    LaunchedEffect(task.id) {
        while (true) {
            segs = withContext(Dispatchers.IO) { Engine.segments(task.id) }
            if (!switched) {
                val cur = withContext(Dispatchers.IO) { Engine.list().firstOrNull { it.id == task.id } }
                // 合并阶段内核已把 ts 改名为最终文件（remux 前就先 set_file），
                // 所以 state 为 merging 时也应该立刻切过去，避免盯着一个会 404 的播放列表。
                if (cur != null && (cur.state == "done" || cur.state == "merging") && cur.filePath.isNotBlank()) {
                    val f = File(cur.filePath)
                    if (f.exists() && f.length() > 0) {
                        val pos = exo.currentPosition.coerceAtLeast(0L)
                        playLocalFile(f)
                        exo.seekTo(pos)
                        switched = true
                        LocalStreamServer.stop()
                    }
                }
            }
            position = exo.currentPosition
            duration = if (exo.duration > 0) exo.duration else 0L
            playing = exo.isPlaying
            buffering = exo.playbackState == ExoPlayer.STATE_BUFFERING
            delay(600)
        }
    }

    val snap = segs
    // 视频区最多占屏高 42%，横屏片源 + 竖屏手机时不至于把下面全挤走。
    val maxVideoH = (LocalConfiguration.current.screenHeightDp * 0.42f).dp
    val doneCount = snap?.completed ?: 0
    val totalCount = snap?.segments?.size ?: task.segments
    val cachedLabel = snap?.let { fmtMs((it.playableSeconds * 1000).toLong()) } ?: "--:--"

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = if (task.title.isBlank()) "边下边看" else task.title,
                color = scheme.background,
                navigationIcon = { TextButton(text = "返回", onClick = onBack, minWidth = 0.dp) },
            )
        },
        containerColor = scheme.background,
    ) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect.coerceIn(1f, 2.6f))
                    .heightIn(max = maxVideoH)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        PlayerView(c).apply {
                            player = exo
                            useController = false
                            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                            keepScreenOn = true
                            setShutterBackgroundColor(android.graphics.Color.BLACK)
                        }
                    },
                )
                if (err.isNotBlank()) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("播放失败", color = Color.White, style = MiuixTheme.textStyles.main)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            err,
                            color = Color.White.copy(alpha = 0.75f),
                            style = MiuixTheme.textStyles.footnote2,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                text = if (remuxing) "转换中…" else "重试",
                                onClick = {
                                    err = ""
                                    try {
                                        val f = localFile
                                        if (f != null) playLocalFile(f) else playStream()
                                    } catch (t: Throwable) {
                                        err = t.message ?: "重试失败"
                                    }
                                },
                                minWidth = 0.dp,
                            )
                            val lf = localFile
                            if (lf != null && lf.extension.equals("ts", ignoreCase = true) && task.id > 0) {
                                Spacer(Modifier.width(8.dp))
                                TextButton(
                                    text = if (remuxing) "转换中…" else "转 MP4 后重播",
                                    onClick = {
                                        if (remuxing) return@TextButton
                                        remuxing = true
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) { Engine.remuxToMp4(task.id) }
                                            remuxing = false
                                            if (res.ok && res.filePath.isNotBlank()) {
                                                val nf = File(res.filePath)
                                                if (nf.exists() && nf.length() > 0) {
                                                    try {
                                                        playLocalFile(nf)
                                                    } catch (t: Throwable) {
                                                        err = t.message ?: "重播失败"
                                                    }
                                                } else {
                                                    err = "转换完成但文件不存在"
                                                }
                                            } else {
                                                err = res.error.ifBlank { "转换失败" }
                                            }
                                        }
                                    },
                                    minWidth = 0.dp,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            Card(insideMargin = PaddingValues(14.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (err.isNotBlank()) "播放出错" else if (buffering) "缓冲中…" else if (playing) "播放中" else "已暂停",
                        style = MiuixTheme.textStyles.main,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "已缓存 " + doneCount + "/" + totalCount + " 片 · " + cachedLabel,
                        style = MiuixTheme.textStyles.footnote2,
                        color = scheme.onBackgroundVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                val prog = if (duration > 0) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
                LinearProgressIndicator(progress = prog, height = 4.dp)
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        fmtMs(position) + " / " + if (duration > 0) fmtMs(duration) else "--:--",
                        style = MiuixTheme.textStyles.footnote2,
                        color = scheme.onBackgroundVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    SeekChip("-10s") { exo.seekTo((exo.currentPosition - 10000).coerceAtLeast(0L)) }
                    Spacer(Modifier.width(6.dp))
                    Button(
                        onClick = { if (exo.isPlaying) exo.pause() else exo.play() },
                        minWidth = 0.dp,
                        insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    ) {
                        Text(if (playing) "暂停" else "播放")
                    }
                    Spacer(Modifier.width(6.dp))
                    SeekChip("+10s") { exo.seekTo(exo.currentPosition + 10000) }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (snap?.allDone == true) "全部切片已下载完成，已切换到合并文件，可自由拖动"
                    else "后面的切片还在下载，播到缓存末尾会自动等待（本次缓存 " + doneCount + " 片）",
                    style = MiuixTheme.textStyles.footnote2,
                    color = scheme.onBackgroundVariant,
                )
            }

            if (snap != null && snap.segments.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Card(insideMargin = PaddingValues(14.dp)) {
                    Text("切片进度", style = MiuixTheme.textStyles.main)
                    Spacer(Modifier.height(10.dp))
                    SegmentHeatmap(total = totalCount, done = doneCount)
                }
            }

            Spacer(Modifier.height(12.dp))
            Card(insideMargin = PaddingValues(14.dp)) {
                Text(
                    task.url,
                    style = MiuixTheme.textStyles.footnote2,
                    color = scheme.onBackgroundVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (task.filePath.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        task.filePath,
                        style = MiuixTheme.textStyles.footnote2,
                        color = scheme.onBackgroundVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 固定尺寸胶囊按钮：文字锁死单行，miuix 的 TextButton 会把 "-10s" 折成两行。 */
@Composable
private fun SeekChip(label: String, onClick: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .width(62.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surfaceVariant)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onBackground,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun fmtMs(ms: Long): String {
    if (ms <= 0) return "00:00"
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    val mm = if (m < 10) "0" + m else m.toString()
    val ss = if (s < 10) "0" + s else s.toString()
    return if (h > 0) h.toString() + ":" + mm + ":" + ss else mm + ":" + ss
}
