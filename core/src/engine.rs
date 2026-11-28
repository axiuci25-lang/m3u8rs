//! Download engine: replaces dwl/load (Pool + Worker + FileWriter) and the
//! Kotlin Downloader. Parse playlist -> parallel segment fetch -> decrypt ->
//! ordered merge -> optional mp4 remux.

use crate::config::DownloadConfig;
use crate::crypto::AesKey;
use crate::error::{Error, Result};
use crate::http::HttpClient;
use crate::naming;
use crate::playlist::{self, Segment};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const ST_QUEUED: &str = "queued";
pub const ST_PARSING: &str = "parsing";
pub const ST_DOWNLOADING: &str = "downloading";
pub const ST_MERGING: &str = "merging";
pub const ST_DONE: &str = "done";
pub const ST_ERROR: &str = "error";
pub const ST_STOPPED: &str = "stopped";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TaskStatus {
    pub id: i64,
    pub state: String,
    pub title: String,
    pub url: String,
    pub file_path: String,
    pub segments: usize,
    pub segments_done: usize,
    pub bytes_total: u64,
    pub bytes_done: u64,
    /// 输出文件当前在盘上的实际大小（历史任务靠它显示占用；文件被删则为 0）。
    #[serde(default)]
    pub disk_bytes: u64,
    pub speed_bps: u64,
    pub eta_secs: u64,
    pub error: String,
    pub started_at: u64,
    pub finished_at: u64,
    pub is_live: bool,
}

impl TaskStatus {
    fn new(id: i64, cfg: &DownloadConfig) -> Self {
        Self {
            id,
            state: ST_QUEUED.to_string(),
            title: if cfg.title.is_empty() {
                cfg.url.clone()
            } else {
                cfg.title.clone()
            },
            url: cfg.url.clone(),
            file_path: String::new(),
            segments: 0,
            segments_done: 0,
            bytes_total: 0,
            bytes_done: 0,
            disk_bytes: 0,
            speed_bps: 0,
            eta_secs: 0,
            error: String::new(),
            started_at: now_secs(),
            finished_at: 0,
            is_live: false,
        }
    }
}

/// Per-segment bookkeeping used by the local streaming server (watch while downloading).
#[derive(Debug, Clone, Default)]
pub struct SegMeta {
    pub index: usize,
    pub duration: f64,
    pub complete: bool,
    pub bytes: u64,
}

pub struct Task {
    pub id: i64,
    pub cfg: DownloadConfig,
    status: Mutex<TaskStatus>,
    cancel: AtomicBool,
    bytes: AtomicU64,
    segs: AtomicUsize,
    /// Working directory holding seg_%06d.ts while the task runs.
    pub work: Mutex<PathBuf>,
    /// Final merged file path.
    pub file: Mutex<PathBuf>,
    /// Per-segment metadata, ordered by index.
    pub seg_meta: Mutex<Vec<SegMeta>>,
    /// Set once every segment is on disk.
    pub all_done: AtomicBool,
}

impl Task {
    pub fn new(id: i64, cfg: DownloadConfig) -> Arc<Self> {
        let st = TaskStatus::new(id, &cfg);
        Arc::new(Self {
            id,
            cfg,
            status: Mutex::new(st),
            cancel: AtomicBool::new(false),
            bytes: AtomicU64::new(0),
            segs: AtomicUsize::new(0),
            work: Mutex::new(PathBuf::new()),
            file: Mutex::new(PathBuf::new()),
            seg_meta: Mutex::new(Vec::new()),
            all_done: AtomicBool::new(false),
        })
    }

