//! M3U8 / HLS playlist parsing (replaces github.com/grafov/m3u8 + PlaylistParser).
//!
//! Handles: master playlists (EXT-X-STREAM-INF / I-FRAME-STREAM-INF / EXT-X-MEDIA
//! subtitles), media playlists (EXTINF, EXT-X-KEY, EXT-X-BYTERANGE, EXT-X-MAP,
//! EXT-X-MEDIA-SEQUENCE, EXT-X-DISCONTINUITY, EXT-X-ENDLIST) and lenient parsing
//! of malformed attribute lists, which the original app relied on.

use crate::crypto::AesKey;
use crate::url;

#[derive(Debug, Clone, Default)]
pub struct KeyInfo {
    pub method: String,
    pub uri: String,
    pub iv: Option<[u8; 16]>,
    pub key_format: String,
}

#[derive(Debug, Clone, Default)]
pub struct Segment {
    pub uri: String,
    pub duration: f32,
    pub seq: u64,
    pub byte_range: Option<(u64, u64)>,
    pub key: Option<KeyInfo>,
    pub map_uri: Option<String>,
    /// EXT-X-MAP 的 BYTERANGE（fMP4 流常见把 init 段放在同一个文件的头部）。
    pub map_range: Option<(u64, u64)>,
    pub discontinuity: bool,
    pub title: String,
}

#[derive(Debug, Clone, Default)]
pub struct Variant {
    pub uri: String,
    pub bandwidth: u64,
    pub average_bandwidth: u64,
    pub resolution: String,
    pub codecs: String,
    pub frame_rate: f32,
    pub subtitles_group: String,
    pub audio_group: String,
    pub is_iframe: bool,
    pub title: String,
    pub segments: Vec<Segment>,
    pub target_duration: f32,
    pub is_live: bool,
    pub endlist: bool,
}

#[derive(Debug, Clone, Default)]
pub struct Playlist {
    pub is_master: bool,
    pub variants: Vec<Variant>,
    /// subtitle group id -> absolute uri
    pub subtitles: Vec<(String, String)>,
}

pub fn split_attrs(line: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let ch: Vec<char> = line.chars().collect();
    let mut i = 0usize;
    while i < ch.len() {
        while i < ch.len() && (ch[i] == ',' || ch[i] == ' ') {
            i += 1;
        }
        if i >= ch.len() {
            break;
        }
        let ks = i;
        while i < ch.len() && ch[i] != '=' {
            i += 1;
        }
        if i >= ch.len() {
            break;
        }
        let key: String = ch[ks..i].iter().collect::<String>().trim().to_string();
        i += 1;
        let mut val = String::new();
        if i < ch.len() && ch[i] == '"' {
            i += 1;
            while i < ch.len() && ch[i] != '"' {
                val.push(ch[i]);
                i += 1;
            }
            i += 1;
        } else {
            while i < ch.len() && ch[i] != ',' {
                val.push(ch[i]);
                i += 1;
            }
        }
        out.push((key.to_ascii_uppercase(), val.trim().to_string()));
    }
    out
}

pub fn attr<'a>(attrs: &'a [(String, String)], name: &str) -> Option<&'a str> {
    attrs
        .iter()
        .find(|(k, _)| k.eq_ignore_ascii_case(name))
        .map(|(_, v)| v.as_str())
}

fn parse_hex_iv(s: &str) -> Option<[u8; 16]> {
    let t = s.trim();
    let t = t.strip_prefix("0x").or_else(|| t.strip_prefix("0X")).unwrap_or(t);
    if t.len() < 32 {
        return None;
    }
    let t = &t[t.len() - 32..];
    let mut iv = [0u8; 16];
    for i in 0..16 {
        iv[i] = u8::from_str_radix(t.get(i * 2..i * 2 + 2)?, 16).ok()?;
    }
    Some(iv)
}

fn parse_byterange(s: &str) -> Option<(u64, u64)> {
    let s = s.trim();
    match s.split_once('@') {
        Some((l, o)) => Some((l.trim().parse().ok()?, o.trim().parse().ok()?)),
        None => Some((s.parse().ok()?, u64::MAX)),
    }
}

