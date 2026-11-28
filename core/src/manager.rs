//! Task registry shared by the JNI layer and the CLI.
//! 任务表 + 历史持久化：序列化到 cache_dir/tasks.json，重启后任务页仍能看到历史。

use crate::config::DownloadConfig;
use crate::engine::{self, Task, TaskStatus};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

fn ok_json(path: &str) -> String {
    ok_json_warn(path, "")
}

fn ok_json_warn(path: &str, warning: &str) -> String {
    serde_json::json!({ "ok": true, "filePath": path, "error": "", "warning": warning }).to_string()
}

fn err_json(msg: &str) -> String {
    serde_json::json!({ "ok": false, "filePath": "", "error": msg, "warning": "" }).to_string()
}

pub struct Manager {
    tasks: Mutex<HashMap<i64, Arc<Task>>>,
    next: AtomicI64,
    /// tasks.json 路径；nativeInit 之前为空表示持久化关闭（CLI 场景）。
    store: Mutex<PathBuf>,
    last_save: Mutex<Instant>,
}

static GLOBAL: OnceLock<Manager> = OnceLock::new();

impl Manager {
    pub fn global() -> &'static Manager {
        GLOBAL.get_or_init(|| Manager {
            tasks: Mutex::new(HashMap::new()),
            next: AtomicI64::new(1),
            store: Mutex::new(PathBuf::new()),
            last_save: Mutex::new(Instant::now() - Duration::from_secs(60)),
        })
    }

    /// 绑定历史文件位置并立刻回放磁盘上的旧记录。
    pub fn set_store(&self, dir: &str) {
        if dir.is_empty() {
            return;
        }
        let path = PathBuf::from(dir).join("tasks.json");
        if let Ok(mut g) = self.store.lock() {
            *g = path;
        }
        self.load();
    }

    /// 从磁盘恢复历史任务（不跑线程，运行态统一定成 stopped）。
    pub fn load(&self) {
        let path = self.store.lock().map(|g| g.clone()).unwrap_or_default();
        if path.as_os_str().is_empty() {
            return;
        }
        let text = match std::fs::read_to_string(&path) {
            Ok(t) => t,
            Err(_) => return,
        };
        let list: Vec<TaskStatus> = match serde_json::from_str(&text) {
            Ok(v) => v,
            Err(_) => return,
        };
        let mut max_id = 0i64;
        {
            let mut map = self.tasks.lock().unwrap();
            for st in list {
                if st.id <= 0 {
                    continue;
                }
                max_id = max_id.max(st.id);
                if map.contains_key(&st.id) {
                    continue;
                }
                map.insert(st.id, Task::restore(st));
            }
        }
        self.next.store(max_id + 1, Ordering::SeqCst);
        self.cleanup_stale_work();
    }

    /// 启动时清掉上次异常退出或停止任务留下的切片目录：.m3u8rs/task_N 里只剩
    /// 半截 seg 文件，重启后不会续传（任务已被改判成 stopped），留着白占几百 MB。
    pub fn cleanup_stale_work(&self) {
        // 引擎把切片放在 out_dir/.m3u8rs（外部私有目录），历史文件却在 filesDir；
        // 两处都扫，避免只清到一边。
        let mut roots: Vec<PathBuf> = Vec::new();
        let store = self.store.lock().map(|g| g.clone()).unwrap_or_default();
        if let Some(p) = store.parent() {
            if !p.as_os_str().is_empty() {
                roots.push(p.join(".m3u8rs"));
            }
        }
        {
            let map = self.tasks.lock().unwrap();
            for t in map.values() {
                let fp = t.snapshot().file_path;
                if let Some(dir) = std::path::Path::new(&fp).parent() {
                    let w = dir.join(".m3u8rs");
                    if !roots.contains(&w) {
                        roots.push(w);
                    }
                }
            }
        }
        for root in roots {
            self.purge_task_dirs(&root);
        }
    }

    fn purge_task_dirs(&self, root: &std::path::Path) {
        let rd = match std::fs::read_dir(root) {
            Ok(r) => r,
            Err(_) => return,
        };
        for entry in rd.flatten() {
            let name = entry.file_name().to_string_lossy().to_string();
            if !name.starts_with("task_") {
                continue;
            }
            // 正在跑的任务目录保留（正常启动时不存在），其余一律回收。
            let id: i64 = name[5..].parse().unwrap_or(-1);
            if id > 0 {
                if let Some(t) = self.get(id) {
                    if t.is_running() {
                        continue;
                    }
                }
            }
            let _ = std::fs::remove_dir_all(entry.path());
        }
    }

    /// 全量落盘（先写 tmp 再 rename，避免进程被杀留下半截文件）。
    pub fn persist(&self) {
        let path = self.store.lock().map(|g| g.clone()).unwrap_or_default();
        if path.as_os_str().is_empty() {
            return;
        }
        let mut list: Vec<TaskStatus> = {
            let map = self.tasks.lock().unwrap();
            map.values().map(|t| t.snapshot()).collect()
        };
        list.sort_by_key(|s| s.id);
        let data = match serde_json::to_string(&list) {
            Ok(d) => d,
            Err(_) => return,
        };
        let tmp = path.with_extension("json.tmp");
        if std::fs::write(&tmp, data).is_ok() {
            let _ = std::fs::rename(&tmp, &path);
        }
    }

    /// 进度类高频变更走这里：最多 1.5s 落盘一次。
    pub fn maybe_persist(&self) {
        {
            let mut g = match self.last_save.lock() {
                Ok(g) => g,
                Err(_) => return,
            };
            if g.elapsed() < Duration::from_millis(1500) {
                return;
            }
            *g = Instant::now();
        }
        self.persist();
    }

    pub fn start(&self, cfg: DownloadConfig) -> i64 {
        let id = self.next.fetch_add(1, Ordering::SeqCst);
        let task = Task::new(id, cfg);
        self.tasks.lock().unwrap().insert(id, task.clone());
        engine::spawn(task);
        self.persist();
        id
    }

    pub fn get(&self, id: i64) -> Option<Arc<Task>> {
        self.tasks.lock().unwrap().get(&id).cloned()
    }

    pub fn status(&self, id: i64) -> Option<TaskStatus> {
        self.get(id).map(|t| t.snapshot())
    }

    pub fn status_json(&self, id: i64) -> String {
        match self.status(id) {
            Some(s) => serde_json::to_string(&s).unwrap_or_else(|_| "{}".into()),
            None => "{}".into(),
        }
    }

    pub fn list_json(&self) -> String {
        let map = self.tasks.lock().unwrap();
        let mut v: Vec<TaskStatus> = map.values().map(|t| t.snapshot()).collect();
        v.sort_by_key(|s| s.id);
        serde_json::to_string(&v).unwrap_or_else(|_| "[]".into())
    }

    /// 把已完成任务的 .ts 结果转成 .mp4（ffmpeg copy 封装，不重新编码）。
    pub fn remux_to_mp4(&self, id: i64) -> String {
        let task = match self.get(id) {
            Some(t) => t,
            None => return err_json("任务不存在"),
        };
        let st = task.snapshot();
        if st.file_path.is_empty() {
            return err_json("这个任务没有输出文件");
        }
        if st.state != engine::ST_DONE {
            return err_json("任务还没完成，先等下载结束");
        }
        let src = PathBuf::from(&st.file_path);
        if !src.exists() {
            return err_json("文件已不存在");
        }
        let is_mp4 = src
            .extension()
            .map(|e| e.eq_ignore_ascii_case("mp4"))
            .unwrap_or(false);
        if is_mp4 {
            return ok_json(&st.file_path);
        }
        let dst = src.with_extension("mp4");
        let with_audio = match engine::remux(&src, &dst) {
            Ok(v) => v,
            Err(e) => return err_json(&format!("转 MP4 失败：{e}")),
        };
        let out = dst.to_string_lossy().to_string();
        task.set_file(&dst);
        task.mark_done();
        let _ = std::fs::remove_file(&src);
        self.persist();
        if with_audio {
            ok_json(&out)
        } else {
            ok_json_warn(&out, "音轨无法封装，已只保留视频")
        }
    }

    pub fn stop(&self, id: i64) {
        if let Some(t) = self.get(id) {
            t.request_stop();
        }
        self.persist();
    }

    pub fn remove(&self, id: i64) {
        if let Some(t) = self.tasks.lock().unwrap().remove(&id) {
            t.request_stop();
        }
        self.persist();
    }

    pub fn clear_finished(&self) {
        {
            let mut map = self.tasks.lock().unwrap();
            let dead: Vec<i64> = map
                .iter()
                .filter(|(_, t)| {
                    let s = t.snapshot().state;
                    s == engine::ST_DONE || s == engine::ST_ERROR || s == engine::ST_STOPPED
                })
                .map(|(id, _)| *id)
                .collect();
            for id in dead {
                map.remove(&id);
            }
        }
        self.persist();
    }

    pub fn stop_all(&self) {
        let map = self.tasks.lock().unwrap();
        for t in map.values() {
            t.request_stop();
        }
    }
}
