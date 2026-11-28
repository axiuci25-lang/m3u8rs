//! m3u8rs - Rust rewrite of the M3U8Loader download engine (HLS / m3u8).
//!
//! Replaces the gomobile-bound Go core of M3U8Loader 1.2.141 and the Kotlin
//! rewrite of 1.3.x. Same pipeline: parse playlist, fetch segments in a
//! bounded worker pool with range resume, AES-128-CBC decrypt, ordered merge,
//! optional mp4 remux.

pub mod api;
pub mod config;
pub mod crypto;
pub mod engine;
pub mod error;
pub mod http;
pub mod manager;
pub mod naming;
pub mod playlist;
pub mod url;

#[cfg(feature = "jni-bridge")]
pub mod jni;

pub use config::DownloadConfig;
pub use engine::{Task, TaskStatus};
pub use error::{Error, Result};

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Process-wide cache directory handed in by the Android layer (JNI init).
/// Used as the default output directory when a task carries none.
pub fn cache_dir() -> &'static std::sync::Mutex<String> {
    static D: std::sync::OnceLock<std::sync::Mutex<String>> = std::sync::OnceLock::new();
    D.get_or_init(|| std::sync::Mutex::new(String::new()))
}
