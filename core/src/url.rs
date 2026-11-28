//! Minimal URL joining, equivalent to ru.yourok.dwl.client.Util.concatUriList.
//! Handles absolute URLs, scheme-relative, root-relative and dot segments.

pub fn join(base: &str, rel: &str) -> String {
    let rel = rel.trim();
    if rel.is_empty() {
        return base.to_string();
    }
    if has_scheme(rel) {
        return rel.to_string();
    }
    let (scheme, rest) = match base.find("://") {
        Some(i) => (&base[..i], &base[i + 3..]),
        None => return rel.to_string(),
    };
    if rel.starts_with("//") {
        return format!("{scheme}:{rel}");
    }
    let (authority, path) = match rest.find('/') {
        Some(i) => (&rest[..i], &rest[i..]),
        None => (rest, "/"),
    };
    let path_only = path.split(['?', '#']).next().unwrap_or("/");
    let query = path.find(['?', '#']).map(|i| &path[i..]).unwrap_or("");

    let merged = if rel.starts_with('/') {
        rel.to_string()
    } else {
        let dir = match path_only.rfind('/') {
            Some(i) => &path_only[..=i],
            None => "/",
        };
        format!("{dir}{rel}")
    };

    let (mpath, mquery) = match merged.find(['?', '#']) {
        Some(i) => (&merged[..i], &merged[i..]),
        None => (&merged[..], ""),
    };
    let query = if mquery.is_empty() { query } else { mquery };
    let mut parts: Vec<&str> = Vec::new();
    for seg in mpath.split('/') {
        match seg {
            "" => {}
            "." => {}
            ".." => {
                parts.pop();
            }
            other => parts.push(other),
        }
    }
    let mut out = String::new();
    out.push_str(scheme);
    out.push_str("://");
    out.push_str(authority);
    out.push('/');
    out.push_str(&parts.join("/"));
    out.push_str(query);
    out
}

pub fn has_scheme(s: &str) -> bool {
    match s.find(':') {
        Some(i) => {
            i > 0
                && s[..i]
                    .chars()
                    .all(|c| c.is_ascii_alphanumeric() || c == '+' || c == '-' || c == '.')
        }
        None => false,
    }
}

pub fn host_of(u: &str) -> String {
    let rest = match u.find("://") {
        Some(i) => &u[i + 3..],
        None => u,
    };
    let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    rest[..end].to_string()
}

pub fn file_name_of(u: &str) -> String {
    let no_q = u.split(['?', '#']).next().unwrap_or(u);
    no_q.rsplit('/').next().unwrap_or("").to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn relative() {
        assert_eq!(
            join("https://a.com/live/1080p/index.m3u8", "seg1.ts"),
            "https://a.com/live/1080p/seg1.ts"
        );
    }

    #[test]
    fn root_relative() {
        assert_eq!(join("https://a.com/live/x/index.m3u8", "/v/seg.ts"), "https://a.com/v/seg.ts");
    }

    #[test]
    fn dot_segments() {
        assert_eq!(
            join("https://a.com/live/x/index.m3u8", "../y/seg.ts"),
            "https://a.com/live/y/seg.ts"
        );
    }

    #[test]
    fn absolute_kept() {
        assert_eq!(join("https://a.com/x.m3u8", "https://b.com/s.ts"), "https://b.com/s.ts");
    }

    #[test]
    fn keeps_query() {
        assert_eq!(join("https://a.com/x/index.m3u8?token=1", "s.ts"), "https://a.com/x/s.ts?token=1");
    }

    #[test]
    fn no_path_base() {
        assert_eq!(join("https://a.com", "s.ts"), "https://a.com/s.ts");
    }
}
