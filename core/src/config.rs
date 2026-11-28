//! Task configuration mirrored from the Kotlin DownloadConfig JSON.

use crate::http::RequestHeaders;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct HeaderConfig {
    #[serde(rename = "userAgent")]
    pub user_agent: String,
    pub referer: String,
    pub cookie: String,
    pub origin: String,
    pub proxy: String,
    pub insecure_tls: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct DownloadConfig {
    pub url: String,
    pub title: String,
    pub out_dir: String,
    pub file_name: String,
    pub headers: HeaderConfig,
    pub concurrency: usize,
    pub retries: u32,
    pub merge_to_mp4: bool,
    pub keep_ts: bool,
    pub subtitles_url: String,
    pub range_from: u64,
    pub range_to: i64,
    pub max_live_rounds: u32,
}

impl Default for DownloadConfig {
    fn default() -> Self {
        Self {
            url: String::new(),
            title: String::new(),
            out_dir: String::new(),
            file_name: String::new(),
            headers: HeaderConfig::default(),
            concurrency: 8,
            retries: 3,
            merge_to_mp4: false,
            keep_ts: true,
            subtitles_url: String::new(),
            range_from: 0,
            range_to: -1,
            max_live_rounds: 240,
        }
    }
}

impl DownloadConfig {
    pub fn to_request_headers(&self) -> RequestHeaders {
        RequestHeaders {
            user_agent: self.headers.user_agent.clone(),
            referer: self.headers.referer.clone(),
            cookie: self.headers.cookie.clone(),
            origin: self.headers.origin.clone(),
            proxy: self.headers.proxy.clone(),
            concurrency: Some(self.eff_concurrency()),
            retries: Some(self.retries.min(10)),
            timeout_secs: Some(20),
        }
    }

    pub fn eff_concurrency(&self) -> usize {
        self.concurrency.clamp(1, 32)
    }
}
