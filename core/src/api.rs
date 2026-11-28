//! JSON-facing API used by the JNI bridge and the CLI.

use crate::config::HeaderConfig;
use crate::error::Result;
use crate::http::HttpClient;
use crate::playlist;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct VariantInfo {
    pub title: String,
    pub uri: String,
    pub bandwidth: u64,
    pub resolution: String,
    pub segments: usize,
    pub duration_secs: f64,
    pub encrypted: bool,
    pub key_uri: String,
    pub total_bytes: u64,
    pub is_live: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ParseResult {
    pub ok: bool,
    pub error: String,
    pub is_master: bool,
    pub url: String,
    pub variants: Vec<VariantInfo>,
}

pub fn parse_json(url: &str, headers_json: &str) -> String {
    let res = match parse(url, headers_json) {
        Ok(r) => r,
        Err(e) => ParseResult {
            ok: false,
            error: e.to_string(),
            ..Default::default()
        },
    };
    serde_json::to_string(&res).unwrap_or_else(|_| "{\"ok\":false}".into())
}

pub fn parse(url: &str, headers_json: &str) -> Result<ParseResult> {
    let h: HeaderConfig = if headers_json.trim().is_empty() {
        HeaderConfig::default()
    } else {
        serde_json::from_str(headers_json).unwrap_or_default()
    };
    let req = crate::http::RequestHeaders {
        user_agent: h.user_agent,
        referer: h.referer,
        cookie: h.cookie,
        origin: h.origin,
        proxy: h.proxy,
        concurrency: None,
        retries: Some(3),
        timeout_secs: Some(20),
    };
    let client = HttpClient::new(&req)?;
    let (text, final_url) = client.get_text(url)?;
    let pl = playlist::parse(&text, &final_url);
    let mut out = ParseResult {
        ok: true,
        error: String::new(),
        is_master: pl.is_master,
        url: final_url.clone(),
        variants: Vec::new(),
    };
    if pl.is_master {
        for v in pl.variants.iter() {
            out.variants.push(VariantInfo {
                title: v.title.clone(),
                uri: v.uri.clone(),
                bandwidth: v.bandwidth,
                resolution: v.resolution.clone(),
                segments: 0,
                duration_secs: 0.0,
                encrypted: false,
                key_uri: String::new(),
                total_bytes: 0,
                is_live: v.is_live,
            });
        }
    } else if let Some(v) = pl.variants.first() {
        let (encrypted, key_uri) = first_key(v);
        out.variants.push(VariantInfo {
            title: v.title.clone(),
            uri: v.uri.clone(),
            bandwidth: v.bandwidth,
            resolution: v.resolution.clone(),
            segments: v.segments.len(),
            duration_secs: v.segments.iter().map(|s| s.duration as f64).sum(),
            encrypted,
            key_uri,
            total_bytes: v
                .segments
                .iter()
                .filter_map(|s| s.byte_range.map(|(a, b)| b.saturating_sub(a) + 1))
                .sum(),
            is_live: v.is_live,
        });
    }
    Ok(out)
}

fn first_key(v: &playlist::Variant) -> (bool, String) {
    for s in v.segments.iter() {
        if let Some(k) = &s.key {
            if !k.method.eq_ignore_ascii_case("NONE") && !k.method.is_empty() {
                return (true, k.uri.clone());
            }
        }
    }
    (false, String::new())
}