    /// 从持久化的历史记录还原任务：不跑线程，运行态改判成「已停止」，
    /// 文件路径/字节数/切片数原样带回，任务页可以直接播放或导出。
    pub fn restore(st: TaskStatus) -> Arc<Self> {
        let mut cfg = DownloadConfig::default();
        cfg.url = st.url.clone();
        cfg.title = st.title.clone();
        if !st.file_path.is_empty() {
            if let Some(dir) = Path::new(&st.file_path).parent() {
                cfg.out_dir = dir.to_string_lossy().to_string();
            }
        }
        let task = Task::new(st.id, cfg);
        let was_running = matches!(
            st.state.as_str(),
            ST_QUEUED | ST_PARSING | ST_DOWNLOADING | ST_MERGING
        );
        {
            let mut g = task.status.lock().unwrap();
            let mut s = st.clone();
            if was_running {
                s.state = ST_STOPPED.to_string();
                s.speed_bps = 0;
                s.eta_secs = 0;
                if s.error.is_empty() {
                    s.error = "应用重启，任务已中断".to_string();
                }
                if s.finished_at == 0 {
                    s.finished_at = now_secs();
                }
            }
            *g = s;
        }
        if !st.file_path.is_empty() {
            if let Ok(mut g) = task.file.lock() {
                *g = PathBuf::from(&st.file_path);
            }
        }
        task.bytes.store(st.bytes_done, Ordering::Relaxed);
        task.segs.store(st.segments_done, Ordering::Relaxed);
        task
    }

    pub fn set_paths(&self, work: &Path, file: &Path) {
        if let Ok(mut g) = self.work.lock() {
            *g = work.to_path_buf();
        }
        if let Ok(mut g) = self.file.lock() {
            *g = file.to_path_buf();
        }
    }

    pub fn init_segments(&self, segs: &[(Segment, String)]) {
        let mut v = Vec::with_capacity(segs.len());
        for (i, (seg, _)) in segs.iter().enumerate() {
            v.push(SegMeta {
                index: i,
                duration: seg.duration as f64,
                complete: false,
                bytes: 0,
            });
        }
        if let Ok(mut g) = self.seg_meta.lock() {
            *g = v;
        }
    }

    pub fn mark_seg(&self, i: usize) {
        let work = self.work.lock().map(|g| g.clone()).unwrap_or_default();
        let size = std::fs::metadata(seg_path(&work, i)).map(|m| m.len()).unwrap_or(0);
        if let Ok(mut g) = self.seg_meta.lock() {
            if let Some(s) = g.get_mut(i) {
                s.complete = true;
                s.bytes = size;
            }
            if g.iter().all(|s| s.complete) {
                self.all_done.store(true, Ordering::Relaxed);
            }
        }
    }

    pub fn segments_json(&self) -> String {
        let work = self.work.lock().map(|g| g.clone()).unwrap_or_default();
        let file = self.file.lock().map(|g| g.clone()).unwrap_or_default();
        let st = self.snapshot();
        let segs = self.seg_meta.lock().map(|g| g.clone()).unwrap_or_default();
        let mut items: Vec<serde_json::Value> = Vec::with_capacity(segs.len());
        for s in segs.iter() {
            items.push(serde_json::json!({
                "index": s.index,
                "duration": s.duration,
                "complete": s.complete,
                "bytes": s.bytes,
                "file": format!("seg_{:06}.ts", s.index),
            }));
        }
        serde_json::json!({
            "ok": true,
            "taskId": self.id,
            "state": st.state,
            "title": st.title,
            "workDir": work.to_string_lossy(),
            "filePath": file.to_string_lossy(),
            "allDone": self.all_done.load(Ordering::Relaxed),
            "segments": items,
        })
        .to_string()
    }

    pub fn is_running(&self) -> bool {
        let s = self.status.lock().map(|g| g.state.clone()).unwrap_or_default();
        matches!(
            s.as_str(),
            ST_QUEUED | ST_PARSING | ST_DOWNLOADING | ST_MERGING
        )
    }

    pub fn snapshot(&self) -> TaskStatus {
        let mut s = self.status.lock().unwrap().clone();
        s.bytes_done = self.bytes.load(Ordering::Relaxed);
        s.segments_done = self.segs.load(Ordering::Relaxed);
        s.disk_bytes = disk_bytes_of(&s.file_path);
        s
    }

    pub fn status_json(&self) -> String {
        serde_json::to_string(&self.snapshot()).unwrap_or_else(|_| "{}".into())
    }

    pub fn request_stop(&self) {
        self.cancel.store(true, Ordering::SeqCst);
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancel.load(Ordering::SeqCst)
    }

    /// 手动转封装成功后把状态拉回「已完成」并清掉旧错误。
    pub(crate) fn mark_done(&self) {
        if let Ok(mut g) = self.status.lock() {
            g.state = ST_DONE.to_string();
            g.error.clear();
            if g.finished_at == 0 {
                g.finished_at = now_secs();
            }
        }
    }

