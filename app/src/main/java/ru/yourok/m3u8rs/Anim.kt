package ru.yourok.m3u8rs

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * 全局界面动画档位，设置页可改，默认「灵动」。
 * 0 关：所有过渡瞬时完成；1 轻微：只淡入淡出；2 灵动：淡入 + 位移 + 曲线描线 + 列表错峰；
 * 3 全部：再额外开数值滚动。
 */
object Anim {
    var level by mutableIntStateOf(2)
        private set

    fun apply(prefs: Prefs) {
        level = prefs.animLevel.coerceIn(0, 3)
    }

    val enabled: Boolean get() = level > 0
    val staggered: Boolean get() = level >= 2
    val drawIn: Boolean get() = level >= 2
    val rollNumbers: Boolean get() = level >= 3

    fun dur(base: Int): Int = when (level) {
        0 -> 0
        1 -> base * 2 / 3
        2 -> base
        else -> base * 3 / 2
    }

    fun slide(base: Int): Int = when (level) {
        0 -> 0
        1 -> base / 2
        2 -> base
        else -> base * 3 / 2
    }

    fun label(v: Int): String = when (v) {
        0 -> "关闭"
        1 -> "轻微"
        2 -> "灵动"
        else -> "全部"
    }
}
