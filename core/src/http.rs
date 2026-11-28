//! HTTP layer (replaces dwl/client: Http/File/Content + Java HttpURLConnection).
//! One blocking client shared by every worker thread; range requests enable
//! resume, which the original app did with connect(pos).

use crate::error::{Error, Result};
use std::io::Read;
use std::sync::Arc;
use std::time::Duration;

#[derive(Debug, Clone, Default)]
pub struct RequestHeaders {
    pub user_agent: String,
    pub referer: String,
    pub cookie: String,
    pub origin: String,
    pub proxy: String,
    pub concurrency: Option<usize>,
    pub retries: Option<u32>,
    pub timeout_secs: Option<u64>,
}

pub const DEFAULT_UA: &str =
    "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36";

#[derive(Clone)]
pub struct HttpClient {
    agent: Arc<ureq::Agent>,
    headers: RequestHeaders,
    retries: u32,
}

impl HttpClient {
    pub fn new(h: &RequestHeaders) -> Result<Self> {
        let mut b = ureq::AgentBuilder::new()
            .timeout_connect(Duration::from_secs(h.timeout_secs.unwrap_or(20).clamp(5, 60)))
            .timeout_read(Duration::from_secs(60))
            .redirects(5);
        if !h.proxy.is_empty() {
            let px = ureq::Proxy::new(&h.proxy)
                .map_err(|e| Error::Http(format!("bad proxy {}: {e}", h.proxy)))?;
            b = b.proxy(px);
        }
        Ok(Self {
            agent: Arc::new(b.build()),
            headers: h.clone(),
            retries: h.retries.unwrap_or(3),
        })
    }