    fn set_state(&self, st: &str) {
        if let Ok(mut g) = self.status.lock() {
            g.state = st.to_string();
            if st == ST_DONE || st == ST_ERROR || st == ST_STOPPED {
                g.finished_at = now_secs();
            }
        }
    }

    fn fail(&self, msg: String) {
        if let Ok(mut g) = self.status.lock() {
            g.error = msg;
            g.state = ST_ERROR.to_string();
            g.finished_at = now_secs();
        }
    }

    pub(crate) fn set_file(&self, p: &Path) {
        if let Ok(mut g) = self.status.lock() {
            g.file_path = p.to_string_lossy().to_string();
        }
    }
}

fn now_secs() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

/// Spawn the download thread for a task. Returns immediately.
pub fn spawn(task: Arc<Task>) -> std::thread::JoinHandle<()> {
    std::thread::Builder::new()
        .name(format!("m3u8-task-{}", task.id))
        .stack_size(512 * 1024)
        .spawn(move || {
            let monitor = {
                let t = task.clone();
                std::thread::spawn(move || monitor_loop(t))
            };
            if let Err(e) = run(&task) {
                if task.is_cancelled() {
                    task.set_state(ST_STOPPED);
                } else {
                    task.fail(e.to_string());
                }
            }
            let _ = monitor.join();
            // 收尾再落一次盘：终态（done/error/stopped）必须写进历史。
            crate::manager::Manager::global().persist();
        })
        .expect("spawn task thread")
}

fn monitor_loop(task: Arc<Task>) {
    let mut last = (Instant::now(), 0u64);
    loop {
        std::thread::sleep(Duration::from_millis(500));
        let st = task.status.lock().map(|g| g.state.clone()).unwrap_or_default();
        let now = Instant::now();
        let done = task.bytes.load(Ordering::Relaxed);
        let dt = now.duration_since(last.0).as_secs_f64();
        let db = done.saturating_sub(last.1);
        let speed = if dt > 0.0 { (db as f64 / dt) as u64 } else { 0 };
        last = (now, done);
        if let Ok(mut g) = task.status.lock() {
            g.speed_bps = speed;
            g.bytes_done = done;
            g.segments_done = task.segs.load(Ordering::Relaxed);
            g.eta_secs = if speed > 0 && g.bytes_total > done {
                (g.bytes_total - done) / speed
            } else {
                0
            };
        }
        if st == ST_DONE || st == ST_ERROR || st == ST_STOPPED {
            break;
        }
        // 运行中也定期落盘，进程被杀后历史里仍留有进度。
        crate::manager::Manager::global().maybe_persist();
    }
}

