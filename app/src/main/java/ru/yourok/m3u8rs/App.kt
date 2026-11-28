package ru.yourok.m3u8rs

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 三页结构：下载 / 任务 / 设置，底部 dock（图标 + 文字 + 任务进度环）。
 * 播放器是覆盖式全屏页，不参与底部导航。
 */
@Composable
fun App(ctx: Context, incomingUrl: String, onConsumeIncoming: () -> Unit) {
    val prefs = remember { Prefs(ctx) }
    Anim.apply(prefs)
    var tab by remember { mutableStateOf(0) }
    var playing by remember { mutableStateOf<TaskDto?>(null) }
    var runningCount by remember { mutableStateOf(0) }
    var progress by remember { mutableStateOf<Float?>(null) }
    val dark = isSystemInDarkTheme()

    // dock 进度环用的轻量轮询：只在有任务跑的时候才频繁查，空闲时 4s 一次。
    LaunchedEffect(Unit) {
        while (true) {
            val list = withContext(Dispatchers.IO) { Engine.list() }
            val run = list.filter { it.running }
            runningCount = run.size
            progress = when {
                run.isEmpty() -> null
                else -> {
                    val total = run.sumOf { it.segments.toLong() }
                    val done = run.sumOf { it.segmentsDone.toLong() }
                    when {
                        total > 0 -> (done.toFloat() / total).coerceIn(0f, 1f)
                        else -> run.mapNotNull { it.progress }.average().toFloat().takeIf { !it.isNaN() }
                    }
                }
            }
            delay(if (run.isEmpty()) 4000 else 1000)
        }
    }

    AppTheme(dark = dark) {
        val cur = playing
        if (cur != null) {
            PlayerScreen(task = cur, onBack = { playing = null })
        } else {
            Scaffold(
                bottomBar = {
                    DockBar(
                        selected = tab,
                        runningCount = runningCount,
                        progress = progress,
                        onSelect = { tab = it },
                    )
                },
                containerColor = MiuixTheme.colorScheme.background,
                // 内层页面自己处理系统栏（顶栏用 windowInsetsPadding），这里不能再吃一遍，
                // 否则标题会被状态栏顶两次、上方多出一条空白带。
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { pad ->
                val density = LocalDensity.current
                Box(modifier = Modifier.fillMaxSize().padding(pad)) {
                    AnimatedContent(
                        targetState = tab,
                        transitionSpec = {
                            val dir = if (targetState > initialState) 1 else -1
                            val px = with(density) { Anim.slide(18).dp.roundToPx() }
                            (fadeIn(tween(Anim.dur(180))) + slideInHorizontally(
                                tween(Anim.dur(180)),
                            ) { dir * px })
                                .togetherWith(
                                    fadeOut(tween(Anim.dur(140))) + slideOutHorizontally(
                                        tween(Anim.dur(180)),
                                    ) { -dir * (px / 2) },
                                )
                        },
                        label = "tab",
                    ) { t ->
                        when (t) {
                            1 -> TasksScreen(ctx = ctx, onPlay = { playing = it })
                            2 -> SettingsScreen(prefs = prefs)
                            else -> HomeScreen(
                                ctx = ctx,
                                prefs = prefs,
                                incomingUrl = incomingUrl,
                                onConsumeIncoming = onConsumeIncoming,
                                onStarted = { tab = 1 },
                            )
                        }
                    }
                }
            }
        }
    }
}
