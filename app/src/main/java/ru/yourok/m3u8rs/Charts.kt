package ru.yourok.m3u8rs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 速度曲线：最近若干次采样的瞬时速度，平滑三次曲线 + 渐变填充 + 峰值/均值标注。
 * miuix 0.8.8 没有图表组件，这里是纯 Canvas 自绘。
 */
@Composable
fun SpeedChart(
    samples: List<Long>,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 96.dp,
    accent: Color = MiuixTheme.colorScheme.primary,
    emptyText: String = "还没采到速度，开始下载后这里会画出曲线",
) {
    val scheme = MiuixTheme.colorScheme
    val peak = samples.maxOrNull() ?: 0L
    val avg = if (samples.isEmpty()) 0L else samples.sum() / samples.size
    // 曲线出现时从左往右描一遍（"灵动"以上档位）。
    val appear = remember { Animatable(if (Anim.drawIn) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (Anim.drawIn) appear.animateTo(1f, tween(Anim.dur(520)))
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "峰值 " + Storage.formatBytes(peak) + "/s",
                style = MiuixTheme.textStyles.footnote2,
                color = accent,
            )
            Text(
                "均值 " + Storage.formatBytes(avg) + "/s",
                style = MiuixTheme.textStyles.footnote2,
                color = scheme.onBackgroundVariant,
            )
            Spacer(Modifier.weight(1f))
            Text(
                samples.size.toString() + " 点",
                style = MiuixTheme.textStyles.footnote2,
                color = scheme.onBackgroundVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Box(modifier = Modifier.fillMaxWidth().height(chartHeight), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxWidth().height(chartHeight)) {
                val w = size.width
                val h = size.height
                val padV = 8.dp.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 7f), 0f)
                for (i in 0..3) {
                    val y = padV + (h - padV * 2f) * i / 3f
                    drawLine(
                        color = scheme.dividerLine.copy(alpha = 0.45f),
                        start = Offset(0f, y),
                        end = Offset(w, y),
                        strokeWidth = 1f,
                        pathEffect = dash,
                    )
                }
                if (samples.size < 2) return@Canvas
                val top = max(peak, 1L).toFloat()
                val n = samples.size
                val dx = w / (n - 1).toFloat()
                val yOf = { v: Long -> padV + (h - padV * 2f) * (1f - (v / top).coerceIn(0f, 1f)) }
                val line = Path()
                val fill = Path()
                line.moveTo(0f, yOf(samples[0]))
                fill.moveTo(0f, h)
                fill.lineTo(0f, yOf(samples[0]))
                for (i in 1 until n) {
                    val x0 = dx * (i - 1)
                    val x1 = dx * i
                    val cx = (x0 + x1) / 2f
                    val y0 = yOf(samples[i - 1])
                    val y1 = yOf(samples[i])
                    line.cubicTo(cx, y0, cx, y1, x1, y1)
                    fill.cubicTo(cx, y0, cx, y1, x1, y1)
                }
                fill.lineTo(dx * (n - 1), h)
                fill.close()
                clipRect(right = w * appear.value.coerceIn(0f, 1f)) {
                    drawPath(
                        fill,
                        Brush.verticalGradient(
                            listOf(accent.copy(alpha = 0.32f), accent.copy(alpha = 0.02f)),
                            startY = 0f,
                            endY = h,
                        ),
                    )
                    drawPath(line, accent, style = Stroke(width = 2.dp.toPx()))
                    val lastX = dx * (n - 1)
                    val lastY = yOf(samples[n - 1])
                    drawCircle(accent.copy(alpha = 0.18f), radius = 6.dp.toPx(), center = Offset(lastX, lastY))
                    drawCircle(accent, radius = 3.dp.toPx(), center = Offset(lastX, lastY))
                }
            }
            if (samples.size < 2) {
                Text(
                    emptyText,
                    style = MiuixTheme.textStyles.footnote2,
                    color = scheme.onBackgroundVariant,
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
    }
}

/**
 * 切片进度热力条：宽度自适应卡片，每片一个小圆角方块，已完成用主色。
 */
@Composable
fun SegmentHeatmap(
    total: Int,
    done: Int,
    modifier: Modifier = Modifier,
    columns: Int = 24,
    gap: Dp = 2.dp,
    active: Color = MiuixTheme.colorScheme.primary,
) {
    if (total <= 0 || columns <= 0) return
    val scheme = MiuixTheme.colorScheme
    val idle = scheme.onBackgroundVariant.copy(alpha = 0.22f)
    val cols = minOf(columns, total)
    val rows = (total + cols - 1) / cols
    val doneClamped = done.coerceIn(0, total)
    val pct = (doneClamped * 100f / total)

    Column(modifier = modifier.fillMaxWidth()) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val gapTotal = gap * (cols - 1).toFloat()
            val cellSize = (maxWidth - gapTotal) / cols.toFloat()
            val rows2 = rows
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(cellSize * rows2 + gap * (rows2 - 1).toFloat()),
            ) {
                val g = gap.toPx()
                val c = (size.width - g * (cols - 1)) / cols
                for (i in 0 until total) {
                    val r = i / cols
                    val col = i % cols
                    drawRoundRect(
                        color = if (i < doneClamped) active else idle,
                        topLeft = Offset(col * (c + g), r * (c + g)),
                        size = Size(c, c),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(c * 0.28f, c * 0.28f),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(active, CircleShape))
            Spacer(Modifier.width(5.dp))
            Text(
                "已完成 " + doneClamped + "/" + total + "（" + String.format("%.1f", pct) + "%）",
                style = MiuixTheme.textStyles.footnote2,
                color = scheme.onBackgroundVariant,
            )
            Spacer(Modifier.weight(1f))
            Box(Modifier.size(7.dp).background(idle, CircleShape))
            Spacer(Modifier.width(5.dp))
            Text(
                "待下载 " + (total - doneClamped),
                style = MiuixTheme.textStyles.footnote2,
                color = scheme.onBackgroundVariant,
            )
        }
    }
}