fn run(task: &Arc<Task>) -> Result<()> {
    let cfg = task.cfg.clone();
    if cfg.url.is_empty() {
        return Err(Error::Other("empty url".into()));
    }
    let client = HttpClient::new(&cfg.to_request_headers())?;
    task.set_state(ST_PARSING);

    let (text, final_url) = client.get_text(&cfg.url)?;
    let mut pl = playlist::parse(&text, &final_url);
    let mut base = final_url;
    if pl.is_master {
        let pick = pl
            .variants
            .iter()
            .filter(|v| !v.is_iframe)
            .max_by_key(|v| v.bandwidth)
            .or_else(|| pl.variants.first())
            .ok_or_else(|| Error::Parse("master playlist has no variants".into()))?;
        let uri = pick.uri.clone();
        let (t2, u2) = client.get_text(&uri)?;
        base = u2;
        pl = playlist::parse(&t2, &base);
        if pl.is_master {
            return Err(Error::Parse("nested master playlist".into()));
        }
    }
    let variant = pl
        .variants
        .first()
        .ok_or_else(|| Error::Parse("empty playlist".into()))?
        .clone();
    if variant.segments.is_empty() {
        return Err(Error::Parse("playlist has no segments".into()));
    }

    let title = if cfg.title.is_empty() {
        if variant.title.is_empty() {
            naming::clean_file_name(&crate::url::file_name_of(&base))
        } else {
            naming::clean_file_name(&variant.title)
        }
    } else {
        naming::clean_file_name(&cfg.title)
    };
    let out_dir = if cfg.out_dir.is_empty() {
        PathBuf::from(".")
    } else {
        PathBuf::from(&cfg.out_dir)
    };
    std::fs::create_dir_all(&out_dir).map_err(Error::Io)?;
    let stem = if cfg.file_name.is_empty() {
        if title.is_empty() {
            format!("video_{}", task.id)
        } else {
            title.clone()
        }
    } else {
        naming::clean_file_name(&cfg.file_name)
    };
    let work = out_dir.join(".m3u8rs").join(format!("task_{}", task.id));
    std::fs::create_dir_all(&work).map_err(Error::Io)?;

    if let Ok(mut g) = task.status.lock() {
        g.title = stem.clone();
        g.is_live = variant.is_live;
    }

    // Live playlists are refreshed in rounds until ENDLIST or round cap.
    let mut all: Vec<(Segment, String)> = Vec::new();
    let mut seen: HashMap<String, ()> = HashMap::new();
    let mut rounds = 0u32;
    let mut media_url = base.clone();
    let mut cur = variant;
    loop {
        for seg in cur.segments.iter() {
            // 去重键要带字节区间：EXT-X-BYTERANGE 流的多个分片共用同一个 URI，
            // 只按 URI 去重会把后面所有分片全丢掉（Apple 风格 fMP4 就只下一个片）。
            let key = match seg.byte_range {
                Some((a, b)) => format!("{}|{}-{}", seg.uri, a, b),
                None => seg.uri.clone(),
            };
            if seen.insert(key, ()).is_none() {
                all.push((seg.clone(), media_url.clone()));
            }
        }
        if !cur.is_live || task.is_cancelled() || rounds >= cfg.max_live_rounds {
            break;
        }
        rounds += 1;
        std::thread::sleep(Duration::from_secs(((cur.target_duration.max(2.0)) as u64).min(12)));
        let (t, u) = client.get_text(&media_url)?;
        media_url = u;
        match playlist::parse(&t, &media_url).variants.into_iter().next() {
            Some(v) => cur = v,
            None => break,
        }
    }

    let from = cfg.range_from as usize;
    let to = if cfg.range_to < 0 {
        all.len()
    } else {
        ((cfg.range_to as usize) + 1).min(all.len())
    };
    let selected: Vec<(Segment, String)> = all
        .iter()
        .enumerate()
        .filter(|(i, _)| *i >= from && *i < to)
        .map(|(_, v)| v.clone())
        .collect();
    if selected.is_empty() {
        return Err(Error::Other("selected range has no segments".into()));
    }
    if let Ok(mut g) = task.status.lock() {
        g.segments = selected.len();
    }

    let key_cache = KeyCache::new(work.join("keys"));

    // fMP4 / CMAF 流（EXT-X-MAP）必须先把初始化段拼在切片前面：少了 ftyp/moov，
    // 合并出来的东西既不是 TS 也不是完整 mp4，ffmpeg 只会报
    // "Invalid data found when processing input"，播放器同样识别不了。
    let init_path = fetch_init_segment(&client, &key_cache, &work, &selected);
    let is_fmp4 = init_path.is_some();
    let ext = if is_fmp4 { "mp4" } else { "ts" };

    let final_ts = out_dir.join(format!("{stem}.{ext}"));
    task.set_paths(&work, &final_ts);
    task.init_segments(&selected);

    task.set_state(ST_DOWNLOADING);
    let total_est = probe_sizes(&client, &selected, cfg.eff_concurrency());
    if total_est > 0 {
        if let Ok(mut g) = task.status.lock() {
            g.bytes_total = total_est;
        }
    }

    let next = Arc::new(AtomicUsize::new(0));
    let selected = Arc::new(selected);
    let nthreads = cfg.eff_concurrency().min(selected.len());
    let mut handles = Vec::new();
    for _ in 0..nthreads {
        let task_c = task.clone();
        let client_c = client.clone();
        let selected_c = selected.clone();
        let work_c = work.clone();
        let key_c = key_cache.clone();
        let next_r = next.clone();
        handles.push(
            std::thread::Builder::new()
                .stack_size(256 * 1024)
                .spawn(move || -> Result<()> {
                    loop {
                        if task_c.is_cancelled() {
                            return Ok(());
                        }
                        let i = next_r.fetch_add(1, Ordering::SeqCst);
                        if i >= selected_c.len() {
                            return Ok(());
                        }
                        let (seg, base_url) = &selected_c[i];
                        fetch_segment(&client_c, &key_c, &work_c, i, seg, base_url, &task_c)?;
                        task_c.mark_seg(i);
                    }
                })
                .map_err(|e| Error::Other(format!("spawn worker: {e}")))?,
        );
    }
    let mut first_err: Option<Error> = None;
    for h in handles {
        match h.join() {
            Ok(Ok(())) => {}
            Ok(Err(e)) => {
                if first_err.is_none() {
                    first_err = Some(e);
                }
            }
            Err(_) => {
                if first_err.is_none() {
                    first_err = Some(Error::Other("worker panicked".into()));
                }
            }
        }
    }
    if task.is_cancelled() {
        task.set_state(ST_STOPPED);
        return Ok(());
    }
    if let Some(e) = first_err {
        return Err(e);
    }

    task.set_state(ST_MERGING);
    let final_mp4 = out_dir.join(format!("{stem}.mp4"));
    let mut final_path;
    if is_fmp4 {
        // fMP4/CMAF：init 段 + 分片拼出来的是一堆 moof/mdat，没有正经的 moov，
        // 时长是 N/A、不能拖动，部分播放器直接判容器不支持。所以先合并到工作
        // 目录，再用 ffmpeg 重新封一次容器（-c copy，不重编码），得到能拖进度、
        // 时长正确的普通 mp4。
        let merged = work.join(format!("{stem}.merged.mp4"));
        merge_parts(&work, selected.len(), init_path.as_deref(), &merged)?;
        // 先让播放器看到文件：切片目录马上要删，早一点有路径就能边下边看切过去。
        task.set_file(&merged);
        match remux(&merged, &final_mp4) {
            Ok(_) => final_path = final_mp4.clone(),
            Err(_) => {
                // 封容器失败也不能把文件弄丢：合并结果原样搬出去照样能播。
                std::fs::rename(&merged, &final_mp4).map_err(Error::Io)?;
                final_path = final_mp4.clone();
            }
        }
    } else {
        let ts_path = out_dir.join(format!("{stem}.{ext}"));
        let part = out_dir.join(format!("{stem}.{ext}.part"));
        merge_parts(&work, selected.len(), init_path.as_deref(), &part)?;
        std::fs::rename(&part, &ts_path).map_err(Error::Io)?;
        // 先暴露 ts 路径：此时切片目录马上会被删掉，播放器只有看到 filePath 才能
        // 从本地 HLS 列表切到最终文件，否则 remux 期间会读到 404 的播放列表。
        task.set_file(&ts_path);
        final_path = ts_path.clone();
        if cfg.merge_to_mp4 {
            let mp4 = out_dir.join(format!("{stem}.mp4"));
            if remux(&ts_path, &mp4).is_ok() {
                final_path = mp4;
                if !cfg.keep_ts {
                    let _ = std::fs::remove_file(&ts_path);
                }
            }
        }
    }
    if !cfg.subtitles_url.is_empty() {
        if let Ok(bytes) = client.get_bytes(&cfg.subtitles_url, None) {
            let _ = std::fs::write(out_dir.join(format!("{stem}.srt")), bytes);
        }
    }
    let _ = std::fs::remove_dir_all(&work);
    task.set_file(&final_path);
    if let Ok(mut g) = task.status.lock() {
        g.bytes_total = g.bytes_done.max(g.bytes_total);
    }
    task.set_state(ST_DONE);
    Ok(())
}

