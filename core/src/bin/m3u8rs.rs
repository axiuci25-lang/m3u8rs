//! Minimal CLI: parse a playlist or download it without Android.
//!   m3u8rs parse  <url> [--ua UA] [--referer R] [--cookie C]
//!   m3u8rs get    <url> --out DIR [--name NAME] [-n THREADS] [--mp4]
//!   m3u8rs version

use m3u8rs::config::DownloadConfig;
use m3u8rs::manager::Manager;
use std::collections::HashMap;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let mut flags: HashMap<String, String> = HashMap::new();
    let mut pos: Vec<String> = Vec::new();
    let mut i = 0;
    while i < args.len() {
        let a = &args[i];
        if a.starts_with("--") || a == "-n" {
            let key = a.trim_start_matches('-').to_string();
            if matches!(key.as_str(), "mp4" | "keep-ts" | "no-keep-ts") {
                flags.insert(key, "1".into());
                i += 1;
                continue;
            }
            let val = args.get(i + 1).cloned().unwrap_or_default();
            flags.insert(key, val);
            i += 2;
            continue;
        }
        pos.push(a.clone());
        i += 1;
    }
    let cmd = pos.first().cloned().unwrap_or_default();
    let url = pos.get(1).cloned().unwrap_or_default();
    match cmd.as_str() {
        "version" => println!("m3u8rs {}", m3u8rs::VERSION),
        "parse" => {
            let h = serde_json::json!({
                "userAgent": flags.get("ua").cloned().unwrap_or_default(),
                "referer": flags.get("referer").cloned().unwrap_or_default(),
                "cookie": flags.get("cookie").cloned().unwrap_or_default(),
            });
            println!("{}", m3u8rs::api::parse_json(&url, &h.to_string()));
        }
        "get" => {
            let cfg = DownloadConfig {
                url: url.clone(),
                out_dir: flags.get("out").cloned().unwrap_or_else(|| ".".into()),
                file_name: flags.get("name").cloned().unwrap_or_default(),
                concurrency: flags
                    .get("n")
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(8),
                merge_to_mp4: flags.contains_key("mp4"),
                keep_ts: !flags.contains_key("no-keep-ts"),
                headers: m3u8rs::config::HeaderConfig {
                    user_agent: flags.get("ua").cloned().unwrap_or_default(),
                    referer: flags.get("referer").cloned().unwrap_or_default(),
                    cookie: flags.get("cookie").cloned().unwrap_or_default(),
                    ..Default::default()
                },
                ..Default::default()
            };
            let mgr = Manager::global();
            let id = mgr.start(cfg);
            let mut last_line = String::new();
            loop {
                std::thread::sleep(std::time::Duration::from_millis(500));
                match mgr.status(id) {
                    Some(s) => {
                        let line = format!(
                            "[{}] {}/{} segs  {:.2}MB  {:.0}KB/s  {}",
                            s.state,
                            s.segments_done,
                            s.segments,
                            s.bytes_done as f64 / 1_048_576.0,
                            s.speed_bps as f64 / 1024.0,
                            if s.error.is_empty() {
                                s.file_path.clone()
                            } else {
                                s.error.clone()
                            }
                        );
                        if line != last_line {
                            println!("{line}");
                            last_line = line;
                        }
                        if s.state == "done" || s.state == "error" || s.state == "stopped" {
                            std::process::exit(if s.state == "done" { 0 } else { 1 });
                        }
                    }
                    None => {
                        eprintln!("task vanished");
                        std::process::exit(1);
                    }
                }
            }
        }
        _ => {
            eprintln!("usage: m3u8rs parse <url> | get <url> --out DIR [-n N] [--mp4] | version");
            std::process::exit(2);
        }
    }
}
