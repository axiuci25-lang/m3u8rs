# Rust <-> Kotlin JNI 契约（冻结，禁止单方修改）

包名: ru.yourok.m3u8rs   (Kotlin package, 与 Rust JNI 符号前缀一致)
Rust cdylib: libm3u8rs.so  (crate: m3u8-loader-core, 输出 jni 特性)

## Kotlin 侧声明（必须逐字一致）

```kotlin
package ru.yourok.m3u8rs

object NativeBridge {
    init { System.loadLibrary("m3u8rs") }

    /** 进程內初始化：cacheDir 用于断点临时文件与日志 */
    external fun init(cacheDir: String)

    /** 解析 m3u8（跟随 master/media），返回 ParseResult JSON */
    external fun parse(url: String, headersJson: String): String

    /** 创建并启动下载任务，返回 taskId(>0)，失败返回 <=0 */
    external fun start(configJson: String): Long

    /** 查询任务状态，返回 TaskStatus JSON */
    external fun status(taskId: Long): String

    /** 停止任务（保留已下载分片，可续传） */
    external fun stop(taskId: Long)

    /** 删除任务并清理临时文件 */
    external fun remove(taskId: Long)

    /** 版本串，如 "m3u8rs 1.0.0" */
    external fun version(): String
}
```

## headersJson（RequestHeaders）

```json
{"userAgent":"Mozilla/5.0 ...","referer":"https://site/","cookie":"a=1; b=2",
 "origin":"","proxy":"http://127.0.0.1:7890","concurrency":8,
 "retries":3,"timeoutSecs":20,"insecureTls":false}
```
所有字段可省略；省略时用 Rust 默认值。

## ParseResult JSON

```json
{
  "ok": true,
  "error": "",
  "isMaster": true,
  "url": "https://host/live/master.m3u8",
  "variants": [
    {
      "title": "1080p_4500000",
      "uri": "https://host/live/1080p/index.m3u8",
      "bandwidth": 4500000,
      "resolution": "1920x1080",
      "segments": 128,
      "durationSecs": 640.0,
      "encrypted": false,
      "keyUri": "",
      "totalBytes": 123456789,
      "isLive": false
    }
  ]
}
```
- 单码率流：variants 长度为 1，其 uri 为媒体列表自身。
- 解析失败：{"ok":false,"error":"...","variants":[]}

## configJson（DownloadConfig，start 入参）

```json
{
  "url": "https://host/live/1080p/index.m3u8",
  "title": "1080p_4500000",
  "outDir": "/storage/emulated/0/Download/M3U8",
  "fileName": "video",
  "headers": {"userAgent":"...","referer":"...","cookie":"..."},
  "concurrency": 8,
  "retries": 3,
  "mergeToMp4": false,
  "keepTs": true,
  "subtitlesUrl": "",
  "rangeFrom": 0,
  "rangeTo": -1
}
```
- fileName 不含扩展名；Rust 会清理非法字符。
- mergeToMp4=true 时若检测到 ffmpeg（settings.ffmpegPath 或 PATH）则转封装，否则保留 .ts。

## TaskStatus JSON

```json
{
  "id": 7,
  "state": "queued|parsing|downloading|merging|done|error|stopped",
  "title": "1080p_4500000",
  "url": "https://...",
  "filePath": "/storage/emulated/0/Download/M3U8/video.ts",
  "segments": 128,
  "segmentsDone": 64,
  "bytesTotal": 123456789,
  "bytesDone": 61728394,
  "speedBps": 1048576,
  "etaSecs": 59,
  "error": "",
  "startedAt": 1710000000,
  "finishedAt": 0
}
```
Kotlin 侧以 500ms 轮询 status() 刷新 UI。

## 线程/安全约定
- 所有 external 函数必须可从任意线程调用，内部自己加锁。
- parse() 不能阻塞 UI 线程超过 2s 的预期——Kotlin 侧仍必须放到 Dispatchers.IO。