fn probe_sizes(client: &HttpClient, segs: &[(Segment, String)], _conc: usize) -> u64 {
    // Sequential HEAD probing is cheap relative to the download and gives the
    // UI a real ETA; bail out early on the first unknown length.
    let mut total = 0u64;
    let sample = segs.len().min(24);
    for (seg, _) in segs.iter().take(sample) {
        // BYTERANGE 流的每个分片都是同一个 main.mp4 的一段，HEAD 只会报整个
        // 文件的长度（会把总量放大几百倍），直接用区间长度。
        let n = match seg.byte_range {
            Some((a, b)) => Some(b - a + 1),
            None => client.content_len(&seg.uri),
        };
        match n {
            Some(n) => total += n,
            None => return 0,
        }
    }
    if sample == 0 {
        0
    } else if sample < segs.len() {
        total / sample as u64 * segs.len() as u64
    } else {
        total
    }
}

#[derive(Clone)]
struct KeyCache {
    dir: PathBuf,
    inner: Arc<Mutex<HashMap<String, Arc<Option<Vec<u8>>>>>>,
}

impl KeyCache {
    fn new(dir: PathBuf) -> Self {
        let _ = std::fs::create_dir_all(&dir);
        Self {
            dir,
            inner: Arc::new(Mutex::new(HashMap::new())),
        }
    }

