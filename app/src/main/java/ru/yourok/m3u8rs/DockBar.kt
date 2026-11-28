package ru.yourok.m3u8rs

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 底部 dock：三个手绘描边图标 + 文字，任务项带下载进度环。
 * 图标全部用 Canvas 画（miuix 只自带 5 个图标，也不引第三方向量库）。
 */
enum class DockKind { DOWNLOAD, TASKS, SETTINGS }

@Composable
fun DockBar(
    selected: Int,
    runningCount: Int,
    progress: Float?,
    onSelect: (Int) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    NavigationBar(color = scheme.surface, showDivider = true) {
        DockItem("下载", DockKind.DOWNLOAD, selected == 0, null, null) { onSelect(0) }
        DockItem(
            "任务",
            DockKind.TASKS,
            selected == 1,
            progress,
            if (runningCount > 0) runningCount.toString() else null,
        ) { onSelect(1) }
        DockItem("设置", DockKind.SETTINGS, selected == 2, null, null) { onSelect(2) }
    }
}

@Composable
private fun RowScope.DockItem(
    label: String,
    kind: DockKind,
    selected: Boolean,
    progress: Float?,
    badge: String?,
    onClick: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val tint by animateColorAsState(
        targetValue = if (selected) scheme.onSurfaceContainer
        else scheme.onSurfaceContainer.copy(alpha = NavigationBarDefaults.UnselectedAlpha),
        animationSpec = tween(Anim.dur(180)),
        label = "dockTint",
    )
    val ring by animateFloatAsState(
        targetValue = progress ?: 0f,
        animationSpec = tween(Anim.dur(420)),
        label = "dockRing",
    )
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .height(NavigationBarDefaults.ItemHeight)
            .weight(1f)
            .clickable(interaction, null) { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(
            modifier = Modifier
                .padding(top = NavigationBarDefaults.IconTopPadding)
                .size(NavigationBarDefaults.IconSize),
        ) {
            drawDockIcon(kind, tint, ring, progress != null)
        }
        Text(
            modifier = Modifier.padding(top = 2.dp, bottom = NavigationBarDefaults.BottomPadding),
            text = if (badge != null) label + " " + badge else label,
            color = tint,
            fontSize = NavigationBarDefaults.LabelFontSize,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

private fun DrawScope.drawDockIcon(
    kind: DockKind,
    color: Color,
    progress: Float,
    showRing: Boolean,
) {
    val s = size.minDimension
    val w = s * 0.085f
    val stroke = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun x(v: Float) = v * s
    fun y(v: Float) = v * s

    when (kind) {
        DockKind.DOWNLOAD -> {
            // 竖直箭头 + 底部托盘
            drawLine(color, Offset(x(0.5f), y(0.14f)), Offset(x(0.5f), y(0.60f)), w, StrokeCap.Round)
            val head = Path().apply {
                moveTo(x(0.28f), y(0.40f))
                lineTo(x(0.5f), y(0.62f))
                lineTo(x(0.72f), y(0.40f))
            }
            drawPath(head, color, style = stroke)
            val tray = Path().apply {
                moveTo(x(0.20f), y(0.72f))
                lineTo(x(0.20f), y(0.86f))
                lineTo(x(0.80f), y(0.86f))
                lineTo(x(0.80f), y(0.72f))
            }
            drawPath(tray, color, style = stroke)
        }

        DockKind.TASKS -> {
            // 左侧三条列表线 + 右侧进度环
            for (i in 0 until 3) {
                val yy = 0.26f + i * 0.24f
                val len = when (i) { 0 -> 0.46f; 1 -> 0.38f; else -> 0.28f }
                drawLine(
                    color,
                    Offset(x(0.10f), y(yy)),
                    Offset(x(0.10f + len), y(yy)),
                    w,
                    StrokeCap.Round,
                )
            }
            val center = Offset(x(0.74f), y(0.5f))
            val r = s * 0.17f
            drawCircle(color.copy(alpha = 0.26f), radius = r, center = center, style = Stroke(w))
            if (showRing) {
                val sweep = (progress.coerceIn(0f, 1f)) * 360f
                if (sweep > 1f) {
                    drawArc(
                        color = color,
                        startAngle = -90f,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = Offset(center.x - r, center.y - r),
                        size = Size(r * 2, r * 2),
                        style = Stroke(w, cap = StrokeCap.Round),
                    )
                }
            } else {
                drawCircle(color.copy(alpha = 0.75f), radius = s * 0.035f, center = center)
            }
        }

        DockKind.SETTINGS -> {
            // 三条滑杆 + 圆点
            val knobs = floatArrayOf(0.36f, 0.64f, 0.44f)
            for (i in 0 until 3) {
                val yy = 0.26f + i * 0.24f
                drawLine(color, Offset(x(0.14f), y(yy)), Offset(x(0.86f), y(yy)), w, StrokeCap.Round)
                drawCircle(color, radius = s * 0.065f, center = Offset(x(knobs[i]), y(yy)))
            }
        }
    }
}
