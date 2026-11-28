//! Filename cleaning, equivalent to ru.yourok.dwl.utils.Utils.cleanFileName.

const BAD: &[char] = &['\\', '/', ':', '*', '?', '"', '<', '>', '|', '\r', '\n', '\t', '\0'];

pub fn clean_file_name(name: &str) -> String {
    let mut out = String::with_capacity(name.len());
    for c in name.chars() {
        if BAD.contains(&c) || (c as u32) < 0x20 {
            out.push('_');
        } else {
            out.push(c);
        }
    }
    let trimmed = out.trim().trim_matches('.').trim();
    let mut s = if trimmed.is_empty() { "video".to_string() } else { trimmed.to_string() };
    // Android filesystem limit is 255 bytes per name.
    while s.len() > 180 {
        s.pop();
    }
    s
}

pub fn extension_for(path_or_url: &str) -> &'static str {
    let lower = path_or_url.to_ascii_lowercase();
    if lower.ends_with(".mp4") {
        ".mp4"
    } else if lower.ends_with(".aac") {
        ".aac"
    } else if lower.ends_with(".m4a") {
        ".m4a"
    } else {
        ".ts"
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strips_illegal_chars() {
        assert_eq!(clean_file_name("a/b:c*?\"<>|d"), "a_b_c____\"_d");
    }

    #[test]
    fn empty_fallback() {
        assert_eq!(clean_file_name("   "), "video");
        assert_eq!(clean_file_name("..."), "video");
    }

    #[test]
    fn keeps_unicode() {
        assert_eq!(clean_file_name("测试 视频 1080p"), "测试 视频 1080p");
    }
}