    fn get(&self, client: &HttpClient, uri: &str) -> Result<Option<Vec<u8>>> {
        if uri.is_empty() {
            return Ok(None);
        }
        if let Some(hit) = self.inner.lock().unwrap().get(uri) {
            return Ok(hit.as_ref().clone());
        }
        let cached = self.dir.join(format!("k_{:016x}", fxhash(uri)));
        let bytes = if cached.exists() {
            std::fs::read(&cached).ok()
        } else {
            match client.get_bytes(uri, None) {
                Ok(b) => {
                    let _ = std::fs::write(&cached, &b);
                    Some(b)
                }
                Err(_) => None,
            }
        };
        self.inner
            .lock()
            .unwrap()
            .insert(uri.to_string(), Arc::new(bytes.clone()));
        Ok(bytes)
    }
}

fn fxhash(s: &str) -> u64 {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in s.as_bytes() {
        h ^= *b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    h
}

fn seg_path(work: &Path, i: usize) -> PathBuf {
    work.join(format!("seg_{:06}.ts", i))
}

fn fetch_segment(
    client: &HttpClient,
    keys: &KeyCache,
    work: &Path,
    i: usize,
    seg: &Segment,
    _base: &str,
    task: &Arc<Task>,
) -> Result<()> {
    let out = seg_path(work, i);
    let done_marker = work.join(format!("seg_{:06}.ok", i));
    if done_marker.exists() && out.exists() {
        return Ok(());
    }
    let tmp = work.join(format!("seg_{:06}.part", i));
    let aes: Option<AesKey> = match &seg.key {
        Some(k) if !k.method.eq_ignore_ascii_case("NONE") && !k.method.is_empty() => {
            let kb = keys.get(client, &k.uri)?;
            kb.map(|b| playlist::build_aes_key(k, b, seg.seq))
        }
        _ => None,
    };
    let range = seg.byte_range;
    let task_c = task.clone();
    client.download_to_file(&seg.uri, &tmp, range, move |n| {
        task_c.bytes.fetch_add(n, Ordering::Relaxed);
    })?;
    if aes.is_some() {
        let enc = std::fs::read(&tmp).map_err(Error::Io)?;
        let plain = aes.unwrap().decrypt(&enc)?;
        std::fs::write(&out, &plain).map_err(Error::Io)?;
        let _ = std::fs::remove_file(&tmp);
    } else {
        std::fs::rename(&tmp, &out).map_err(Error::Io)?;
    }
    let _ = std::fs::write(&done_marker, b"");
    task.segs.fetch_add(1, Ordering::Relaxed);
    Ok(())
}

fn merge_parts(work: &Path, count: usize, init: Option<&Path>, dst: &Path) -> Result<()> {
    use std::io::Write;
    let mut out = std::fs::File::create(dst).map_err(Error::Io)?;
    let mut buf = vec![0u8; 256 * 1024];
    if let Some(p) = init {
        let mut f = std::fs::File::open(p).map_err(Error::Io)?;
        loop {
            use std::io::Read;
            let n = f.read(&mut buf).map_err(Error::Io)?;
            if n == 0 {
                break;
            }
            out.write_all(&buf[..n]).map_err(Error::Io)?;
        }
    }
    for i in 0..count {
        let p = seg_path(work, i);
        let mut f = std::fs::File::open(&p)
            .map_err(|e| Error::Io(std::io::Error::new(e.kind(), format!("missing segment {i}: {e}"))))?;
        loop {
            use std::io::Read;
            let n = f.read(&mut buf).map_err(Error::Io)?;
            if n == 0 {
                break;
            }
            out.write_all(&buf[..n]).map_err(Error::Io)?;
        }
    }
    out.flush().map_err(Error::Io)?;
    Ok(())
}

/// 下载 EXT-X-MAP 初始化段（fMP4/CMAF 流必需），拿不到就返回 None 走原来的 TS 路径。
fn fetch_init_segment(
    client: &HttpClient,
    keys: &KeyCache,
    work: &Path,
    segs: &[(Segment, String)],
) -> Option<PathBuf> {
    let seg = segs
        .iter()
        .map(|(s, _)| s)
        .find(|s| s.map_uri.as_deref().map(|u| !u.is_empty()).unwrap_or(false))?;
    // EXT-X-MAP 可能自带 BYTERANGE（init 段是同一文件的头部区间），
    // 不带 range 会把整个 main.mp4 拉下来。
    let uri = seg.map_uri.clone()?;
    let raw = client.get_bytes(&uri, seg.map_range).ok()?;
    if raw.is_empty() {
        return None;
    }
    let plain = match &seg.key {
        Some(k) if !k.method.eq_ignore_ascii_case("NONE") && !k.method.is_empty() => {
            match keys.get(client, &k.uri) {
                Ok(Some(kb)) => {
                    let dec = playlist::build_aes_key(k, kb, seg.seq).decrypt(&raw);
                    match dec {
                        Ok(v) => v,
                        Err(_) => raw,
                    }
                }
                _ => raw,
            }
        }
        _ => raw,
    };
    let p = work.join("init_seg.bin");
    std::fs::write(&p, &plain).ok()?;
    Some(p)
}

/// ffmpeg 可执行文件路径：优先用 App 内置的那份（APK 解包到 nativeLibraryDir
/// 的 libffmpeg.so），没有配置时退回 PATH 上的 ffmpeg。
static FFMPEG_BIN: std::sync::OnceLock<std::sync::Mutex<String>> = std::sync::OnceLock::new();

fn ffmpeg_slot() -> &'static std::sync::Mutex<String> {
    FFMPEG_BIN.get_or_init(|| std::sync::Mutex::new(String::new()))
}