    fn req(&self, url: &str) -> ureq::Request {
        let ua: &str = if self.headers.user_agent.is_empty() {
            DEFAULT_UA
        } else {
            self.headers.user_agent.as_str()
        };
        let mut r = self
            .agent
            .get(url)
            .set("User-Agent", ua)
            .set("Accept", "*/*")
            .set("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .set("Accept-Encoding", "gzip");
        if !self.headers.referer.is_empty() {
            r = r.set("Referer", self.headers.referer.as_str());
        }
        if !self.headers.cookie.is_empty() {
            r = r.set("Cookie", self.headers.cookie.as_str());
        }
        if !self.headers.origin.is_empty() {
            r = r.set("Origin", self.headers.origin.as_str());
        }
        r
    }

    /// GET text with retries. Returns (body, final_url).
    pub fn get_text(&self, url: &str) -> Result<(String, String)> {
        let mut last = String::new();
        for attempt in 0..=self.retries {
            match self.req(url).call() {
                Ok(resp) => {
                    let final_url = resp.get_url().to_string();
                    let mut buf = Vec::new();
                    resp.into_reader()
                        .take(64 * 1024 * 1024)
                        .read_to_end(&mut buf)
                        .map_err(|e| Error::Http(format!("read body: {e}")))?;
                    return Ok((String::from_utf8_lossy(&buf).to_string(), final_url));
                }
                Err(e) => {
                    last = e.to_string();
                    if attempt < self.retries {
                        std::thread::sleep(backoff(attempt));
                    }
                }
            }
        }
        Err(Error::Http(format!("{url}: {last}")))
    }

    /// GET bytes, optionally an inclusive byte range.
    pub fn get_bytes(&self, url: &str, range: Option<(u64, u64)>) -> Result<Vec<u8>> {
        let mut last = String::new();
        for attempt in 0..=self.retries {
            let mut r = self.req(url);
            if let Some((a, b)) = range {
                r = r.set("Range", &format!("bytes={a}-{b}"));
            }
            match r.call() {
                Ok(resp) => {
                    let mut buf = Vec::new();
                    resp.into_reader()
                        .take(256 * 1024 * 1024)
                        .read_to_end(&mut buf)
                        .map_err(|e| Error::Http(format!("read body: {e}")))?;
                    return Ok(buf);
                }
                Err(e) => {
                    last = e.to_string();
                    if attempt < self.retries {
                        std::thread::sleep(backoff(attempt));
                    }
                }
            }
        }
        Err(Error::Http(format!("{url}: {last}")))
    }

    /// Content length via HEAD, falling back to a one-byte range GET.
    pub fn content_len(&self, url: &str) -> Option<u64> {
        if let Ok(resp) = self.req(url).call() {
            if let Some(v) = resp.header("content-length") {
                if let Ok(n) = v.parse::<u64>() {
                    if n > 0 {
                        return Some(n);
                    }
                }
            }
        }
        if let Ok(resp) = self.req(url).set("Range", "bytes=0-0").call() {
            if let Some(cr) = resp.header("content-range") {
                if let Some(total) = cr.rsplit('/').next().and_then(|s| s.parse::<u64>().ok()) {
                    if total > 0 {
                        return Some(total);
                    }
                }
            }
        }
        None
    }

    /// Stream one segment into a file, resuming with a Range request when the
    /// file already holds partial data. Returns total bytes on disk.
    pub fn download_to_file(
        &self,
        url: &str,
        path: &std::path::Path,
        range: Option<(u64, u64)>,
        mut on_progress: impl FnMut(u64),
    ) -> Result<u64> {
        use std::io::Write;
        let mut have: u64 = std::fs::metadata(path).map(|m| m.len()).unwrap_or(0);
        let (req_start, req_end) = match range {
            Some((a, b)) => (a, Some(b)),
            None => (0, None),
        };
        if have > 0 {
            if let Some((a, b)) = range {
                // range 是 inclusive 的，长度是 b - a + 1
                if have > b - a {
                    return Ok(have);
                }
            }
        }
        let mut last = String::new();
        for attempt in 0..=self.retries {
            let mut r = self.req(url);
            let from = req_start + have;
            r = match req_end {
                Some(end) => r.set("Range", &format!("bytes={from}-{end}")),
                None => {
                    if have > 0 {
                        r.set("Range", &format!("bytes={from}-"))
                    } else {
                        r
                    }
                }
            };
            match r.call() {
                Ok(resp) => {
                    use std::io::{Seek, SeekFrom};
                    let mut f = std::fs::OpenOptions::new()
                        .create(true)
                        .write(true)
                        .open(path)
                        .map_err(Error::Io)?;
                    // A 200 to a ranged request means the server ignored Range:
                    // restart the file instead of appending a duplicate copy.
                    if have > 0 && resp.status() != 206 {
                        f.set_len(0).map_err(Error::Io)?;
                        have = 0;
                    }
                    f.seek(SeekFrom::End(0)).map_err(Error::Io)?;
                    let mut reader = resp.into_reader();
                    let mut buf = vec![0u8; 64 * 1024];
                    let mut read_err: Option<String> = None;
                    loop {
                        match reader.read(&mut buf) {
                            Ok(0) => break,
                            Ok(n) => {
                                f.write_all(&buf[..n]).map_err(Error::Io)?;
                                have += n as u64;
                                on_progress(n as u64);
                            }
                            Err(e) => {
                                read_err = Some(e.to_string());
                                break;
                            }
                        }
                    }
                    let _ = f.flush();
                    if let Some(e) = read_err {
                        last = format!("read: {e}");
                        if attempt < self.retries {
                            std::thread::sleep(backoff(attempt));
                            continue;
                        }
                        return Err(Error::Http(format!("{url}: read interrupted: {e}")));
                    }
                    return Ok(have);
                }
                Err(e) => {
                    last = e.to_string();
                    if attempt < self.retries {
                        std::thread::sleep(backoff(attempt));
                    }
                }
            }
        }
        Err(Error::Http(format!("{url}: {last}")))
    }
}

fn backoff(attempt: u32) -> Duration {
    Duration::from_millis(300u64 * (1u64 << attempt.min(4)))
}
