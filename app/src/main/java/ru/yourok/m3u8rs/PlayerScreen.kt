@file:OptIn(
    androidx.media3.common.util.UnstableApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package ru.yourok.m3u8rs

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.util.Rational
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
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
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import kotlin.math.abs

/**
 * 播放页。竖屏是：视频区 + 控制卡 + 切片 + 地址；
 * 点「全屏」进横屏沉浸态，控制条浮在画面上，3.5 秒无操作自动淡出。
 *
 * 手势（竖屏、全屏都生效）：
 *   单击 = 显隐控制条   双击 = 播放/暂停
 *   左右滑 = 拖动进度   左半屏上下滑 = 亮度   右半屏上下滑 = 音量
 */
private val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

@Composable
fun PlayerScreen(task: TaskDto, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scheme = MiuixTheme.colorScheme
    val activity = remember(ctx) { ctx.findActivity() }
    val prefs = remember(ctx) { Prefs(ctx) }
    val audio = remember(ctx) { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    var segs by remember { mutableStateOf<SegmentsDto?>(null) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(true) }
    var buffering by remember { mutableStateOf(true) }
    var err by remember { mutableStateOf("") }
    var switched by remember { mutableStateOf(false) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var retries by remember { mutableIntStateOf(0) }
    var localFile by remember { mutableStateOf<File?>(null) }
    var remuxing by remember { mutableStateOf(false) }

    // 播放器附加功能的状态
    var speed by remember { mutableFloatStateOf(prefs.playerSpeed) }
    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var fullscreen by remember { mutableStateOf(false) }
    var showControls by remember { mutableStateOf(true) }
    var speedMenu by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }

    val exo = remember {
        ExoPlayer.Builder(ctx).build().apply {
            playWhenReady = true
            setPlaybackSpeed(speed)
        }
    }
    val scope = rememberCoroutineScope()

    fun playLocalFile(f: File) {
        val ext = f.extension.lowercase()
        val mime = when (ext) {
            "ts", "m2ts" -> MimeTypes.VIDEO_MP2T
            "mp4", "m4v" -> MimeTypes.VIDEO_MP4
            "mkv" -> MimeTypes.VIDEO_MATROSKA
            "webm" -> MimeTypes.VIDEO_WEBM
            else -> null
        }
        // 同名 .srt 当外挂字幕（导出/下载时内核会把字幕写成同名字幕文件）
        val subs = ArrayList<MediaItem.SubtitleConfiguration>()
        val srt = File(f.parentFile ?: File("/"), f.nameWithoutExtension + ".srt")
        if (srt.exists() && srt.length() > 0) {
            subs.add(
                MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(srt))
                    .setMimeType(MimeTypes.APPLICATION_SUBRIP)
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
            )
        }
        val item = MediaItem.Builder()
            .setUri(Uri.fromFile(f))
            .apply {
                if (mime != null) setMimeType(mime)
                if (subs.isNotEmpty()) setSubtitleConfigurations(subs)
            }
            .build()
        val factory = DefaultMediaSourceFactory(ctx, DefaultExtractorsFactory())
        localFile = f
        err = ""
        exo.setMediaSource(factory.createMediaSource(item))
        exo.prepare()
        exo.playWhenReady = true
        exo.setPlaybackSpeed(speed)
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
        exo.setPlaybackSpeed(speed)
    }

    fun applySpeed(s: Float) {
        speed = s
        prefs.playerSpeed = s
        exo.playbackParameters = PlaybackParameters(s)
        hint = "倍速 " + fmtSpeed(s)
        scope.launch {
            delay(1200)
            if (hint.startsWith("倍速")) hint = ""
        }
    }

    fun togglePlay() {
        if (exo.isPlaying) exo.pause() else exo.play()
    }

    fun seekBy(ms: Long) {
        val target = (exo.currentPosition + ms).coerceIn(0L, if (duration > 0) duration else Long.MAX_VALUE)
        exo.seekTo(target)
        hint = (if (ms >= 0) "+" else "") + (ms / 1000) + "s  " + fmtMs(target)
    }

    // ---- 进入 / 退出全屏：转方向 + 隐藏系统栏 + 保留屏幕常亮 ----
    fun enterFullscreen() {
        fullscreen = true
        showControls = true
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (activity != null) {
            WindowInsetsControllerCompat(activity.window, view).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    fun exitFullscreen() {
        fullscreen = false
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (activity != null) {
            WindowInsetsControllerCompat(activity.window, view).show(WindowInsetsCompat.Type.systemBars())
        }
    }

    BackHandler(enabled = fullscreen) { exitFullscreen() }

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
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (activity != null) {
                WindowInsetsControllerCompat(activity.window, view).show(WindowInsetsCompat.Type.systemBars())
            }
            activity?.window?.attributes?.let { lp ->
                lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                activity.window.attributes = lp
            }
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
                if (state == Player.STATE_READY) err = ""
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val code = error.errorCodeName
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
            buffered = exo.bufferedPosition
            playing = exo.isPlaying
            buffering = exo.playbackState == ExoPlayer.STATE_BUFFERING
            delay(500)
        }
    }

    // 全屏时控制条自动隐藏；暂停状态常显（免得一暂停就没法点继续）
    LaunchedEffect(showControls, playing, fullscreen, speedMenu, err) {
        if (fullscreen && showControls && playing && !speedMenu && err.isBlank()) {
            delay(3500)
            showControls = false
        }
    }

    LaunchedEffect(hint) {
        if (hint.isNotEmpty()) {
            delay(1400)
            hint = ""
        }
    }

    val snap = segs
    val maxVideoH = (LocalConfiguration.current.screenHeightDp * 0.42f).dp
    val doneCount = snap?.completed ?: 0
    val totalCount = snap?.segments?.size ?: task.segments
    val cachedLabel = snap?.let { fmtMs((it.playableSeconds * 1000).toLong()) } ?: "--:--"
    val titleText = if (task.title.isBlank()) "边下边看" else task.title

    // 手势层：单独一层透明 Box 盖在 PlayerView 上，避免 SurfaceView 吞掉触摸
    val gestureLayer = Modifier
        .fillMaxSize()
        .pointerInput(duration) {
            detectTapGestures(
                onTap = { if (fullscreen) showControls = !showControls },
                onDoubleTap = {
                    togglePlay()
                    showControls = true
                },
            )
        }
        .pointerInput(duration) {
            val w = size.width.toFloat().coerceAtLeast(1f)
            val h = size.height.toFloat().coerceAtLeast(1f)
            var mode = 0 // 0 未定，1 进度，2 音量，3 亮度
            var accX = 0f
            var accY = 0f
            var startPos = 0L
            var startVol = 0
            var maxVol = 1
            var startBright = 0f
            detectDragGestures(
                onDragStart = { off ->
                    mode = 0
                    accX = 0f
                    accY = 0f
                    startPos = exo.currentPosition
                    startVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    startBright = activity?.window?.attributes?.screenBrightness ?: currentBrightness(ctx)
                    if (startBright < 0f) startBright = currentBrightness(ctx)
                },
                onDrag = { change, amount ->
                    accX += amount.x
                    accY += amount.y
                    if (mode == 0) {
                        if (abs(accX) > 18f || abs(accY) > 18f) {
                            mode = if (abs(accX) > abs(accY)) 1 else if (change.position.x < w / 2f) 3 else 2
                        }
                    }
                    when (mode) {
                        1 -> {
                            if (duration > 0) {
                                val delta = (accX / w * duration).toLong()
                                val target = (startPos + delta).coerceIn(0L, duration)
                                hint = fmtMs(target) + "  /  " + fmtMs(duration) + "   " +
                                    (if (delta >= 0) "+" else "") + (delta / 1000) + "s"
                            }
                        }
                        2 -> {
                            val v = (startVol - (accY / h * maxVol * 1.2f)).toInt().coerceIn(0, maxVol)
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0)
                            hint = "音量 " + (v * 100 / maxVol) + "%"
                        }
                        3 -> {
                            val b = (startBright - accY / h * 1.2f).coerceIn(0.02f, 1f)
                            activity?.window?.attributes?.let { lp ->
                                lp.screenBrightness = b
                                activity.window.attributes = lp
                            }
                            hint = "亮度 " + (b * 100).toInt() + "%"
                        }
                    }
                    change.consume()
                },
                onDragEnd = {
                    if (mode == 1 && duration > 0) {
                        val delta = (accX / w * duration).toLong()
                        exo.seekTo((startPos + delta).coerceIn(0L, duration))
                    }
                    mode = 0
                    accX = 0f
                    accY = 0f
                },
                onDragCancel = {
                    mode = 0
                    accX = 0f
                    accY = 0f
                },
            )
        }

    val videoLayer: @Composable (Modifier) -> Unit = { m ->
        Box(modifier = m.background(Color.Black), contentAlignment = Alignment.Center) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { c ->
                    PlayerView(c).apply {
                        player = exo
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        keepScreenOn = true
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                update = { v -> v.resizeMode = resizeMode },
            )
            Box(gestureLayer)
            if (hint.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(hint, color = Color.White, style = MiuixTheme.textStyles.footnote1, maxLines = 1)
                }
            }
            if (err.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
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
                        DarkChip(if (remuxing) "转换中…" else "重试") {
                            err = ""
                            try {
                                val f = localFile
                                if (f != null) playLocalFile(f) else playStream()
                            } catch (t: Throwable) {
                                err = t.message ?: "重试失败"
                            }
                        }
                        val lf = localFile
                        if (lf != null && lf.extension.equals("ts", ignoreCase = true) && task.id > 0) {
                            Spacer(Modifier.width(8.dp))
                            DarkChip(if (remuxing) "转换中…" else "转 MP4 后重播") {
                                if (!remuxing) {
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
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (fullscreen) {
        // ---------- 全屏沉浸态 ----------
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            videoLayer(Modifier.fillMaxSize())

            if (showControls) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DarkChip("退出全屏") { exitFullscreen() }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            titleText,
                            color = Color.White,
                            style = MiuixTheme.textStyles.footnote1,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        SeekBar(
                            position = position,
                            duration = duration,
                            buffered = buffered,
                            accent = scheme.primary,
                            track = Color.White.copy(alpha = 0.28f),
                            onSeek = { exo.seekTo(it) },
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                fmtMs(position) + " / " + if (duration > 0) fmtMs(duration) else "--:--",
                                color = Color.White,
                                style = MiuixTheme.textStyles.footnote2,
                            )
                            Spacer(Modifier.weight(1f))
                            DarkChip(fmtSpeed(speed)) { speedMenu = !speedMenu }
                            Spacer(Modifier.width(6.dp))
                            DarkChip(if (playing) "暂停" else "播放") { togglePlay() }
                            Spacer(Modifier.width(6.dp))
                            DarkChip(if (err.isNotBlank()) "播放出错" else "已缓存 " + doneCount + "/" + totalCount) {}
                        }
                        if (speedMenu) {
                            Spacer(Modifier.height(8.dp))
                            SpeedRow(speed, scheme.primary) { s ->
                                applySpeed(s)
                                speedMenu = false
                            }
                        }
                    }
                }
            }
        }
    } else {
        // ---------- 竖屏常态 ----------
        Scaffold(
            topBar = {
                SmallTopAppBar(
                    title = titleText,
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
                videoLayer(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect.coerceIn(1f, 2.6f))
                        .heightIn(max = maxVideoH)
                        .clip(RoundedCornerShape(20.dp))
                )

                Spacer(Modifier.height(12.dp))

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
                    Spacer(Modifier.height(8.dp))
                    SeekBar(
                        position = position,
                        duration = duration,
                        buffered = buffered,
                        accent = scheme.primary,
                        track = scheme.surfaceVariant,
                        onSeek = { exo.seekTo(it) },
                    )
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            fmtMs(position) + " / " + if (duration > 0) fmtMs(duration) else "--:--",
                            style = MiuixTheme.textStyles.footnote2,
                            color = scheme.onBackgroundVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            "拖动进度条可跳转",
                            style = MiuixTheme.textStyles.footnote2,
                            color = scheme.onBackgroundVariant,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SeekChip("-10s") { seekBy(-10_000L) }
                        SeekChip("+10s") { seekBy(10_000L) }
                        SeekChip("-1m") { seekBy(-60_000L) }
                        SeekChip("+1m") { seekBy(60_000L) }
                        Button(
                            onClick = { togglePlay() },
                            minWidth = 0.dp,
                            insideMargin = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
                        ) {
                            Text(if (playing) "暂停" else "播放")
                        }
                        SeekChip(fmtSpeed(speed)) { speedMenu = !speedMenu }
                        SeekChip(resizeLabel(resizeMode)) { resizeMode = nextResize(resizeMode) }
                        SeekChip("全屏") { enterFullscreen() }
                        SeekChip("画中画") {
                            exitFullscreen()
                            try {
                                activity?.enterPictureInPictureMode(
                                    PictureInPictureParams.Builder()
                                        .setAspectRatio(Rational(16, 9))
                                        .build()
                                )
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    if (speedMenu) {
                        Spacer(Modifier.height(10.dp))
                        Text("播放速度", style = MiuixTheme.textStyles.footnote2, color = scheme.onBackgroundVariant)
                        Spacer(Modifier.height(6.dp))
                        SpeedRow(speed, scheme.primary) { s ->
                            applySpeed(s)
                            speedMenu = false
                        }
                    }
                    Spacer(Modifier.height(8.dp))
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
}

/** 可拖动进度条：底轨 + 已缓冲 + 已播放 + 拖拽圆点，自带点按跳转。 */
@Composable
private fun SeekBar(
    position: Long,
    duration: Long,
    buffered: Long,
    accent: Color,
    track: Color,
    onSeek: (Long) -> Unit,
) {
    var dragFrac by remember { mutableStateOf<Float?>(null) }
    var widthPx by remember { mutableIntStateOf(1) }
    val playFrac = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val bufFrac = if (duration > 0) (buffered.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val frac = dragFrac ?: playFrac

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                detectDragGestures(
                    onDragStart = { off -> dragFrac = (off.x / widthPx).coerceIn(0f, 1f) },
                    onDrag = { change, _ ->
                        dragFrac = (change.position.x / widthPx).coerceIn(0f, 1f)
                        change.consume()
                    },
                    onDragEnd = {
                        val f = dragFrac
                        if (f != null) onSeek((f * duration).toLong())
                        dragFrac = null
                    },
                    onDragCancel = { dragFrac = null },
                )
            }
            .pointerInput(duration) {
                if (duration <= 0) return@pointerInput
                detectTapGestures { off -> onSeek(((off.x / widthPx).coerceIn(0f, 1f) * duration).toLong()) }
            },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val h = 4.dp.toPx()
            val knob = 6.5.dp.toPx()
            val cy = size.height / 2f
            drawRoundRect(
                color = track,
                topLeft = Offset(0f, cy - h / 2f),
                size = Size(size.width, h),
                cornerRadius = CornerRadius(h / 2f),
            )
            if (bufFrac > 0f) {
                drawRoundRect(
                    color = accent.copy(alpha = 0.35f),
                    topLeft = Offset(0f, cy - h / 2f),
                    size = Size(size.width * bufFrac, h),
                    cornerRadius = CornerRadius(h / 2f),
                )
            }
            if (frac > 0f) {
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(0f, cy - h / 2f),
                    size = Size(size.width * frac, h),
                    cornerRadius = CornerRadius(h / 2f),
                )
            }
            drawCircle(
                color = accent,
                radius = knob,
                center = Offset((size.width * frac).coerceIn(knob, (size.width - knob).coerceAtLeast(knob)), cy),
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.9f),
                radius = knob / 2.2f,
                center = Offset((size.width * frac).coerceIn(knob, (size.width - knob).coerceAtLeast(knob)), cy),
            )
        }
    }
}

/** 倍速档位一行。 */
@Composable
private fun SpeedRow(current: Float, accent: Color, onPick: (Float) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SPEEDS.forEach { s ->
            val sel = abs(s - current) < 0.001f
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (sel) accent else Color.White.copy(alpha = 0.16f))
                    .clickable { onPick(s) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Text(
                    fmtSpeed(s),
                    color = if (sel) Color.White else Color.White.copy(alpha = 0.85f),
                    style = MiuixTheme.textStyles.footnote2,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 固定尺寸胶囊按钮：文字锁死单行，miuix 的 TextButton 会把 "-10s" 折成两行。 */
@Composable
private fun SeekChip(label: String, onClick: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surfaceVariant)
            .clickable { onClick() }
            .padding(horizontal = 14.dp),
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

/** 压在视频上的深色胶囊。 */
@Composable
private fun DarkChip(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.18f))
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = Color.White,
            style = MiuixTheme.textStyles.footnote2,
            maxLines = 1,
            softWrap = false,
        )
    }
}

private fun fmtSpeed(s: Float): String {
    val v = if (abs(s - s.toInt()) < 0.001f) s.toInt().toString() else String.format("%.2f", s).trimEnd('0').trimEnd('.')
    return v + "x"
}

private fun resizeLabel(mode: Int): String = when (mode) {
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "裁剪"
    AspectRatioFrameLayout.RESIZE_MODE_FILL -> "拉伸"
    else -> "适应"
}

private fun nextResize(mode: Int): Int = when (mode) {
    AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
}

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun currentBrightness(ctx: Context): Float {
    return try {
        val v = android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS)
        (v / 255f).coerceIn(0.02f, 1f)
    } catch (_: Throwable) {
        0.5f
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
