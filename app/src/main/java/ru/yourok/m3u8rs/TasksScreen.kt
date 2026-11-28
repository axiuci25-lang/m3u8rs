@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package ru.yourok.m3u8rs

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/**
 * 任务页。
 *
 * 折叠态只放"一眼要看的"：标题、状态、进度、一行元信息；曲线/热力图/按钮都在展开区，
 * 历史任务没有采样数据时不再留一大块空白。操作按钮用 FlowRow 自动换行，
 * 1080px 屏也不会把"删除"挤出屏幕（1.5.1 的按钮溢出就是这里）。
 */
@Composable
fun TasksScreen(ctx: Context, onPlay: (TaskDto) -> Unit) {
    val scheme = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(ctx) }
    var tasks by remember { mutableStateOf<List<TaskDto>>(emptyList()) }
    var history by remember { mutableStateOf<Map<Long, List<Long>>>(emptyMap()) }
    var expanded by remember { mutableStateOf(-1L) }
    var segs by remember { mutableStateOf<SegmentsDto?>(null) }

    // 进行中排前面，历史按时间倒序（重启后从 tasks.json 恢复的也在里面）。
    val sorted = tasks.sortedWith(
        compareByDescending<TaskDto> { it.running }
            .thenByDescending { if (it.finishedAt > 0) it.finishedAt else it.startedAt },
    )

    fun toast(m: String) {
        if (m.isNotBlank()) Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(Unit) {
        while (true) {
            val list = withContext(Dispatchers.IO) { Engine.list() }
            tasks = list
            val nh = HashMap<Long, List<Long>>()
            for (t in list) {
                val old = history[t.id] ?: emptyList()
                nh[t.id] = if (t.running) (old + t.speedBps).takeLast(48) else old
            }
            history = nh
            val e = expanded
            segs = if (e > 0) withContext(Dispatchers.IO) { Engine.segments(e) } else null
            delay(700)
        }
    }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = "任务",
                color = scheme.background,
                actions = {
                    TextButton(
                        text = "清除已结束",
                        onClick = {
                            Engine.clearFinished()
                            expanded = -1L
                            toast("已清除已结束的任务")
                        },
                        minWidth = 0.dp,
                    )
                },
            )
        },
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(pad),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SmallTitle(
                    if (tasks.isEmpty()) {
                        "暂无任务"
                    } else {
                        tasks.count { it.running }.toString() + " 个进行中 · " +
                            tasks.count { !it.running }.toString() + " 条历史"
                    },
                )
            }
            if (tasks.isEmpty()) {
                item {
                    Card(insideMargin = PaddingValues(14.dp)) {
                        Text("还没有下载任务", style = MiuixTheme.textStyles.main)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "到「下载」页粘贴 m3u8 / m3u 链接，解析后点开始下载。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onBackgroundVariant,
                        )
                    }
                }
            }
            itemsIndexed(sorted, key = { _, t -> t.id }) { idx, t ->
                val open = expanded == t.id
                var showHeat by remember(t.id, open) { mutableStateOf(false) }
                var delArm by remember(t.id, open) { mutableStateOf(false) }
                val group = if (t.running) 1 else 0
                val prev = if (idx > 0) (if (sorted[idx - 1].running) 1 else 0) else -1

                Column(Modifier.fillMaxWidth()) {
                    if (group != prev) {
                        SmallTitle(
                            if (group == 1) "进行中 · " + sorted.count { it.running }
                            else "历史 · " + sorted.count { !it.running },
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    StaggerIn(idx) {
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable {
                                expanded = if (open) -1L else t.id
                            },
                            insideMargin = PaddingValues(14.dp),
                        ) {
                            // ---- 折叠态：标题 / 状态 / 进度 / 一行元信息 ----
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = t.title.ifBlank { "任务 " + t.id },
                                    style = MiuixTheme.textStyles.main,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = t.stateText,
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = if (t.running) scheme.primary else scheme.onBackgroundVariant,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            val prog = t.progress
                            LinearProgressIndicator(
                                progress = if (t.state == "done") 1f else (prog ?: 0f),
                                height = 5.dp,
                            )
                            Spacer(Modifier.height(7.dp))
                            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                val leftMeta = when {
                                    t.state == "done" && t.diskBytes > 0 ->
                                        "占用 " + Storage.formatBytes(t.diskBytes)
                                    t.state == "done" && t.filePath.isNotBlank() ->
                                        "文件已不在"
                                    else -> Storage.formatBytes(t.bytesDone) +
                                        (if (t.bytesTotal > 0) " / " + Storage.formatBytes(t.bytesTotal) else "")
                                }
                                Text(
                                    text = leftMeta,
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = scheme.onBackgroundVariant,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    text = if (t.segments > 0) t.segmentsDone.toString() + "/" + t.segments + " 片"
                                    else Storage.formatTime(if (t.finishedAt > 0) t.finishedAt else t.startedAt),
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = scheme.onBackgroundVariant,
                                    maxLines = 1,
                                )
                            }
                            if (t.running) {
                                Spacer(Modifier.height(4.dp))
                                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = Storage.formatBytes(RollingLong(t.speedBps)) + "/s",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = scheme.primary,
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        text = "剩余 " + Storage.formatEta(t.etaSecs),
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = scheme.onBackgroundVariant,
                                    )
                                }
                                if (t.segments > 0) {
                                    Spacer(Modifier.height(6.dp))
                                    SegmentStrip(total = t.segments, done = t.segmentsDone)
                                }
                            }
                            if (t.state == "error" && t.error.isNotBlank()) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = t.error,
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = scheme.primary,
                                )
                            }

                            // ---- 展开区 ----
                            if (open) {
                                Spacer(Modifier.height(10.dp))
                                HorizontalDivider()
                                Spacer(Modifier.height(10.dp))

                                val hist = history[t.id] ?: emptyList()
                                if (hist.size >= 2) {
                                    Text(
                                        "速度（峰值 " + Storage.formatBytes(hist.max()) + "/s · 最近 " + hist.size + " 次采样）",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = scheme.onBackgroundVariant,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    SpeedChart(samples = hist)
                                } else {
                                    Text(
                                        if (t.running) "速度采样中…" else "本次没有留存速度采样",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = scheme.onBackgroundVariant,
                                    )
                                }

                                if (t.segments > 0) {
                                    Spacer(Modifier.height(8.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "切片 " + t.segmentsDone + "/" + t.segments,
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = scheme.onBackgroundVariant,
                                        )
                                        Spacer(Modifier.weight(1f))
                                        TextButton(
                                            text = if (showHeat) "收起分布" else "查看分布",
                                            onClick = { showHeat = !showHeat },
                                            minWidth = 0.dp,
                                        )
                                    }
                                    if (showHeat) {
                                        Spacer(Modifier.height(6.dp))
                                        SegmentHeatmap(total = t.segments, done = t.segmentsDone)
                                    }
                                }

                                if (t.filePath.isNotBlank()) {
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        t.filePath,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = scheme.onBackgroundVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (t.state == "done") {
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            if (t.diskBytes > 0)
                                                "文件大小 " + Storage.formatBytes(t.diskBytes)
                                            else
                                                "文件已不在磁盘上（可能被清理或移走），需要就重新下载",
                                            style = MiuixTheme.textStyles.footnote2,
                                            color = scheme.primary,
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "开始 " + Storage.formatTime(t.startedAt) +
                                        (if (t.finishedAt > 0) " · 结束 " + Storage.formatTime(t.finishedAt) else ""),
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = scheme.onBackgroundVariant,
                                )
                                val sg = segs
                                if (sg != null && sg.taskId == t.id && sg.completed > 0) {
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "可播放 " + sg.completed + " 片 · 约 " + Storage.formatEta(sg.playableSeconds.toLong()),
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = scheme.primary,
                                    )
                                }

                                Spacer(Modifier.height(12.dp))
                                HorizontalDivider()
                                Spacer(Modifier.height(8.dp))
                                // FlowRow：一项一行都放得下，四项再换行，删除永远在屏内。
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    if (t.running) {
                                        TextButton(
                                            text = "停止",
                                            onClick = {
                                                Engine.stop(t.id)
                                                toast("已请求停止")
                                            },
                                            minWidth = 0.dp,
                                        )
                                    }
                                    // 文件已经不在了就别给“边下边看”：切片目录随任务收尾被删，
                                    // 点进去只会是一个 404 的本地播放列表。
                                    if (t.segments > 0 && (t.running || (t.state == "done" && t.diskBytes > 0))) {
                                        TextButton(
                                            text = "边下边看",
                                            onClick = { onPlay(t) },
                                            minWidth = 0.dp,
                                        )
                                    }
                                    if (t.state == "done" && t.filePath.isNotBlank()) {
                                        TextButton(
                                            text = "导出",
                                            onClick = {
                                                scope.launch {
                                                    val out = withContext(Dispatchers.IO) {
                                                        Storage.exportToDownloads(ctx, File(t.filePath))
                                                    }
                                                    toast(out?.let { "已导出到 " + it } ?: "导出失败")
                                                }
                                            },
                                            minWidth = 0.dp,
                                        )
                                    }
                                    // 文件被系统清理/自己删掉之后，唯一的出路是照原地址重下一遍。
                                    if (t.state == "done" && t.diskBytes == 0L && t.url.isNotBlank()) {
                                        TextButton(
                                            text = "重新下载",
                                            onClick = {
                                                scope.launch {
                                                    val id = withContext(Dispatchers.IO) {
                                                        Engine.start(
                                                            url = t.url,
                                                            title = t.title,
                                                            outDir = Storage.downloadDir(ctx),
                                                            fileName = "",
                                                            headers = prefs.headers(),
                                                            concurrency = prefs.concurrency,
                                                            retries = prefs.retries,
                                                            mergeToMp4 = prefs.mergeToMp4,
                                                            keepTs = prefs.keepTs,
                                                            subtitlesUrl = "",
                                                        )
                                                    }
                                                    if (id == 0L) {
                                                        toast("启动失败: " + Engine.lastError())
                                                    } else {
                                                        DownloadService.start(ctx)
                                                        toast("已重新开始下载")
                                                    }
                                                }
                                            },
                                            minWidth = 0.dp,
                                        )
                                    }
                                    if (t.state == "done" && t.diskBytes > 0 &&
                                        !t.filePath.endsWith(".mp4", ignoreCase = true)
                                    ) {
                                        TextButton(
                                            text = "转 MP4",
                                            onClick = {
                                                scope.launch {
                                                    val res = withContext(Dispatchers.IO) { Engine.remuxToMp4(t.id) }
                                                    toast(
                                                        when {
                                                            !res.ok -> res.error
                                                            res.warning.isNotBlank() ->
                                                                "已转为 MP4（" + res.warning + "）"
                                                            else -> "已转为 MP4：" + res.filePath.substringAfterLast('/')
                                                        },
                                                    )
                                                }
                                            },
                                            minWidth = 0.dp,
                                        )
                                    }
                                    TextButton(
                                        text = if (delArm) "确认删除" else "删除",
                                        onClick = {
                                            if (!delArm) {
                                                delArm = true
                                            } else {
                                                Engine.remove(t.id)
                                                if (expanded == t.id) expanded = -1L
                                                toast("已删除")
                                            }
                                        },
                                        minWidth = 0.dp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
