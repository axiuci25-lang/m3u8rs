package ru.yourok.m3u8rs

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** 列表项错峰入场：第 index 项延迟 index*25ms 淡入上移，最多错 12 项。 */
@Composable
fun StaggerIn(index: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    if (!Anim.staggered) {
        Box(modifier) { content() }
        return
    }
    val density = LocalDensity.current
    val rise = with(density) { 14.dp.toPx() }
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(index.coerceIn(0, 12) * 25L)
        a.animateTo(1f, tween(Anim.dur(220)))
    }
    Box(
        modifier.graphicsLayer {
            alpha = a.value
            translationY = (1f - a.value) * rise
        },
    ) { content() }
}

/** 数值滚动：目标值变化时用 400ms 追上去（"全部"档位才开）。 */
@Composable
fun RollingLong(value: Long): Long {
    if (!Anim.rollNumbers) return value
    val a = remember { Animatable(value.toFloat()) }
    LaunchedEffect(value) {
        if (a.value == 0f) a.snapTo(value.toFloat()) else a.animateTo(value.toFloat(), tween(Anim.dur(400)))
    }
    return a.value.toLong()
}
