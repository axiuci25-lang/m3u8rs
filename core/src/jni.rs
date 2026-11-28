//! JNI bridge exposed to Kotlin as ru.yourok.m3u8rs.NativeBridge.
//! Every entry point is panic-safe and returns JSON strings, so the Kotlin side
//! never sees a Rust panic or a dangling pointer.

use crate::config::DownloadConfig;
use crate::manager::Manager;
use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use std::sync::Mutex;
use std::sync::OnceLock;

static LAST_ERROR: OnceLock<Mutex<String>> = OnceLock::new();

fn last_err() -> &'static Mutex<String> {
    LAST_ERROR.get_or_init(|| Mutex::new(String::new()))
}

fn set_err(m: impl Into<String>) {
    if let Ok(mut g) = last_err().lock() {
        *g = m.into();
    }
}

fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    match env.new_string(s) {
        Ok(v) => v.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s).map(|v| v.into()).unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeVersion<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    to_jstring(&mut env, crate::VERSION)
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeInit<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    cache_dir: JString<'local>,
) {
    let dir = jstr(&mut env, &cache_dir);
    if let Ok(mut g) = crate::cache_dir().lock() {
        *g = dir.clone();
    }
    if !dir.is_empty() {
        let _ = std::fs::create_dir_all(&dir);
        // 绑定历史文件（cache_dir/tasks.json）并回放上次的任务记录。
        crate::manager::Manager::global().set_store(&dir);
    }
}

/// 注入 App 内置 ffmpeg 的绝对路径（nativeLibraryDir/libffmpeg.so）。
#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeSetFfmpegPath<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    path: JString<'local>,
) {
    let p = jstr(&mut env, &path);
    if !p.is_empty() {
        crate::engine::set_ffmpeg_path(&p);
    }
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeParse<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    url: JString<'local>,
    headers_json: JString<'local>,
) -> jstring {
    let u = jstr(&mut env, &url);
    let h = jstr(&mut env, &headers_json);
    let out = std::panic::catch_unwind(|| crate::api::parse_json(&u, &h)).unwrap_or_else(|_| {
        set_err("rust panic in parse");
        "{\"ok\":false,\"error\":\"internal panic\",\"isMaster\":false,\"url\":\"\",\"variants\":[]}"
            .to_string()
    });
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeStart<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    config_json: JString<'local>,
) -> jlong {
    let raw = jstr(&mut env, &config_json);
    let res = std::panic::catch_unwind(|| -> Result<jlong, String> {
        let mut cfg: DownloadConfig =
            serde_json::from_str(&raw).map_err(|e| format!("bad config json: {e}"))?;
        if cfg.url.trim().is_empty() {
            return Err("empty url".to_string());
        }
        if cfg.out_dir.is_empty() {
            if let Ok(g) = crate::cache_dir().lock() {
                if !g.is_empty() {
                    cfg.out_dir = g.clone();
                }
            }
        }
        Ok(Manager::global().start(cfg))
    });
    match res {
        Ok(Ok(id)) => id,
        Ok(Err(e)) => {
            set_err(e);
            0
        }
        Err(_) => {
            set_err("rust panic in start");
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeStatus<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    task_id: jlong,
) -> jstring {
    let out = std::panic::catch_unwind(|| Manager::global().status_json(task_id))
        .unwrap_or_else(|_| "{}".to_string());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeList<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let out = std::panic::catch_unwind(|| Manager::global().list_json())
        .unwrap_or_else(|_| "[]".to_string());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeStop<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    task_id: jlong,
) {
    let _ = std::panic::catch_unwind(|| Manager::global().stop(task_id));
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeRemove<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
    task_id: jlong,
) {
    let _ = std::panic::catch_unwind(|| Manager::global().remove(task_id));
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeClearFinished<'local>(
    _env: JNIEnv<'local>,
    _class: JClass<'local>,
) {
    let _ = std::panic::catch_unwind(|| Manager::global().clear_finished());
}

/// 已完成任务：把 .ts 结果转封装成 .mp4。返回 {"ok":bool,"filePath":"","error":""}。
#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeRemuxToMp4<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    task_id: jlong,
) -> jstring {
    let out = std::panic::catch_unwind(|| Manager::global().remux_to_mp4(task_id))
        .unwrap_or_else(|_| r#"{"ok":false,"filePath":"","error":"native panic"}"#.to_string());
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeLastError<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let msg = last_err()
        .lock()
        .map(|g| g.clone())
        .unwrap_or_else(|_| String::new());
    to_jstring(&mut env, &msg)
}

/// Per-segment state for watch-while-downloading: completed segments, their
/// durations, working directory and final file path.
#[no_mangle]
pub extern "system" fn Java_ru_yourok_m3u8rs_NativeBridge_nativeSegments<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    task_id: jlong,
) -> jstring {
    let out = std::panic::catch_unwind(|| match Manager::global().get(task_id) {
        Some(t) => t.segments_json(),
        None => r#"{"ok":false,"allDone":false,"segments":[]}"#.to_string(),
    })
    .unwrap_or_else(|_| {
        set_err("rust panic in segments");
        r#"{"ok":false,"allDone":false,"segments":[]}"#.to_string()
    });
    to_jstring(&mut env, &out)
}
