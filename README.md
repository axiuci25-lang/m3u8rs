# m3u8rs —— M3U8Loader 的 Rust 重写版

> **上游项目**：[YouROK/M3U8Loader](https://github.com/YouROK/M3U8Loader) · 作者 **YouROK** · Google Play `ru.yourok.m3u8loader`
> 本项目以**原版 1.2.141** 的界面与功能为参照，把已经跑不动的那套实现整体重写：下载内核 Go → Rust，前端原生 View → Jetpack Compose + Miuix。
> 遵循上游 **GPLv3**（见 [LICENSE](LICENSE)），属非官方重写分支；仓库内不含上游源码，行为对照来自发布版 APK 的实测。

## 这是什么

原版 `ru.yourok.m3u8loader` 1.2.141 的下载内核是 gomobile 编出来的 `libgojni.so`（Go 1.8 时代的 HTTP/HLS 实现），在新系统上 TLS 握手与 m3u8 解析都已失效，装上也下不动。这个项目把内核用 **Rust**（`ureq` + `rustls` + 自写 HLS 解析）重写，前端用 **JetBrains Compose + Miuix 0.8.8** 重做，**compileSdk / targetSdk 36、minSdk 26**，包名 `ru.yourok.m3u8rs`（与原版并存）。

一句话：同样的活（把 m3u8 分片下下来、合成一个能播的文件），换了一套能在 Android 14/15/16 上正常工作的底座，外加原版没有的播放页、速度曲线和边下边看。

## 与原版（1.2.141）的主要差异

| 维度 | 原版 1.2.141 | 本版 1.5.6 |
| --- | --- | --- |
| 下载内核 | Go（gomobile 生成 `libgojni.so`，Go 1.8） | Rust（`libm3u8rs.so`），无 Go 运行时、无 cgo |
| 前端 | Java + 原生 View + 旧 support 库 | Kotlin + Jetpack Compose + Miuix 0.8.8 |
| targetSdk | 25 时代（Android 7） | **36**（Android 16），minSdk 26 |
| 播放 | 交给外部播放器 / 系统组件 | 内置 Media3 ExoPlayer 播放页：**边下边看**（本地 HLS 服务）+ 播最终文件 + 错误码与重试 |
| HLS 覆盖 | TS 分片、AES-128 | TS / **fMP4-CMAF（EXT-X-MAP，含 BYTERANGE）**、AES-128、主列表变体、i-frame 列表、低延迟 |
| 成品文件 | 拼成 `.ts` 或转 mp4（依赖外部 ffmpeg） | 按序合成 `.ts`；fMP4 流合成后**自动重封装为普通 mp4**（moov 在前、时长正确、可拖动）；内置自编 ffmpeg（只开必要解封装/封装/BSF，2.1MB） |
| 并发/重试 | 固定档位 | 1–32 线程、0–10 次重试，UA / Referer / Cookie / 代理可配 |
| 断点续传 | 有 | 有：Range 续传，服务端忽略 Range 时自动整段重下 |
| 任务状态 | 内存态 | `tasks.json` 持久化（`filesDir`），重启恢复历史 + 真实磁盘占用 / 「文件已不在」识别 / 重新下载 |
| 界面 | 列表 + 对话框 | 三页（下载 / 任务 / 设置）+ 速度曲线、切片热力图、速度采样、进度动画 |
| 体积 | APK 约 11MB | **4.0MB**（R8 + 无用资源裁剪后） |

## 功能

- **下载**：m3u8/m3u 链接（含主列表自动选变体）、多线程分片、失败重试、断点续传、AES-128 解密、字幕轨道下载、自定义请求头/代理
- **合成**：切片按序合并为单文件；`merge_to_mp4` 时用内置 ffmpeg 流复制成 mp4（`aac_adtstoasc` → 无 bsf → 仅视频，三次降级）；fMP4 流额外做一次容器重封装
- **播放**：边下边看（本地 HTTP 服务把已完成的切片组织成 HLS，ExoPlayer 直接放）、完成后播本地文件、错误码明示 + 「转 MP4 后重播」
- **任务页**：进行中/历史分组、速度曲线、切片热力图、真实占用、停止/导出/转 MP4/删除/重新下载
- **导出**：走 MediaStore 复制到 `Download/M3U8Loader/`，同名自动改名 `name (2).ext`（不覆盖、不顶掉旧文件）
- **后台**：前台服务保活，退出界面继续下；`VIEW`/`SEND` 过滤器接分享链接

## 产物

- APK（同一份代码，两种构建，都是 debug 签名可直接安装）：
  - `/sdcard/Download/DSH-Go/M3U8Loader-Rust-1.5.7-精简.apk` —— release + R8（推荐，约 4.0MB）
  - debug 包按需再出（体积 15MB，只在要看崩溃栈时打）
- 版本：versionCode 14 / versionName 1.5.7；包名 `ru.yourok.m3u8rs`（与原版并存，不覆盖原 app）
- 架构：arm64-v8a；`.so` 各 LOAD 段按 16KB 页对齐（Android 15+ 要求）

## 1.5.7 变更（播放器补齐常用功能）

1. **可拖动进度条**。自绘轨（底轨 + 已缓冲 + 已播放 + 圆点），支持点按跳转和拖拽预览；边下边看时缓冲段跟着切片下载变长，一眼能看出"能拖到哪"。
2. **倍速 0.5x–3x**（0.5 / 0.75 / 1 / 1.25 / 1.5 / 1.75 / 2 / 2.5 / 3），档位一行平铺，选择记进 `Prefs.playerSpeed`，下次进播放页沿用。
3. **全屏 + 横屏**。点「全屏」直接 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE` + 隐藏状态栏/导航栏（`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`，边缘上滑可临时叫出），画面铺满；返回键先退全屏而不是直接退出播放页。控制条浮在画面上，播放中 3.5 秒无操作自动淡出，暂停/出错时常显。
4. **手势**：单击显隐控制条、**双击播放/暂停**、左右滑拖动进度（松手才 seek，拖动时浮层显示目标时间）、**左半屏上下滑调亮度**、**右半屏上下滑调音量**（直接改 `STREAM_MUSIC`），浮层显示百分比。退出播放页会把亮度恢复成系统自动。
5. **画面缩放三档**：适应（FIT）/ 裁剪（ZOOM，去黑边）/ 拉伸（FILL），按钮循环切换。
6. **画中画**：`supportsPictureInPicture` + `resizeableActivity`，点「画中画」进 PiP（16:9），可以边刷别的边看。
7. **外挂字幕**：本地文件同目录存在同名 `.srt` 时自动挂上（`SubtitleConfiguration`，SubRip），下载时内核写出的字幕文件正好同名。
8. 顺手：`-1m / +1m` 快进档、全屏时顶部显示标题、按钮全部改成自绘胶囊（不再被 miuix `TextButton` 的最小内边距挤成两行）。
## 1.5.6 变更（fMP4 字节区间全链路修正 + 成品统一重封装）

1. **字节区间语义修正（这次「转 MP4 失败 / 播放失败」的真凶）**。HTTP `Range: bytes=a-b` 的结束位置是**含**的，而解析器把 `EXT-X-BYTERANGE:1508000@719` 存成半开区间 `(719, 1508719)` 直接当 inclusive 发出去 —— 每片多拿 1 个字节，合并后每个 `moof`/`mdat` 盒子的偏移都被推歪，ffmpeg 读进去 0 个包，只报 `Invalid data found when processing input`，ExoPlayer 同样判容器不支持。现在统一按 inclusive 存（`(start, start + len - 1)`），`api.rs` 的 `totalBytes`、`http.rs` 的断点续传判定同步改成 `b - a + 1`。用 Apple bipbop fMP4 三片实测：修前合并文件 `moof` 落在 724（应 723），ffmpeg 读出 0 个包；修后 `Duration 00:00:18.00`、`moov` 在偏移 32、单 `mdat`，可正常拖动。
2. **分片去重键带上字节区间**。`run_task` 原来按 URI 去重（`seen: HashMap<String, ()>`），BYTERANGE 流的 N 个分片共用同一个 `main.mp4`，结果**只下了第一片**（日志 `1/1 segs`）。改成 `uri|start-end` 后正常 `3/3`。
3. **`EXT-X-MAP` 的 `BYTERANGE` 也解析并带 Range 请求**。Apple 风格 init 段是同一文件头部的 719 字节（`BYTERANGE="719@0"`），原来不带 range，会把整个 `main.mp4`（几百 MB）拉下来。
4. **fMP4 成品统一重封装成普通 mp4**：合并出的是 `moof/mdat` 序列（`Duration: N/A`、不能拖进度，部分播放器直接判不支持）。现在先合并到工作目录，再用内置 ffmpeg `-c copy -movflags +faststart` 重封一次，得到 `moov` 在前、时长正确、可拖动的普通 mp4；重封装失败则把合并结果原样搬出去（不丢文件），TS 流的老逻辑不变。
5. 实测两条链路（本机 aarch64 bionic 直接跑交叉编译产物）：fMP4 三片 → 4.32MB、`Duration 18.00s`、视频 960x540 60fps；TS 三片 → `ts7.mp4` 双轨（h264 320x184 + aac 44100 stereo）、`Duration 30.00s`。
## 1.5.5 变更（下载完成但文件变成 0 字节的真凶）

1. **fMP4 流「下载完成 → 文件不见了」修好了**。1.5.3 起 fMP4 流的合并产物直接叫 `<stem>.mp4`（先当作品输出，再由 `merge_to_mp4` 转一次）。可行路径里 `mp4 = out_dir.join(format!("{stem}.mp4"))` 与合并产物**是同一个路径**：ffmpeg 打开输出时先 truncate，源文件当场变 0 字节，读不到数据 → 转封装失败 → 任务却仍是「已完成」，界面按 `disk_bytes == 0` 显示「文件已不在」。修复三处：`engine::remux` 开头 `if ts == mp4 { return Ok(true) }`；`run_task` 只在合并产物确实是 mpegts 时（`ext == "ts"`）才转封装；fMP4 流合并完就是成品 mp4。
2. **新增「重新下载」按钮**。已完成但文件确实不在了（`diskBytes == 0` 且 `url` 非空）时，任务卡展开区出现「重新下载」，用原地址、原标题、当前设置重新起一个任务；「边下边看」在同一条件下隐藏（切片目录随任务收尾已删，点进去只是 404 的本地列表）。
3. **「转 MP4」只在真有东西可转时出现**：条件改成 `state == "done" && diskBytes > 0 && !filePath.endsWith(".mp4")`。fMP4 流的成品本来就是 mp4，不再显示这个按钮。
4. **启动清理改成扫两个位置**：引擎把切片放 `out_dir/.m3u8rs`（外部私有目录），历史文件在 `filesDir`，1.5.4 只扫了后者。现在把 store 父目录和每个任务 `filePath` 的父目录都加进候选，逐个清理非运行中的 `task_N`。
## 1.5.4 变更（导出覆盖丢文件 + 占用可见 + 残留清理）

1. **导出的同名文件不再被顶掉**。真机取证：用户导出的两份 `a0b844-h.m3u8.ts`（各 358MB）都变成了 `Download/M3U8Loader/.trashed-*` —— Android 回收站。原因是 `Storage.exportToDownloads` 直接按同名 `insert` 一条 MediaStore 记录，**MediaStore 遇到同名记录会把旧文件标成已回收**，文件管理器里就“凭空消失”。现在插入前先按 `RELATIVE_PATH + DISPLAY_NAME` 查重（API 30+ 额外过滤 `IS_TRASHED=0`），占用就自动改名 `name (2).ext`；复制失败时删掉 pending 记录，不会在下载目录留看不见的半截文件。
2. **任务卡显示真实占用**。`TaskStatus` 新增 `disk_bytes`（`serde(default)`，历史 JSON 兼容）：每次快照对 `filePath` 做一次 stat，已完成的卡片折叠态直接写「占用 358 MB」，展开态写「文件大小 …」；文件确实不在了就写「文件已不在磁盘上（可能被清理或移走），需要就重新下载」，一眼区分“没下完”和“文件被删”。
3. **启动自动清理残留切片**。`Manager::load()` 之后扫 `files/.m3u8rs/task_N`，除正在跑的任务外一律 `remove_dir_all` —— 之前停止/失败/异常退出的任务会把几百 MB 的半个分片目录永远留在私有目录里，应用信息里的占用就是这么涨上去的。
4. **fMP4 取证结论**（顺带记档）：用户那条流合并出来的文件头是 `00 00 00 18 73 74 79 70`（`styp`），每 8MB 有 6 组 `styp/sidx/moof/mdat` —— 确认是 CMAF 分片，不是 TS。1.5.2 拼出来的 `.ts` 没有 `moov`，离线无法修复，只能重下。
## 1.5.3 变更（fMP4 流的转封装与播放）

1. **fMP4 / CMAF 流（带 `#EXT-X-MAP`）现在能转也能播**。之前解析出了 `EXT-X-MAP` 但没人用它：下载完只把 `.m4s` 切片原样首尾拼接，拼出来的东西既没有 `ftyp` 也没有 `moov`，ffmpeg 只会报 `Invalid data found when processing input`，ExoPlayer 也只能报播放出错（用户实测就是这个）。现在合并前先抓一次初始化段并复制到最前面，成品直接就是 `.mp4` 的分片容器；配套给内置 ffmpeg 打开 `--enable-demuxer=mov`（原来只留了 mpegts/aac 解封装，根本读不了 mp4 家族）。
2. **remux 会自己看容器再决定怎么转**：靠头 12 字节判断是 TS（`0x47`）还是 ISO BMFF 盒子（`ftyp/styp/moof/moov/sidx`）。TS 走 `aac_adtstoasc` → 无 bsf → 强制 `-f mpegts` → `-an` 四次尝试；fMP4 直接流复制，不碰 bsf。全失败时报错带上**源文件大小 + 头 12 字节 hex + 容器判定**，再也不用猜。
3. **±10s 不再竖排**：miuix 的 `TextButton` 会按内部 padding 把「-10s」折成两行（上一版给了 56dp 也没用）。改成自绘 62×40dp 胶囊 + `maxLines = 1, softWrap = false` 的 `Text`，宽度锁死。
4. 已下载过、但合并出的是「裸 fMP4 分段」的老任务没法就地修复（初始化段当时没存），需要重新下载一次。

## 1.5.2 变更（转 MP4 失败 + 播放失败 + 按钮溢出）

1. **转 MP4 失败根因修好了：内置 ffmpeg 缺 AAC 解码/解析。** 用真机同款 aarch64 bionic 直接跑 APK 里那份 `libffmpeg.so` 复现：探测 TS 只报 `Audio: aac, 0 channels`、`unspecified sample rate`，`-c copy -bsf:a aac_adtstoasc` 直接 `exit=234` + `[mp4] sample rate not set`；`-an` 却能成功 —— 说明音轨参数填不出来，mp4 头写不进去。`build-ffmpeg.sh` 补上 `--enable-decoder=aac`、`--enable-demuxer=aac`、`--enable-bsf=aac_adtstoasc,extract_extradata`，重编后同一份 TS 探测为 `44100 Hz, stereo`，remux `exit=0` 出 380KB 双 trak mp4（`moov` 在前，faststart 生效）。体积 1.60MB → 1.99MB。
2. **remux 不再"失败两个字"了事**：Rust 侧新增 `ffmpeg_run()`（`-probesize/-analyzeduration 50M`、`-max_muxing_queue_size 4096`、产物必须非空），三次尝试——带 `aac_adtstoasc` → 不带 bsf → `-an` 只留视频；全部失败时把 ffmpeg 最后一行 stderr 原样回传，界面 toast 直接显示（如 `转 MP4 失败：Could not write header…`）。只留视频时带 `warning` 字段，toast 写「已转为 MP4（音轨无法封装，已只保留视频）」。`RemuxDto(ok, filePath, error, warning)`。
3. **播放失败（ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED）**：`playLocalFile` 不再只丢一个 `file://` 让 ExoPlayer 猜容器，按扩展名显式给 MIME（`.ts` → `MimeTypes.VIDEO_MP2T`，`.mp4` → `VIDEO_MP4`，`.mkv`/`.webm` 同理），并用 `DefaultMediaSourceFactory(ctx, DefaultExtractorsFactory())` 建 ProgressiveMediaSource；`PARSING_CONTAINER_UNSUPPORTED` 且当前是 `.ts` 时错误卡多一个「转 MP4 后重播」（调内核 remux 成功后原地重播，不用回任务页）。「重试」也改成智能的：本地文件就用本地文件重试，边下边看才重启流。
4. **删除按钮终于看得见了**：展开区按钮行从 `Row` 改 `FlowRow`（间距 6dp，自动换行），删除不再被挤出屏；顺手给删除加了两段确认（先变「确认删除」再删）。「+10s / -10s」固定 56dp 宽，不再竖排；视频区加 `heightIn(max = 屏高 × 42%)`。
5. **任务页密度**：折叠态只留 标题 / 状态 / 进度条 / 一行元信息（字节数 · 切片数或时间），运行中才多一条切片条和速度/剩余；速度曲线挪到展开区，没采样就一行文案；切片分布默认收起，点「查看分布」才展开；列表 `contentPadding top = 10.dp`、卡片间距 8dp，进度条不再贴顶被裁。

## 1.5.1 变更

1. **历史任务**：任务表从纯内存改成持久化。`nativeInit` 时把 `cache_dir/tasks.json` 绑给 `Manager`（`set_store` → 立刻 `load()` 回放上次的记录），开任务/停止/删除/清除已结束都立刻落盘，运行中由监控线程每 1.5s 节流存一次进度；写文件走「先写 .tmp 再 rename」，进程被杀不会留半截 JSON。重启后运行态任务统一判成「已停止 · 应用重启，任务已中断」，文件路径、字节数、切片数原样带回 —— 历史条目照样能播放、导出、删除。
2. **任务页分组**：按「进行中 / 历史」两段显示，顶部一行是 `N 个进行中 · M 条历史`，历史按结束时间倒序，卡片展开多一行「开始 HH:mm · 结束 HH:mm」。
3. **转 MP4 按钮**：老版本因为 ffmpeg 还没内置，合并后可能只留下 `.ts`。现在已完成任务只要输出不是 mp4，卡片展开就多一个「转 MP4」：Rust 侧 `Manager::remux_to_mp4` 跑 ffmpeg copy 封装（先带 `-bsf:a aac_adtstoasc`，纯视频流无音轨时退回不带 bsf 重试，统一加 `-movflags +faststart`），成功后删掉原 ts、把任务 filePath 指到 mp4 并落盘。全程不重新编码，341MB 也就几秒。
4. **R8 精简体积**：release 打开 `isMinifyEnabled` + `isShrinkResources` + `proguard-rules.pro`（唯一硬性 keep 是 JNI 按名字找的 `NativeBridge` 与所有 native 方法），顺手删掉全项目零引用的 `compose.material3`。dex 从 35.5MB → 3.4MB，APK 17.4MB → **3.9MB**。

## 1.5.0 变更

1. **内置 ffmpeg**：新增 `scripts/build-ffmpeg.sh`，用系统 aarch64 clang + NDK sysroot 交叉编一个最小 ffmpeg 7.1（只留 mpegts 解封装 → mp4 封装 + h264/aac 解析 + aac_adtstoasc），产物 `libffmpeg.so` 1.5MB 打进 APK。`jniLibs.useLegacyPackaging = true` 让它被解包到 `nativeLibraryDir`（Android 10+ 只有这里可执行），`Engine.init()` 启动时把路径通过 `nativeSetFfmpegPath` 注入 Rust 侧。remux 不再依赖系统 ffmpeg。
   - 坑一：NDK 自带的预编译 clang 是 x86_64 的宿主二进制，在 arm64 手机上 `Exec format error`，必须用系统 clang。
   - 坑二：静态链接的 bionic 可执行文件 TLS 段对齐只有 8，真机 linker 直接拒（`TLS segment is underaligned … needs at least 64`），所以改成动态 PIE（interpreter=`/system/bin/linker64`）。
   - 坑三：`-lgcc` 在 NDK 里叫 `libclang_rt.builtins-aarch64-android.a`，软链成 `libgcc.a` 才能过链接。
2. **播放器失败修复**：合并阶段（`merging`）也当作可切档状态，内核在 remux 之前就把 TS 路径写回任务（`task.set_file(&ts_path)`），播放器轮询到就切到本地文件，不再卡在流服务上；`onPlayerError` 加 800ms×n 退避重连（最多 8 次），`STATE_READY` 到达即清错误提示。
3. **dock 图标**：miuix 只自带 5 个图标，`DockBar.kt` 用 Canvas 手绘三个描边图标（下载箭头+托盘、任务列表+进度环、三条滑杆），**任务图标右侧那个环就是下载进度**，运行中还有 `任务 N` 计数。没引任何图标依赖。
4. **界面动画（四档）**：设置 → 界面 → 界面动画，关闭 / 轻微 / 灵动（默认）/ 全部。页面切换是 `AnimatedContent` 的淡入 + 18dp 横移；任务列表每项错峰 25ms 淡入上移；速度曲线出现时从左往右描一遍；「全部」档再额外给速度数字做滚动插值。
5. 任务卡速度数字与 dock 进度环共用同一套 `Anim.dur()` 时长，档位一改全局生效。

## 1.4.1 变更（全是 1.4.0 实测踩到的坑）

1. **「启动失败: empty url」修好了**。根因在 Rust 侧解析：media playlist（不是 master）被建模成一个 `uri` 为空的变体，前端拿空串去起任务。现在 media playlist 的变体 `uri` 直接指向 playlist 自身（`playlist.rs`），前端再加一层 `v.uri.ifBlank { result.url }` 兜底。
2. **大黑边**：miuix 默认深色主题里 `surface = 纯黑`、`background = #242424`，顶栏和底部导航栏吃的是 `surface`，于是屏幕上下各挂一条纯黑带（真机截图逐行取色验证：y=120..430 与 y=2200..2412 全黑）。新增 `Theme.kt` 的 `AppTheme` 把 surface / background / surfaceContainer 统一成同一族灰阶（#161618 / #1B1B1E / #1E1E22 / #26262B），顶栏显式 `color = scheme.background`。
3. **顶栏改成 miuix 大标题**：`SmallTopAppBar` → `TopAppBar(largeTitle = …)` + `MiuixScrollBehavior` + `LazyColumn.nestedScroll(...)`，页面名字大号显示、上滑收起，和 miuix 原生 App 一致。
4. **播放页不再是大黑底 + FIT**：视频区改成 `fillMaxWidth().aspectRatio(真实视频比例)` 圆角 20dp 的盒子，比例从 `Player.Listener.onVideoSizeChanged`（width × pixelWidthHeightRatio / height，0.2–5 之外忽略）动态拿，默认 16:9；`RESIZE_MODE_FIT` → `RESIZE_MODE_ZOOM`。整页可滚动，下面是状态卡 / 切片进度卡 / 地址卡，播放失败给 `errorCodeName + message` 和「重试」。
5. **图表看得见了**：任务卡**折叠状态**就带一条 `SegmentStrip`（单行切片条，一片一格铺满宽度）与运行中的 `MiniSparkline`（34dp 迷你速度线）；展开后才是完整 `SpeedChart`（峰值/均值/采样点数标注 + 虚线网格 + 平滑曲线 + 渐变面积 + 末端光圈）和 `SegmentHeatmap`（按卡片宽度自适应格子大小的方块阵 + 图例）。
6. 播放页时间轴改用 `fmtMs` 正确格式化，加了 -10s / +10s。

## 1.4.0 变更

1. **界面重构为 Miuix**：底部 `NavigationBar`（下载 / 任务 / 设置 三页）、`Card` 分组、`SmallTitle` 分节、`TextField`/`Switch`/`LinearProgressIndicator` 全部走 Miuix 组件与 `MiuixTheme` 配色（跟随系统深浅色）。
2. **边下边看**：任务卡展开后点「边下边看」，Kotlin 侧起 `LocalStreamServer`（127.0.0.1 随机端口，仅本机可达），把**已经下完的连续切片**拼成 EVENT 型 HLS playlist 喂给 ExoPlayer（media3 1.11.1 + media3-exoplayer-hls）。下载推进时 playlist 自动变长，播完已缓存部分会自动等待缓冲。任务下载完成后自动无缝切换到最终合并文件（保留播放位置）。
3. **图表**：`Charts.kt` 自绘 Canvas —— 见 1.4.1 第 5 条。
4. **任务页独立**：任务列表与下载页分离，卡片可展开看速度曲线、切片热力图、文件路径、可播放时长，按钮行：停止 / 边下边看 / 导出 / 删除。

## 结构

```
m3u8rs/
  core/                Rust 引擎（无 Android 依赖，可单独跑 CLI）
    src/playlist.rs    m3u8/m3u 解析：master/media、EXTINF、BYTERANGE、KEY、MAP、DISCONTINUITY
    src/http.rs        ureq 客户端：UA/Referer/Cookie/代理、Range 断点续传、重试退避
    src/crypto.rs      AES-128-CBC（PKCS5），HLS 序列号 IV 推导
    src/engine.rs      任务线程 + 切片状态登记（segments_json 供边下边看）
    src/manager.rs     多任务管理器（id/状态/停止/删除）
    src/api.rs         parse_json 返回变体列表
    src/jni.rs         JNI 边界（nativeParse/nativeStart/nativeList/nativeSegments…）
    src/bin/m3u8rs.rs  CLI：parse / get
  app/                 Android 前端（Kotlin + Compose + Miuix 0.8.8）
    App.kt             三页导航 + 全屏播放覆盖层
    HomeScreen.kt      链接输入、解析、变体选择
    TasksScreen.kt     任务卡片、速度曲线、切片热力图、操作按钮
    PlayerScreen.kt    ExoPlayer 边下边看 / 播最终文件
    LocalStreamServer.kt 本地 HLS 服务（playlist + Range 分片）
    Charts.kt          SpeedChart / SegmentHeatmap（Canvas）
    SettingsScreen.kt  并发/重试/请求头/代理/MP4
    DownloadService.kt 前台服务，退出界面后下载继续
    NativeBridge.kt    JNI 声明 / Models.kt 数据契约 / Engine.kt 门面
  scripts/build-rust.sh 交叉编译到 arm64-v8a
  scripts/cc-aarch64.sh 本机 clang 链接包装（见下）
```

## 功能对照（原版 → 本版）

| 原版 | 本版 |
| --- | --- |
| 主/媒体列表解析（Go） | Rust playlist.rs，支持 master 变体、i-frame、低延迟 |
| 多线程分片下载 | 并发线程池 1–32（可配），失败重试 0–10 |
| AES-128 解密 | crypto.rs，支持 KEY 的 IV 与隐式序号 IV |
| 断点续传 | http.rs 以 Range 续传，服务端不支持时自动整段重下 |
| 分片合并为单文件 | 按序拼接为 `.ts`，可选 ffmpeg remux 为 mp4 |
| 字幕下载 | 支持 m3u8 内的 SUBTITLES 轨道（写 .srt） |
| 前台服务保活 | DownloadService + 通知栏进度 |
| 分享/打开链接 | VIEW/SEND 过滤器，解析后自动填入 |
| —— | **边下边看（本地 HLS + ExoPlayer）** |
| —— | **速度曲线 / 切片热力图** |

## 构建

前置：Android SDK（compileSdk 36 / build-tools 36.0.0）、NDK r27+、Rust（`rustup target add aarch64-linux-android`）、Gradle 8.14。

```bash
# 1. Rust 内核 → app/src/main/jniLibs/arm64-v8a/libm3u8rs.so
./scripts/build-rust.sh

# 2. APK（Release 走 R8，约 4.0MB）
gradle :app:assembleRelease --no-daemon --max-workers=1
#    产物 app/build/outputs/apk/release/app-release-unsigned.apk

# 3.（可选）重新编译内置 ffmpeg，只要探针/解封装/封装/BSF
./scripts/build-ffmpeg.sh
```

`scripts/build-rust.sh` 会把 `CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER` 指向 `scripts/cc-aarch64.sh`，cc 脚本按 `$ANDROID_NDK_HOME` 找 sysroot；`scripts/cc-x86_64.sh` 是同一套逻辑的 x86_64 版本（给模拟器用）。

本机（aarch64 Ubuntu proot）的特殊处理：

- NDK 的 `prebuilt/linux-x86_64/bin/clang` 是 x86_64 程序，在 ARM 上无法执行 → `scripts/cc-aarch64.sh` 用**系统 clang 18 + `--target=aarch64-linux-android26` + NDK sysroot + ld.lld** 链接；另建 `/root/android-sdk/stub/libunwind.a` 空桩（`panic=abort` 不需要真 unwind）。PATH 里不要放 NDK 的 `bin`（会抢走 ld）。
- build-tools 36.0.0 的 `aapt2` 也是 x86_64 ELF → qemu-user-static + `/root/android-tools/aapt2` 包装脚本 + `android.aapt2FromMavenOverride`（工程已配好，别删）。

## 已知限制

- 只打了 arm64-v8a，x86_64 模拟器跑不了（改 `abiFilters` 可补）
- MP4 转封装依赖设备上有 ffmpeg，没有就保留 `.ts`（绝大多数播放器都能播）
- SESSION-KEY（master 层）未实现；子列表自带 EXT-X-KEY 的常规 AES-128 流已覆盖
- 边下边看只能播**从头连续完成**的切片，跳着下的部分不会出现在 playlist 里
- 中文长文件名做了 ASCII 安全化，避免部分文件系统/播放器乱码
