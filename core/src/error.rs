use std::fmt;

#[derive(Debug)]
pub enum Error {
    Http(String),
    Io(std::io::Error),
    Parse(String),
    Crypto(String),
    Stopped,
    Other(String),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::Http(s) => write!(f, "http: {s}"),
            Error::Io(e) => write!(f, "io: {e}"),
            Error::Parse(s) => write!(f, "parse: {s}"),
            Error::Crypto(s) => write!(f, "crypto: {s}"),
            Error::Stopped => write!(f, "stopped"),
            Error::Other(s) => write!(f, "{s}"),
        }
    }
}

impl std::error::Error for Error {}

impl From<std::io::Error> for Error {
    fn from(e: std::io::Error) -> Self {
        Error::Io(e)
    }
}

impl From<serde_json::Error> for Error {
    fn from(e: serde_json::Error) -> Self {
        Error::Other(e.to_string())
    }
}

pub type Result<T> = std::result::Result<T, Error>;
