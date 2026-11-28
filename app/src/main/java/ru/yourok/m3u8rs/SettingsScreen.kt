package ru.yourok.m3u8rs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SettingsScreen(prefs: Prefs) {
    val scheme = MiuixTheme.colorScheme
    var concurrency by remember { mutableStateOf(prefs.concurrency.toString()) }
    var retries by remember { mutableStateOf(prefs.retries.toString()) }
    var ua by remember { mutableStateOf(prefs.userAgent) }
    var referer by remember { mutableStateOf(prefs.referer) }
    var cookie by remember { mutableStateOf(prefs.cookie) }
    var origin by remember { mutableStateOf(prefs.origin) }
    var proxy by remember { mutableStateOf(prefs.proxy) }
    var mp4 by remember { mutableStateOf(prefs.mergeToMp4) }
    var keepTs by remember { mutableStateOf(prefs.keepTs) }
    var animLevel by remember { mutableStateOf(Anim.level) }


    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = "设置",
                color = scheme.background,
            )
        },
        containerColor = scheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { pad ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth().padding(pad),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { SmallTitle("下载") }
            item {
                Card(insideMargin = PaddingValues(14.dp)) {
                    TextField(
                        value = concurrency,
                        onValueChange = {
                            concurrency = it.filter { c -> c.isDigit() }.take(2)
                            prefs.concurrency = concurrency.toIntOrNull() ?: 8
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = "并发线程数（1-32）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.height(10.dp))
                    TextField(
                        value = retries,
                        onValueChange = {
                            retries = it.filter { c -> c.isDigit() }.take(2)
                            prefs.retries = retries.toIntOrNull() ?: 3
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = "失败重试次数（0-10）",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("转封装为 MP4", style = MiuixTheme.textStyles.main)
                            Text(
                                "需要系统上有 ffmpeg，否则保持 TS",
                                style = MiuixTheme.textStyles.footnote2,
                                color = scheme.onBackgroundVariant,
                            )
                        }
                        Switch(checked = mp4, onCheckedChange = {
                            mp4 = it
                            prefs.mergeToMp4 = it
                        })
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("保留合并前的 TS", style = MiuixTheme.textStyles.main)
                        }
                        Switch(checked = keepTs, onCheckedChange = {
                            keepTs = it
                            prefs.keepTs = it
                        })
                    }
                }
            }

            item { SmallTitle("界面") }
            item {
                Card(insideMargin = PaddingValues(14.dp)) {
                    Text("界面动画", style = MiuixTheme.textStyles.main)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "关闭最省电；灵动是默认档（页面切换 + 曲线描线 + 列表错峰）",
                        style = MiuixTheme.textStyles.footnote2,
                        color = scheme.onBackgroundVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (v in 0..3) {
                            val on = animLevel == v
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (on) scheme.primary.copy(alpha = 0.16f)
                                        else scheme.surfaceVariant,
                                    )
                                    .clickable {
                                        animLevel = v
                                        prefs.animLevel = v
                                        Anim.apply(prefs)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    Anim.label(v),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = if (on) scheme.primary else scheme.onBackgroundVariant,
                                )
                            }
                        }
                    }
                }
            }

            item { SmallTitle("请求头（防盗链 / 需要登录的站点）") }
            item {
                Card(insideMargin = PaddingValues(14.dp)) {
                    TextField(
                        value = ua,
                        onValueChange = { ua = it; prefs.userAgent = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "User-Agent",
                        maxLines = 3,
                    )
                    Spacer(Modifier.height(10.dp))
                    TextField(
                        value = referer,
                        onValueChange = { referer = it; prefs.referer = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "Referer",
                        singleLine = true,
                    )
                    Spacer(Modifier.height(10.dp))
                    TextField(
                        value = origin,
                        onValueChange = { origin = it; prefs.origin = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "Origin",
                        singleLine = true,
                    )
                    Spacer(Modifier.height(10.dp))
                    TextField(
                        value = cookie,
                        onValueChange = { cookie = it; prefs.cookie = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "Cookie",
                        maxLines = 4,
                    )
                    Spacer(Modifier.height(10.dp))
                    TextField(
                        value = proxy,
                        onValueChange = { proxy = it; prefs.proxy = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = "代理 http://host:port",
                        singleLine = true,
                    )
                }
            }

            item { SmallTitle("关于") }
            item {
                Card(insideMargin = PaddingValues(14.dp)) {
                    Text("Rust 内核 " + Engine.version(), style = MiuixTheme.textStyles.main)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "M3U8Loader Rust 重写版 v1.5.0 · targetSdk 36 · Miuix 界面",
                        style = MiuixTheme.textStyles.footnote1,
                        color = scheme.onBackgroundVariant,
                    )
                }
            }
        }
    }
}