pub fn set_ffmpeg_path(path: &str) {
    if let Ok(mut g) = ffmpeg_slot().lock() {
        *g = path.to_string();
    }
}

fn ffmpeg_bin() -> String {
    let custom = ffmpeg_slot().lock().map(|g| g.clone()).unwrap_or_default();
    if custom.is_empty() {
        "ffmpeg".to_string()
    } else {
        custom
    }
}

/// 输出文件实际大小；路径为空或文件已被删则返回 0（UI 用 0 表示“文件不在了”）。
fn disk_bytes_of(path: &str) -> u64 {
    if path.is_empty() {
        return 0;
    }
    std::fs::metadata(path).map(|m| m.len()).unwrap_or(0)
}

fn human_size(n: u64) -> String {
    const U: [&str; 4] = ["B", "KB", "MB", "GB"];
    let mut v = n as f64;
    let mut i = 0usize;
    while v >= 1024.0 && i + 1 < U.len() {
        v /= 1024.0;
        i += 1;
    }
    if i == 0 {
        format!("{n} B")
    } else {
        format!("{v:.1} {}", U[i])
    }
}

/// 合并文件的头 8 字节。0x47 是 TS 同步字节；否则看 [4..8] 是不是 ISO BMFF 盒子。
fn fmp4_head(path: &Path) -> (bool, String) {
    use std::io::Read;
    let mut head = [0u8; 12];
    let n = std::fs::File::open(path)
        .and_then(|mut f| f.read(&mut head))
        .unwrap_or(0);
    let hex: Vec<String> = head[..n].iter().map(|b| format!("{b:02x}")).collect();
    let is_ts = n > 0 && head[0] == 0x47;
    let is_box = n >= 8
        && (head[4..8] == *b"ftyp"
            || head[4..8] == *b"styp"
            || head[4..8] == *b"moof"
            || head[4..8] == *b"moov"
            || head[4..8] == *b"sidx"
            || head[4..8] == *b"free");
    (!is_ts && is_box, hex.join(" "))
}