pub fn parse(text: &str, base_url: &str) -> Playlist {
    let mut pl = Playlist::default();
    let mut pending_variant: Option<Variant> = None;
    let mut pending_seg: Option<Segment> = None;
    let mut cur_key: Option<KeyInfo> = None;
    let mut cur_map: Option<String> = None;
    let mut cur_map_range: Option<(u64, u64)> = None;
    let mut seq: u64 = 0;
    let mut target_duration = 0f32;
    let mut discontinuity = false;
    let mut last_range: Option<(String, u64)> = None; // (uri, offset_end)
    let mut segments: Vec<Segment> = Vec::new();

    for raw in text.lines() {
        let line = raw.trim().trim_start_matches('\u{feff}').trim();
        if line.is_empty() {
            continue;
        }
        if let Some(rest) = line.strip_prefix("#EXT") {
            let mut it = rest.splitn(2, ':');
            let head = it.next().unwrap_or("");
            let val = it.next().unwrap_or("").trim();
            match head {
                "-X-STREAM-INF" => {
                    let attrs = split_attrs(val);
                    let v = Variant {
                        bandwidth: attr(&attrs, "BANDWIDTH").and_then(|s| s.parse().ok()).unwrap_or(0),
                        average_bandwidth: attr(&attrs, "AVERAGE-BANDWIDTH")
                            .and_then(|s| s.parse().ok())
                            .unwrap_or(0),
                        resolution: attr(&attrs, "RESOLUTION").unwrap_or("").to_string(),
                        codecs: attr(&attrs, "CODECS").unwrap_or("").to_string(),
                        frame_rate: attr(&attrs, "FRAME-RATE").and_then(|s| s.parse().ok()).unwrap_or(0.0),
                        subtitles_group: attr(&attrs, "SUBTITLES").unwrap_or("").to_string(),
                        audio_group: attr(&attrs, "AUDIO").unwrap_or("").to_string(),
                        title: attr(&attrs, "NAME").unwrap_or("").to_string(),
                        ..Default::default()
                    };
                    pending_variant = Some(v);
                }
                "-X-I-FRAME-STREAM-INF" => {
                    let attrs = split_attrs(val);
                    if let Some(u) = attr(&attrs, "URI") {
                        pl.variants.push(Variant {
                            uri: url::join(base_url, u),
                            bandwidth: attr(&attrs, "BANDWIDTH").and_then(|s| s.parse().ok()).unwrap_or(0),
                            resolution: attr(&attrs, "RESOLUTION").unwrap_or("").to_string(),
                            is_iframe: true,
                            ..Default::default()
                        });
                    }
                }
                "-X-MEDIA" => {
                    let attrs = split_attrs(val);
                    let ty = attr(&attrs, "TYPE").unwrap_or("");
                    if ty.eq_ignore_ascii_case("SUBTITLES") {
                        if let (Some(g), Some(u)) = (attr(&attrs, "GROUP-ID"), attr(&attrs, "URI")) {
                            pl.subtitles.push((g.to_string(), url::join(base_url, u)));
                        }
                    }
                }
                "-X-KEY" => {
                    let attrs = split_attrs(val);
                    let method = attr(&attrs, "METHOD").unwrap_or("NONE").to_string();
                    if method.eq_ignore_ascii_case("NONE") {
                        cur_key = None;
                    } else {
                        cur_key = Some(KeyInfo {
                            method,
                            uri: attr(&attrs, "URI").map(|u| url::join(base_url, u)).unwrap_or_default(),
                            iv: attr(&attrs, "IV").and_then(parse_hex_iv),
                            key_format: attr(&attrs, "KEYFORMAT").unwrap_or("identity").to_string(),
                        });
                    }
                }
                "-X-MAP" => {
                    let attrs = split_attrs(val);
                    cur_map = attr(&attrs, "URI").map(|u| url::join(base_url, u));
                    cur_map_range = attr(&attrs, "BYTERANGE").and_then(|v| parse_byterange(&v)).map(
                        |(len, off)| {
                            let start = if off == u64::MAX { 0 } else { off };
                            (start, start + len.saturating_sub(1))
                        },
                    );
                }
                "-X-MEDIA-SEQUENCE" => {
                    seq = val.parse().unwrap_or(0);
                }
                "-X-TARGETDURATION" => {
                    target_duration = val.parse().unwrap_or(0.0);
                }
                "-X-DISCONTINUITY" => discontinuity = true,
                "-X-ENDLIST" => {}
                "INF" | "-INF" => {
                    let dur: f32 = val.split(',').next().unwrap_or("0").trim().parse().unwrap_or(0.0);
                    let title = val.splitn(2, ',').nth(1).unwrap_or("").to_string();
                    pending_seg = Some(Segment {
                        duration: dur,
                        title,
                        key: cur_key.clone(),
                        map_uri: cur_map.clone(),
                        map_range: cur_map_range,
                        discontinuity,
                        ..Default::default()
                    });
                    discontinuity = false;
                }
                "-X-BYTERANGE" => {
                    if let Some(s) = pending_seg.as_mut() {
                        // 存 inclusive 区间（start, endInclusive）：HTTP Range 的结束位置
                        // 是含的，多要一个字节就会把后面每个盒子的偏移全推歪。
                        s.byte_range = parse_byterange(val).map(|(len, off)| {
                            let _ = &s;
                            let start = if off == u64::MAX {
                                last_range.as_ref().map(|(_, e)| *e + 1).unwrap_or(0)
                            } else {
                                off
                            };
                            (start, start + len.saturating_sub(1))
                        });
                    } else if let Some(s) = segments.last_mut() {
                        s.byte_range =
                            parse_byterange(val).map(|(len, off)| (off, off + len.saturating_sub(1)));
                    }
                }
                _ => {}
            }
            continue;
        }
        if line.starts_with('#') {
            continue;
        }

        let abs = url::join(base_url, line);
        if let Some(mut v) = pending_variant.take() {
            v.uri = abs;
            pl.variants.push(v);
            continue;
        }
        if let Some(mut s) = pending_seg.take() {
            s.uri = abs.clone();
            s.seq = seq;
            seq += 1;
            if let Some((start, end)) = s.byte_range {
                last_range = Some((abs.clone(), end));
                s.byte_range = Some((start, end));
            }
            segments.push(s);
        }
    }

    let endlist = text.lines().any(|l| l.trim().starts_with("#EXT-X-ENDLIST"));
    let is_master = !pl.variants.is_empty() && segments.is_empty();

    if is_master {
        pl.is_master = true;
        for v in pl.variants.iter_mut() {
            v.is_live = false;
        }
        return pl;
    }

    // media playlist: model as a single variant pointing at the playlist itself
    let media = Variant {
        uri: base_url.to_string(),
        segments,
        target_duration,
        is_live: !endlist,
        endlist,
        ..Default::default()
    };
    pl.is_master = false;
    pl.variants = vec![media];
    pl
}