/**
 * 单行切片条：一片一格，宽度铺满，比热力方块更省高度，折叠状态下也能看到分布。
 */
@Composable
fun SegmentStrip(
    total: Int,
    done: Int,
    modifier: Modifier = Modifier,
    height: Dp = 7.dp,
    active: Color = MiuixTheme.colorScheme.primary,
) {
    if (total <= 0) return
    val idle = MiuixTheme.colorScheme.onBackgroundVariant.copy(alpha = 0.22f)
    val d = done.coerceIn(0, total)
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val edge = 1.dp.toPx()
        val cw = (size.width - edge * (total - 1)) / total
        val r = androidx.compose.ui.geometry.CornerRadius(cw * 0.3f, cw * 0.3f)
        for (i in 0 until total) {
            drawRoundRect(
                color = if (i < d) active else idle,
                topLeft = Offset(i * (cw + edge), 0f),
                size = Size(cw.coerceAtLeast(1f), size.height),
                cornerRadius = r,
            )
        }
    }
}

/**
 * 迷你速度线：无坐标轴、无文字，给折叠的任务卡用。
 */
@Composable
fun MiniSparkline(
    samples: List<Long>,
    modifier: Modifier = Modifier,
    height: Dp = 34.dp,
    accent: Color = MiuixTheme.colorScheme.primary,
) {
    if (samples.size < 2) return
    val top = max(samples.maxOrNull() ?: 0L, 1L).toFloat()
    Canvas(modifier = modifier.fillMaxWidth().height(height)) {
        val w = size.width
        val h = size.height
        val pad = 3.dp.toPx()
        val n = samples.size
        val dx = w / (n - 1).toFloat()
        val line = Path()
        val fill = Path()
        fun yAt(i: Int) = pad + (h - pad * 2f) * (1f - (samples[i] / top).coerceIn(0f, 1f))
        line.moveTo(0f, yAt(0))
        fill.moveTo(0f, h)
        fill.lineTo(0f, yAt(0))
        for (i in 1 until n) {
            val x0 = dx * (i - 1)
            val x1 = dx * i
            val cx = (x0 + x1) / 2f
            line.cubicTo(cx, yAt(i - 1), cx, yAt(i), x1, yAt(i))
            fill.cubicTo(cx, yAt(i - 1), cx, yAt(i), x1, yAt(i))
        }
        fill.lineTo(dx * (n - 1), h)
        fill.close()
        drawPath(fill, Brush.verticalGradient(listOf(accent.copy(alpha = 0.26f), accent.copy(alpha = 0.02f)), 0f, h))
        drawPath(line, accent, style = Stroke(width = 1.6.dp.toPx()))
    }
}