/// 跑一次 ffmpeg 流复制，成功要求退出码 0 且产物非空。
fn ffmpeg_run(
    src: &Path,
    dst: &Path,
    input_args: &[&str],
    extra: &[&str],
) -> std::result::Result<(), String> {
    let bin = ffmpeg_bin();
    let mut cmd = std::process::Command::new(&bin);
    cmd.arg("-y")
        .arg("-hide_banner")
        .arg("-loglevel")
        .arg("error")
        .arg("-probesize")
        .arg("50000000")
        .arg("-analyzeduration")
        .arg("50000000");
    for a in input_args {
        cmd.arg(a);
    }
    cmd.arg("-i")
        .arg(src)
        .arg("-c")
        .arg("copy")
        .arg("-movflags")
        .arg("+faststart")
        .arg("-max_muxing_queue_size")
        .arg("4096");
    for a in extra {
        cmd.arg(a);
    }
    cmd.arg(dst);
    match cmd.output() {
        Ok(o) => {
            let ok_len = dst.metadata().map(|m| m.len() > 0).unwrap_or(false);
            if o.status.success() && ok_len {
                Ok(())
            } else {
                let _ = std::fs::remove_file(dst);
                let s = String::from_utf8_lossy(&o.stderr);
                let last = s
                    .lines()
                    .rev()
                    .map(|l| l.trim())
                    .find(|l| !l.is_empty())
                    .unwrap_or("");
                if last.is_empty() {
                    Err(format!("ffmpeg 退出码 {:?}", o.status.code()))
                } else {
                    Err(last.to_string())
                }
            }
        }
        Err(e) => Err(format!("无法执行 ffmpeg: {e}")),
    }
}

/// TS / fMP4 -> MP4 无重编码封装。Ok(true) 音轨一起带上，Ok(false) 只留了视频，
/// Err 是最后一次尝试的真实错误，外加一份源文件容器快照（界面直接显示，不再吞）。
pub(crate) fn remux(ts: &Path, mp4: &Path) -> std::result::Result<bool, String> {
    // fMP4 流的合并产物本身就叫 .mp4：这时候 src == dst，ffmpeg 会在打开输出的瞬间把
    // 源文件截成 0 字节（1.5.4 用户实测“下载完成但文件已不在”就是这么来的）。
    if ts == mp4 {
        return Ok(true);
    }
    let (fmp4, head) = fmp4_head(ts);
    let size = std::fs::metadata(ts).map(|m| m.len()).unwrap_or(0);
    if size == 0 {
        return Err("合并文件是 0 字节，说明切片没真正落盘，重新下载一次".to_string());
    }
    let mut attempts: Vec<(&[&str], &[&str], bool)> = Vec::new();
    if fmp4 {
        // fMP4 分段本身就是 mp4 家族，aac_adtstoasc 只会添乱。
        attempts.push((&[], &[], true));
        attempts.push((&["-f", "mov"], &[], true));
    } else {
        attempts.push((&[], &["-bsf:a", "aac_adtstoasc"], true));
        // 纯视频流没有音轨，bsf 无处可用会直接报错，去掉 bsf 再来一次。
        attempts.push((&[], &[], true));
        // 头部有脏字节、自动探测失败时，强制按 mpegts 解。
        attempts.push((&["-f", "mpegts"], &["-bsf:a", "aac_adtstoasc"], true));
        // 音轨本身坏掉时也别让用户白等：丢掉音轨出 mp4，明确告诉前端。
        attempts.push((&[], &["-an"], false));
    }
    let mut first_err = String::new();
    for (input_args, extra, with_audio) in attempts {
        match ffmpeg_run(ts, mp4, input_args, extra) {
            Ok(()) => return Ok(with_audio),
            Err(e) => {
                if first_err.is_empty() {
                    first_err = e;
                }
            }
        }
    }
    Err(format!(
        "{first_err}｜源文件 {}，头 {head}{}",
        human_size(size),
        if fmp4 { "（fMP4 分段，缺初始化段就别想转封装，重新下载）" } else { "" }
    ))
}