pub fn build_aes_key(key: &KeyInfo, key_bytes: Vec<u8>, seg_seq: u64) -> AesKey {
    let iv = key.iv.unwrap_or_else(|| crate::crypto::iv_from_number(seg_seq));
    AesKey::new(key_bytes, iv, &key.method)
}

#[cfg(test)]
mod tests {
    use super::*;

    const MASTER: &str = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080,CODECS=\"avc1.640028,mp4a.40.2\",SUBTITLES=\"subs\"\n1080p/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720\n720p/index.m3u8\n#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"zh\",URI=\"subs/zh.vtt\"\n";

    const MEDIA: &str = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-MEDIA-SEQUENCE:10\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://k.com/key.bin\",IV=0x0000000000000000000000000000000a\n#EXTINF:6.006,\n#EXT-X-BYTERANGE:75232@0\nseg0.ts\n#EXTINF:6.006,\nseg1.ts\n#EXT-X-ENDLIST\n";

    #[test]
    fn master_playlist() {
        let pl = parse(MASTER, "https://a.com/live/master.m3u8");
        assert!(pl.is_master);
        assert_eq!(pl.variants.len(), 2);
        assert_eq!(pl.variants[0].uri, "https://a.com/live/1080p/index.m3u8");
        assert_eq!(pl.variants[0].bandwidth, 4500000);
        assert_eq!(pl.variants[0].subtitles_group, "subs");
        assert_eq!(pl.subtitles.len(), 1);
        assert_eq!(pl.subtitles[0].1, "https://a.com/live/subs/zh.vtt");
    }

    #[test]
    fn media_playlist_with_key() {
        let pl = parse(MEDIA, "https://a.com/live/1080p/index.m3u8");
        assert!(!pl.is_master);
        let v = &pl.variants[0];
        assert_eq!(v.segments.len(), 2);
        assert_eq!(v.segments[0].uri, "https://a.com/live/1080p/seg0.ts");
        assert_eq!(v.segments[0].seq, 10);
        assert_eq!(v.segments[1].seq, 11);
        assert_eq!(v.segments[0].byte_range, Some((0, 75231)));
        let k = v.segments[0].key.clone().unwrap();
        assert_eq!(k.uri, "https://k.com/key.bin");
        assert_eq!(k.iv.unwrap()[15], 10);
        assert!(v.endlist);
        assert!(!v.is_live);
    }

    #[test]
    fn attrs_with_quoted_comma() {
        let a = split_attrs("BANDWIDTH=1,CODECS=\"avc1,mp4a\",RESOLUTION=1x1");
        assert_eq!(attr(&a, "CODECS"), Some("avc1,mp4a"));
        assert_eq!(attr(&a, "RESOLUTION"), Some("1x1"));
    }

    #[test]
    fn byterange_chain_without_offset() {
        let t = "#EXTM3U\n#EXTINF:6,\n#EXT-X-BYTERANGE:100@0\nall.ts\n#EXTINF:6,\n#EXT-X-BYTERANGE:50\nall.ts\n";
        let pl = parse(t, "https://a.com/i.m3u8");
        assert_eq!(pl.variants[0].segments[0].byte_range, Some((0, 99)));
        assert_eq!(pl.variants[0].segments[1].byte_range, Some((100, 149)));
    }
}
