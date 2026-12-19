//! What can go wrong, in a form the app can act on.

use std::fmt;

/// The kind of failure, so the app can pick what to show or do.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, uniffi::Enum)]
pub enum ErrorKind {
    /// The file or the server's song is not there.
    NotFound,
    /// The server said no, for example to a sign-in that has run out.
    Http,
    /// No connection, a timeout, or a connection that kept dropping.
    Network,
    /// A format or codec the engine cannot play.
    Unsupported,
    /// The file is damaged past playing.
    Decode,
    /// The sound device failed or is gone.
    Device,
    /// A value passed in that makes no sense.
    InvalidArgument,
    /// A web page answered instead of the song: the sign-in page of a
    /// gateway in front of the server, or a public Wi-Fi's own page.
    SignInPage,
    /// The server began sending another file for the song while it was
    /// read: the song has to be opened again.
    FileChanged,
    Other,
}

/// A failure with its kind and a message for logs.
#[derive(Clone, Debug, PartialEq)]
pub struct Failure {
    pub kind: ErrorKind,
    pub message: String,
    /// The HTTP status, when the server answered with one.
    pub status: Option<u16>,
    /// Whole seconds from an HTTP `Retry-After` header, when the server named one.
    pub retry_after_secs: Option<u64>,
    /// A stream made on the way (one sought by time) broke off, stalled or
    /// changed under its reader: opening it again at the time it reached
    /// mends it, and asking for more of its bytes would not.
    pub reopen: bool,
}

impl Failure {
    pub fn new(kind: ErrorKind, message: impl Into<String>) -> Self {
        Self { kind, message: message.into(), status: None, retry_after_secs: None, reopen: false }
    }

    pub fn http(status: u16) -> Self {
        Self::http_with_retry_after(status, None)
    }

    pub fn http_with_retry_after(status: u16, retry_after_secs: Option<u64>) -> Self {
        let kind = if status == 404 || status == 410 { ErrorKind::NotFound } else { ErrorKind::Http };
        Self {
            kind,
            message: format!("server answered {status}"),
            status: Some(status),
            retry_after_secs,
            reopen: false,
        }
    }

    /// A sign-in page that answered, with this status, where a song should
    /// have been. Asking again only meets it again.
    pub fn sign_in_page(status: u16) -> Self {
        let message = format!("a sign-in page answered {status} instead of the song");
        Self {
            kind: ErrorKind::SignInPage,
            message,
            status: Some(status),
            retry_after_secs: None,
            reopen: false,
        }
    }

    /// A stream sought by time that broke off: the deck opens it again at
    /// the time it reached. Shown to the app, once reopening gives up, as a
    /// network failure.
    pub fn reopen_at_time(message: impl Into<String>) -> Self {
        Self {
            kind: ErrorKind::Network,
            message: message.into(),
            status: None,
            retry_after_secs: None,
            reopen: true,
        }
    }
}

impl fmt::Display for Failure {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{:?}: {}", self.kind, self.message)
    }
}

impl std::error::Error for Failure {}

impl From<Failure> for std::io::Error {
    fn from(f: Failure) -> Self {
        std::io::Error::other(f)
    }
}

/// The error the app sees from engine calls.
#[derive(Clone, Debug, thiserror::Error, uniffi::Error)]
pub enum EngineError {
    #[error("{kind:?}: {detail}")]
    Failed { kind: ErrorKind, detail: String },
}

impl From<Failure> for EngineError {
    fn from(f: Failure) -> Self {
        EngineError::Failed { kind: f.kind, detail: f.message }
    }
}
