package ru.yourok.m3u8rs

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 下载页：粘贴链接 → 解析 → 选清晰度 → 入队。 */
@Composable
fun HomeScreen(
    ctx: Context,
    prefs: Prefs,
    incomingUrl: String,
    onConsumeIncoming: () -> Unit,
    onStarted: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var parsing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ParseResultDto?>(null) }

    fun toast(m: String) {
        if (m.isNotBlank()) Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()
    }

    val doParse: (String) -> Unit = { raw ->
        val u = raw.trim()
        if (u.isEmpty()) {
            toast("先粘贴 m3u8 链接")
        } else {
            scope.launch {
                parsing = true
                val r = withContext(Dispatchers.IO) { Engine.parse(u, prefs.headers()) }
                parsing = false
                result = r
                if (!r.ok) toast(r.error.ifBlank { "解析失败" })
            }
        }
    }

    val startDownload: (VariantDto) -> Unit = { v ->
        scope.launch {
            busy = true
            val outDir = Storage.downloadDir(ctx)
            val title = v.title.ifBlank {
                url.substringAfterLast('/').substringBefore('?').ifBlank { "video" }
            }
            val target = v.uri.ifBlank { result?.url ?: url }
            val id = withContext(Dispatchers.IO) {
                Engine.start(
                    url = target,
                    title = title,
                    outDir = outDir,
                    fileName = "",
                    headers = prefs.headers(),
                    concurrency = prefs.concurrency,
                    retries = prefs.retries,
                    mergeToMp4 = prefs.mergeToMp4,
                    keepTs = prefs.keepTs,
                    subtitlesUrl = "",
                )
            }
            busy = false
            if (id == 0L) {
                toast("启动失败: " + Engine.lastError())
            } else {
                DownloadService.start(ctx)
                result = null
                toast("已加入下载队列")
                onStarted()
            }
        }
    }

    LaunchedEffect(incomingUrl) {
        if (incomingUrl.isNotBlank()) {
            url = incomingUrl
            onConsumeIncoming()
            doParse(incomingUrl)
        }
    }


    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = "M3U8 下载器",
                color = scheme.background,
            )
        },
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(pad),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { SmallTitle("链接") }
            item {
                Card(insideMargin = PaddingValues(14.dp)) {
                    TextField(
                        value = url,
                        onValueChange = { url = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "m3u8 / m3u 链接",
                        maxLines = 3,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            text = "粘贴",
                            onClick = {
                                val cb = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val t = cb.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                                if (!t.isNullOrBlank()) {
                                    url = t.trim()
                                } else {
                                    toast("剪贴板是空的")
                                }
                            },
                            minWidth = 0.dp,
                        )
                        TextButton(
                            text = "清空",
                            onClick = {
                                url = ""
                                result = null
                            },
                            minWidth = 0.dp,
                        )
                        Spacer(Modifier.weight(1f))
                        if (parsing) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), size = 22.dp)
                            Spacer(Modifier.size(8.dp))
                        }
                        TextButton(
                            text = if (parsing) "解析中" else "解析",
                            onClick = { doParse(url) },
                            enabled = !parsing,
                            minWidth = 0.dp,
                        )
                    }
                }
            }

            val r = result
            if (r != null && !r.ok) {
                item {
                    SmallTitle("解析失败")
                }
                item {
                    Card(insideMargin = PaddingValues(14.dp)) {
                        Text(
                            text = r.error.ifBlank { "未知错误" },
                            style = MiuixTheme.textStyles.main,
                            color = scheme.primary,
                        )
                    }
                }
            }

            if (r != null && r.ok) {
                item {
                    SmallTitle(if (r.isMaster) "选择清晰度（" + r.variants.size + "）" else "准备下载")
                }
                items(r.variants, key = { it.uri }) { v ->
                    Card(insideMargin = PaddingValues(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = v.label,
                                    style = MiuixTheme.textStyles.main,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    text = v.detail + if (v.totalBytes > 0) " · " + Storage.formatBytes(v.totalBytes) else "",
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = scheme.onBackgroundVariant,
                                )
                            }
                            Spacer(Modifier.size(8.dp))
                            TextButton(
                                text = "下载",
                                onClick = { if (!busy) startDownload(v) },
                                minWidth = 0.dp,
                            )
                        }
                    }
                }
            }

            item { SmallTitle("当前下载设置") }
            item {
                Card(insideMargin = PaddingValues(14.dp)) {
                    Text(
                        "并发 " + prefs.concurrency + " 线程 · 重试 " + prefs.retries + " 次",
                        style = MiuixTheme.textStyles.main,
                    )
                    Spacer(Modifier.height(6.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "输出 " + (if (prefs.mergeToMp4) "MP4" else "TS") + 
                            (if (prefs.keepTs && prefs.mergeToMp4) "（保留 TS）" else ""),
                        style = MiuixTheme.textStyles.footnote1,
                        color = scheme.onBackgroundVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        Storage.downloadDir(ctx).absolutePath,
                        style = MiuixTheme.textStyles.footnote2,
                        color = scheme.onBackgroundVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "请求头、并发等可在「设置」页调整",
                        style = MiuixTheme.textStyles.footnote2,
                        color = scheme.onBackgroundVariant,
                    )
                }
            }
        }
    }
}
